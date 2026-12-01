// Command gohttp 为安卓移植的 Phase 0 探针（A0-2）提供 Go 参照实现。
//
// 它不是新写的样例服务，而是把 PC 版实际依赖的 net/http 行为原样搬出来：
//
//	/files/*  → http.FileServer(http.Dir(root))，与 internal/share/handler.go 的默认分支同一入口，
//	            因此 Range/206/多区间/If-Range/If-None-Match/If-Modified-Since/HEAD/ETag 全部由
//	            net/http 的 serveContent 决定，正是 Kotlin 自写 HTTP 层必须对齐的事实标准。
//	/upload   → 复刻 internal/share/upload.go 的判定顺序与 JSON 形状。
//	/chunked  → 无 Content-Length 分条写出，观察 net/http 何时改用 Transfer-Encoding: chunked。
//	/echo     → 读取可能是 chunked 编码的请求体，回长度与摘要。
//
// 2 GB 与 32 MB 这两个常量在探针里换成可配置额度（-maxUpload/-maxMemory），只验证超限判定
// 与内存/临时文件切换的代码路径，不实际灌 2 GB（见 STATUS.md K-12）。
//
// 用法：
//
//	go build -o tools/probe/out/gohttp.exe ./tools/probe/gohttp
//	tools/probe/out/gohttp.exe -root <dir> -upload <dir> -maxUpload 4096 -maxMemory 64
//
// 启动后向标准输出一行 `LISTEN 127.0.0.1:<port>`，供探针驱动解析。
package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"log"
	"mime/multipart"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
)

type knobs struct {
	uploadDir string
	maxUpload int64
	maxMemory int64
}

func main() {
	root := flag.String("root", "", "静态文件根目录")
	upload := flag.String("upload", "", "上传目录")
	maxUpload := flag.Int64("maxUpload", 2<<30, "单次上传上限（探针用小额度代替 2 GB）")
	maxMemory := flag.Int64("maxMemory", 32<<20, "multipart 内存阈值（探针用小额度代替 32 MB）")
	listen := flag.String("listen", "127.0.0.1:0", "监听地址")
	flag.Parse()
	if *root == "" {
		log.Fatal("必须提供 -root")
	}

	k := knobs{uploadDir: *upload, maxUpload: *maxUpload, maxMemory: *maxMemory}
	mux := http.NewServeMux()
	mux.Handle("/files/", http.StripPrefix("/files", http.FileServer(http.Dir(*root))))
	mux.HandleFunc("/upload", k.handleUpload)
	mux.HandleFunc("/chunked", handleChunked)
	mux.HandleFunc("/echo", handleEcho)

	ln, err := net.Listen("tcp", *listen)
	if err != nil {
		log.Fatal(err)
	}
	fmt.Printf("LISTEN %s\n", ln.Addr().String())
	if err := http.Serve(ln, mux); err != nil {
		log.Fatal(err)
	}
}

// handleUpload 与 internal/share/handler.go 的 handleFileUpload 同序：
// 方法 → 目录 → ContentLength 预检 → 建目录 → MaxBytesReader → ParseMultipartForm → 落盘。
func (k knobs) handleUpload(writer http.ResponseWriter, request *http.Request) {
	if request.Method != http.MethodPost {
		writeUploadJSON(writer, http.StatusMethodNotAllowed, uploadResult{Message: "上传仅支持 POST"})
		return
	}
	if k.uploadDir == "" {
		writeUploadJSON(writer, http.StatusBadRequest, uploadResult{Message: "服务端未配置上传目录"})
		return
	}
	if request.ContentLength > k.maxUpload {
		writeUploadJSON(writer, http.StatusRequestEntityTooLarge, uploadResult{Message: "上传解析失败或文件过大"})
		return
	}
	if err := os.MkdirAll(k.uploadDir, 0o755); err != nil {
		writeUploadJSON(writer, http.StatusInternalServerError, uploadResult{Message: "上传目录不可用"})
		return
	}
	request.Body = http.MaxBytesReader(writer, request.Body, k.maxUpload)
	if err := request.ParseMultipartForm(k.maxMemory); err != nil {
		writeUploadJSON(writer, http.StatusRequestEntityTooLarge, uploadResult{Message: "上传解析失败或文件过大"})
		return
	}
	defer request.MultipartForm.RemoveAll()

	headers := request.MultipartForm.File["file"]
	if len(headers) == 0 {
		writeUploadJSON(writer, http.StatusBadRequest, uploadResult{Message: "未选择任何文件"})
		return
	}
	var result uploadResult
	for _, header := range headers {
		savedName, err := saveUploadedFile(k.uploadDir, header)
		if err != nil {
			result.Failed = append(result.Failed, fmt.Sprintf("%s（%v）", filepath.Base(header.Filename), err))
			continue
		}
		result.Saved = append(result.Saved, savedName)
	}
	switch {
	case len(result.Saved) > 0 && len(result.Failed) == 0:
		result.OK, result.Message = true, "上传成功"
	case len(result.Saved) > 0:
		result.OK, result.Message = true, "部分文件上传成功"
	default:
		result.Message = "上传失败"
	}
	writeUploadJSON(writer, http.StatusOK, result)
}

type uploadResult struct {
	OK      bool     `json:"ok"`
	Message string   `json:"message"`
	Saved   []string `json:"saved"`
	Failed  []string `json:"failed"`
}

func writeUploadJSON(writer http.ResponseWriter, status int, result uploadResult) {
	writer.Header().Set("Content-Type", "application/json; charset=utf-8")
	writer.WriteHeader(status)
	if err := json.NewEncoder(writer).Encode(result); err != nil {
		fmt.Println("oracle 写响应失败:", err)
	}
}

func saveUploadedFile(uploadDir string, header *multipart.FileHeader) (string, error) {
	base := filepath.Base(header.Filename)
	if base == "" || base == "." || base == ".." || base == string(filepath.Separator) {
		return "", fmt.Errorf("非法文件名")
	}
	target, err := uniqueFilePath(filepath.Join(uploadDir, base))
	if err != nil {
		return "", err
	}
	source, err := header.Open()
	if err != nil {
		return "", err
	}
	defer source.Close()
	destination, err := os.Create(target)
	if err != nil {
		return "", err
	}
	defer destination.Close()
	if _, err := io.Copy(destination, source); err != nil {
		return "", err
	}
	return filepath.Base(target), nil
}

func uniqueFilePath(target string) (string, error) {
	exists, err := pathExists(target)
	if err != nil || !exists {
		return target, err
	}
	dir, name := filepath.Split(target)
	ext := filepath.Ext(name)
	stem := strings.TrimSuffix(name, ext)
	for index := 1; ; index++ {
		candidate := filepath.Join(dir, fmt.Sprintf("%s(%d)%s", stem, index, ext))
		exists, err := pathExists(candidate)
		if err != nil {
			return "", err
		}
		if !exists {
			return candidate, nil
		}
	}
}

func pathExists(target string) (bool, error) {
	_, err := os.Stat(target)
	switch {
	case err == nil:
		return true, nil
	case os.IsNotExist(err):
		return false, nil
	default:
		return false, err
	}
}

// handleChunked 每片立即 Flush，用于观察 net/http 的 chunked 成帧习惯。
func handleChunked(writer http.ResponseWriter, request *http.Request) {
	writer.Header().Set("Content-Type", "text/plain; charset=utf-8")
	flusher, ok := writer.(http.Flusher)
	if !ok {
		http.Error(writer, "不支持 flush", http.StatusInternalServerError)
		return
	}
	for i := 0; i < 6; i++ {
		fmt.Fprintf(writer, "chunk-%d|%s\n", i, strings.Repeat("x", 17+i))
		flusher.Flush()
	}
}

// handleEcho 读取请求体（可能是 chunked），回长度与 sha256，用于验证 chunked 解码。
func handleEcho(writer http.ResponseWriter, request *http.Request) {
	sum := sha256.New()
	n, err := io.Copy(sum, request.Body)
	if err != nil {
		writeUploadJSON(writer, http.StatusRequestEntityTooLarge, uploadResult{Message: "读取请求体失败: " + err.Error()})
		return
	}
	writer.Header().Set("Content-Type", "application/json; charset=utf-8")
	writer.Header().Set("X-Content-Length-Seen", strconv.FormatInt(request.ContentLength, 10))
	_ = json.NewEncoder(writer).Encode(map[string]any{
		"len":  n,
		"sha":  hex.EncodeToString(sum.Sum(nil)),
		"tenc": firstToken(request.Header.Get("Transfer-Encoding")),
	})
}

func firstToken(v string) string {
	if i := strings.IndexByte(v, ','); i >= 0 {
		return strings.TrimSpace(v[:i])
	}
	return v
}
