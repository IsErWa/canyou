package share

import (
	"archive/zip"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"Canyou/internal/storage"
)

// handleZipDownload 将 viewDir 下对应的文件/目录实时流式打包为 zip 写回响应；不落盘、不缓存
// POST /zip  base=当前查看目录  paths=... 可重复（单文件夹与批量选择共用此入口）
// zip 条目以 base（当前查看目录）为根命名，而非共享目录 viewDir 顶层
// useStore 决定打包模式，nil 视为默认的 store：
//   - store：zip.Store 原样装入。条目字节数与 Go zip 写器的帧开销都可在打包前精确算出，
//     响应带真实 Content-Length，浏览器原生显示百分比进度；文件本身不再压缩，
//     单文件/总量达到 4GiB 边界（触发 zip64 后帧长不可预估）时本单自动降级为 deflate。
//   - deflate：旧行为，边压边发；压缩后大小无法预知，只能 chunked。
func handleZipDownload(writer http.ResponseWriter, request *http.Request, viewDir string, useStore func() bool, recorder *DownloadRecorder) {
	if request.Method != http.MethodPost {
		http.Error(writer, "打包下载仅支持 POST", http.StatusMethodNotAllowed)
		return
	}
	if err := request.ParseForm(); err != nil {
		http.Error(writer, "请求参数解析失败", http.StatusBadRequest)
		return
	}

	// base：当前查看目录，作为 zip 命名根；缺省或非法越界时回退到 viewDir 自身
	baseDir, ok := resolveWithinDir(viewDir, request.FormValue("base"))
	if !ok {
		http.Error(writer, "非法路径", http.StatusBadRequest)
		return
	}

	var rawPaths []string
	for _, field := range request.Form["paths"] {
		rawPaths = append(rawPaths, strings.Split(field, ",")...)
	}

	var targets []string
	for _, raw := range rawPaths {
		raw = strings.TrimSpace(raw)
		if raw == "" {
			continue
		}
		full, ok := resolveWithinDir(viewDir, raw)
		if !ok {
			http.Error(writer, "非法路径", http.StatusBadRequest)
			return
		}
		// 目标必须位于 base 之内，避免 zip 条目路径逃逸出当前查看目录
		relToBase, err := filepath.Rel(baseDir, full)
		if err != nil || relToBase == "." || relToBase == ".." || strings.HasPrefix(relToBase, ".."+string(filepath.Separator)) {
			http.Error(writer, "非法路径", http.StatusBadRequest)
			return
		}
		if _, err := os.Lstat(full); err != nil {
			http.Error(writer, "文件不存在", http.StatusNotFound)
			return
		}
		targets = append(targets, full)
	}
	if len(targets) == 0 {
		http.Error(writer, "未选择任何文件", http.StatusBadRequest)
		return
	}

	entries := collectZipEntries(baseDir, targets)
	store := useStore == nil || useStore()
	var total int64
	if store {
		if total, ok = storeZipLength(entries); !ok {
			store = false // 触及 32 位 zip 边界，帧长无法预估，降级为压缩流式（体积通常也更有收益）
		}
	}

	// 记账：登记本次打包（zip 展示名 = 文件名 + 原打包描述；清单条目含名字/大小/修改时间），
	// 包装写器统按下发字节；store 模式声明的 Content-Length 会被写器捕获为总大小，deflate 模式则只有实际字节。
	// 校验失败的早退分支已在上方返回，不记账。
	zipName := "Canyou-" + time.Now().Format("20060102-150405") + ".zip"
	tracker := recorder.Begin(request, "zip", zipDisplayName(zipName, targets), zipEntryFiles(entries), len(entries), total)
	writer = tracker.Wrap(writer)
	defer tracker.Complete(request)

	writer.Header().Set("Content-Type", "application/octet-stream")
	writer.Header().Set("Content-Disposition", `attachment; filename="`+zipName+`"`)
	if store {
		writer.Header().Set("Content-Length", strconv.FormatInt(total, 10))
	}
	if flusher, ok := writer.(http.Flusher); ok {
		flusher.Flush() // 立即下发响应头，浏览器第一时间弹出下载确认，随后边打包边传输
	}
	zipWriter := zip.NewWriter(writer)
	for _, entry := range entries {
		if err := appendZipEntry(zipWriter, entry, store); err != nil {
			log.Println("共享服务异常:", err) // zip 头可能已写出，无法再改写响应，仅记录
			break
		}
	}
	if err := zipWriter.Close(); err != nil {
		log.Println("共享服务异常:", err)
	}
}

// resolveWithinDir 将 URL 路径解析为 viewDir 内的绝对路径（允许解析到 viewDir 自身）；越界时返回 false
func resolveWithinDir(viewDir, rawURLPath string) (string, bool) {
	name := strings.TrimPrefix(filepath.ToSlash(filepath.Clean("/"+rawURLPath)), "/")
	full := filepath.Join(viewDir, filepath.FromSlash(name))
	rel, err := filepath.Rel(viewDir, full)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
		return "", false
	}
	return full, true
}

// zipEntry 待打包的单个文件条目；header 在收集阶段预生成成功，保证写入阶段不会再因
// FileInfoHeader 报错而少写条目、破坏 store 模式已声明的 Content-Length
type zipEntry struct {
	name   string // zip 条目名（相对 base 的 slash 路径）
	path   string // 磁盘绝对路径
	info   os.FileInfo
	header *zip.FileHeader
}

// collectZipEntries 把打包目标展开成文件清单，跳过规则与旧版递归打包完全一致：
// 目录递归展开、空目录与符号链接不产出条目、单个条目不可读时跳过不中断整个打包
func collectZipEntries(baseDir string, targets []string) []zipEntry {
	var entries []zipEntry
	appendFile := func(path string, info os.FileInfo) {
		rel, err := filepath.Rel(baseDir, path)
		if err != nil {
			return
		}
		header, err := zip.FileInfoHeader(info)
		if err != nil {
			return // 异常文件模式（设备文件等）无法生成条目头，跳过
		}
		header.Name = filepath.ToSlash(rel)
		header.Modified = info.ModTime()
		entries = append(entries, zipEntry{name: header.Name, path: path, info: info, header: header})
	}
	for _, target := range targets {
		info, err := os.Lstat(target)
		if err != nil {
			continue
		}
		if !info.IsDir() {
			appendFile(target, info)
			continue
		}
		_ = filepath.Walk(target, func(walkPath string, walkInfo os.FileInfo, err error) error {
			if err != nil || walkInfo.IsDir() || walkInfo.Mode()&os.ModeSymlink != 0 {
				return nil
			}
			appendFile(walkPath, walkInfo)
			return nil
		})
	}
	return entries
}

// Go zip 写器（非 zip64）的单条目帧开销，取自 archive/zip/struct.go 的常量：
// 局部头 30+名字+extra、条目尾数据描述符 16（CreateHeader 恒置 flags 0x8）、
// 中央目录 46+名字+extra、结束记录 22；Modified 非零时 extra 固定为 9 字节扩展时间戳。
// 超过 32 位上限（0xFFFFFFFF）的体积/偏移/条目数会令写器切换 zip64 帧，长度不再可预估。
const (
	zipLocalHeaderLen   = 30
	zipCentralHeaderLen = 46
	zipEndRecordLen     = 22
	zipDescriptorLen    = 16
	zipExtTimeExtraLen  = 9
	zip32Limit          = 1 << 32 - 1
	zipMaxRecords       = 1 << 16 - 1
)

// storeZipLength 预估 store 模式整包字节数；ok=false 表示将触发 zip64 或字段越界，必须降级
func storeZipLength(entries []zipEntry) (int64, bool) {
	if len(entries) >= zipMaxRecords {
		return 0, false
	}
	total := int64(zipEndRecordLen)
	for _, entry := range entries {
		name, size := int64(len(entry.name)), entry.info.Size()
		extra := int64(0)
		if !entry.header.Modified.IsZero() {
			extra = zipExtTimeExtraLen
		}
		if size < 0 || size >= zip32Limit || name > zipMaxRecords {
			return 0, false
		}
		total += zipLocalHeaderLen + name + extra + zipDescriptorLen + size + zipCentralHeaderLen + name + extra
		if total >= zip32Limit {
			return 0, false
		}
	}
	return total, true
}

// appendZipEntry 写入单个条目；store 为 true 时用 zip.Store 保持条目字节数=原始大小
func appendZipEntry(zipWriter *zip.Writer, entry zipEntry, store bool) error {
	header := *entry.header // 值拷贝：CreateHeader 会改写 Flags 等字段，不污染清单里的预估依据
	header.Method = zip.Deflate
	if store {
		header.Method = zip.Store
	}
	destination, err := zipWriter.CreateHeader(&header)
	if err != nil {
		return err
	}
	source, err := os.Open(entry.path)
	if err != nil {
		if !store {
			return nil // 旧行为：打不开的文件直接跳过
		}
		// 清单之后文件被删：长度已计入 Content-Length，不能缺条目，按原声明大小补零，
		// 保住整包结构与其他文件可读（收集与写入间隔毫秒级，命中概率极低）
		log.Println("共享服务异常: 打包时文件已不可读，按零填充", entry.name)
		return writeZeros(destination, entry.info.Size())
	}
	defer source.Close()
	if !store {
		_, err = io.Copy(destination, source)
		return err
	}
	// store 必须写满清单里声明的字节数：文件被外部缩短则补零、变长则截断，Content-Length 不容偏差
	written, err := io.CopyN(destination, source, entry.info.Size())
	if err != nil && !errors.Is(err, io.EOF) {
		log.Println("共享服务异常: 打包读取中断", entry.name, err)
	}
	if written < entry.info.Size() {
		return writeZeros(destination, entry.info.Size()-written)
	}
	return nil
}

// writeZeros 向目标写入 count 个零字节，令 store 条目与预估长度严格对齐
func writeZeros(destination io.Writer, count int64) error {
	var padding [64 << 10]byte
	for count > 0 {
		chunk := min(count, int64(len(padding)))
		if _, err := destination.Write(padding[:chunk]); err != nil {
			return err
		}
		count -= chunk
	}
	return nil
}

// zipDisplayName 生成打包记录展示名：优先展示下载得到的 zip 文件名，
// 括号内保留原有的“打包 N 项 / 单目标条目名”摘要，便于回溯是哪一次批量操作。
func zipDisplayName(zipName string, targets []string) string {
	var summary string
	if len(targets) == 1 {
		if base := filepath.Base(filepath.Clean(targets[0])); base != "" && base != "." && base != string(filepath.Separator) {
			summary = base
		}
	}
	if summary == "" {
		summary = fmt.Sprintf("打包 %d 项", len(targets))
	}
	return zipName + " (" + summary + ")"
}

// zipEntryFiles 把待打包条目转成前端明细：相对名、原始文件大小、修改时间（RFC3339Nano）。
func zipEntryFiles(entries []zipEntry) []storage.DownloadFile {
	if len(entries) == 0 {
		return nil
	}
	files := make([]storage.DownloadFile, len(entries))
	for i, entry := range entries {
		var modified string
		if !entry.info.ModTime().IsZero() {
			modified = entry.info.ModTime().Format(time.RFC3339Nano)
		}
		files[i] = storage.DownloadFile{Name: entry.name, Size: entry.info.Size(), Modified: modified}
	}
	return files
}
