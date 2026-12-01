// Command gozip 为安卓移植的 Phase 0 探针（A0-1）生成 zip 参考产物与条目清单。
//
// 它只依赖 archive/zip，写入路径与 internal/share/zip.go 完全一致：
// zip.FileInfoHeader(info) → 覆盖 Name/Modified/Method → CreateHeader → 原样写入文件字节。
// 因此产出的字节可作为「JVM 侧能否复刻 Go 帧布局」的事实标准。
//
// 用法：
//
//	go run ./tools/probe/gozip -root <dir> -zip <out.zip> -manifest <out.tsv> [-deflate]
//
// 每次运行都会重建 root/data 下的固定夹具（含空文件、中文名、带空格名、嵌套目录、跨 16 位长度边界），
// 并把条目清单写入 manifest，供 Java 侧按同一条目序列产出 zip 后做结构对齐比较。
// 清单每行：base64(条目名) \t 大小 \t mtimeUnix \t perm(八进制)；首行为 # 元信息。
package main

import (
	"archive/zip"
	"encoding/base64"
	"flag"
	"fmt"
	"io"
	"log"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// 与 internal/share/zip.go 同一组 Go zip 写器帧开销常量
const (
	zipLocalHeaderLen   = 30
	zipCentralHeaderLen = 46
	zipEndRecordLen     = 22
	zipDescriptorLen    = 16
	zipExtTimeExtraLen  = 9
	zip32Limit          = 1<<32 - 1
	zipMaxRecords       = 1<<16 - 1
)

type fixture struct {
	rel  string
	size int
	seed int64
	mod  time.Time
}

// 固定夹具：条目名、大小、修改时间全部写死，保证两次运行可复现。
// 刻意不含大文件 —— zip64 降级路径由 PC 侧 internal/share/zip_test.go 覆盖，本探针只管帧布局。
var fixtures = []fixture{
	{rel: "a.txt", size: 0, seed: 1, mod: time.Unix(1700000000, 0)},
	{rel: "b.txt", size: 1, seed: 2, mod: time.Unix(1700000001, 0)},
	{rel: "dir/c.bin", size: 5000, seed: 3, mod: time.Unix(1700000002, 0)},
	{rel: "dir/sub/d.bin", size: 65535, seed: 4, mod: time.Unix(1700000003, 0)},
	{rel: "dir/sub/e.bin", size: 65536, seed: 5, mod: time.Unix(1700000004, 0)},
	{rel: "中文文件 名.txt", size: 1024, seed: 6, mod: time.Unix(1700000005, 0)},
	{rel: "dir/带空格 与-符号.bin", size: 100000, seed: 7, mod: time.Unix(1700000006, 0)},
	{rel: "nested/deep/deeper/f.bin", size: 1 << 20, seed: 8, mod: time.Unix(1700000007, 0)},
}

type entry struct {
	name string // zip 条目名（相对夹具根、slash 分隔）
	path string // 磁盘绝对路径
	size int64
	mod  time.Time
	perm os.FileMode
}

func main() {
	root := flag.String("root", "", "夹具与输出所在目录")
	zipOut := flag.String("zip", "", "参考 zip 输出路径")
	manifest := flag.String("manifest", "", "条目清单输出路径")
	useDeflate := flag.Bool("deflate", false, "生成 deflate 模式参考（不要求字节一致，仅供结构对照）")
	flag.Parse()
	if *root == "" || *zipOut == "" || *manifest == "" {
		log.Fatal("必须提供 -root、-zip、-manifest")
	}

	dataDir := filepath.Join(*root, "data")
	if err := buildFixture(dataDir); err != nil {
		log.Fatal(err)
	}

	var entries []entry
	for _, f := range fixtures {
		full := filepath.Join(dataDir, filepath.FromSlash(f.rel))
		info, err := os.Stat(full)
		if err != nil {
			log.Fatal(err)
		}
		entries = append(entries, entry{name: f.rel, path: full, size: info.Size(), mod: info.ModTime(), perm: info.Mode().Perm()})
	}

	storeLen, ok := storeLength(entries)
	if !ok {
		log.Fatal("夹具触发 zip64，store 长度不可预估")
	}
	if err := writeZip(*zipOut, entries, *useDeflate); err != nil {
		log.Fatal(err)
	}
	actual, err := os.Stat(*zipOut)
	if err != nil {
		log.Fatal(err)
	}
	// Go 侧自检：store 模式的预估必须与实产字节严格相等，否则探针的参照物本身就不可信
	if !*useDeflate && actual.Size() != storeLen {
		log.Fatalf("Go 侧自检失败：store 预估 %d，实际 %d", storeLen, actual.Size())
	}

	if err := writeManifest(*manifest, entries, storeLen, *useDeflate, actual.Size()); err != nil {
		log.Fatal(err)
	}
	mode := "store"
	if *useDeflate {
		mode = "deflate"
	}
	fmt.Printf("gozip: mode=%s entries=%d storeLen=%d actual=%d manifest=%s\n", mode, len(entries), storeLen, actual.Size(), *manifest)
}

// storeLength 复刻 internal/share/zip.go 的 storeZipLength
func storeLength(entries []entry) (int64, bool) {
	if len(entries) >= zipMaxRecords {
		return 0, false
	}
	total := int64(zipEndRecordLen)
	for _, e := range entries {
		name, size := int64(len(e.name)), e.size
		extra := int64(0)
		if !e.mod.IsZero() {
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

// writeZip 走与 handleZipDownload 相同的写序：FileInfoHeader → 覆盖三个字段 → CreateHeader → 原样拷贝
func writeZip(path string, entries []entry, useDeflate bool) error {
	out, err := os.Create(path)
	if err != nil {
		return err
	}
	defer out.Close()
	zw := zip.NewWriter(out)
	for _, e := range entries {
		info, err := os.Stat(e.path)
		if err != nil {
			return err
		}
		header, err := zip.FileInfoHeader(info)
		if err != nil {
			return err
		}
		header.Name = e.name
		header.Modified = info.ModTime()
		header.Method = zip.Store
		if useDeflate {
			header.Method = zip.Deflate
		}
		dst, err := zw.CreateHeader(header)
		if err != nil {
			return err
		}
		src, err := os.Open(e.path)
		if err != nil {
			return err
		}
		_, err = io.Copy(dst, src)
		src.Close()
		if err != nil {
			return err
		}
	}
	return zw.Close()
}

// writeManifest 首行为 # 元信息，其后每行 base64(条目名) \t 大小 \t mtimeUnix \t perm
func writeManifest(path string, entries []entry, storeLen int64, useDeflate bool, actual int64) error {
	var b strings.Builder
	mode := "store"
	if useDeflate {
		mode = "deflate"
	}
	fmt.Fprintf(&b, "# mode=%s entries=%d storeLen=%d actual=%d\n", mode, len(entries), storeLen, actual)
	for _, e := range entries {
		fmt.Fprintf(&b, "%s\t%d\t%d\t%o\n",
			base64.StdEncoding.EncodeToString([]byte(e.name)), e.size, e.mod.Unix(), e.perm)
	}
	return os.WriteFile(path, []byte(b.String()), 0o644)
}

func buildFixture(dataDir string) error {
	if err := os.RemoveAll(dataDir); err != nil {
		return err
	}
	for _, f := range fixtures {
		full := filepath.Join(dataDir, filepath.FromSlash(f.rel))
		if err := os.MkdirAll(filepath.Dir(full), 0o755); err != nil {
			return err
		}
		if err := os.WriteFile(full, payload(f.size, f.seed), 0o644); err != nil {
			return err
		}
		// 时间戳取整到秒：MS-DOS 时间字段本身只有 2 秒精度，纳秒会引入无意义差异
		mod := f.mod
		if err := os.Chtimes(full, mod, mod); err != nil {
			return err
		}
	}
	// 空目录：PC 版 collectZipEntries 不为其产出条目，用于验证两端条目数一致
	return os.MkdirAll(filepath.Join(dataDir, "empty-dir"), 0o755)
}

// payload 生成确定性内容；Java 侧用同一种子算法各自复现，避免靠传文件对内容
func payload(size int, seed int64) []byte {
	buf := make([]byte, size)
	state := seed*6364136223846793005 + 1442695040888963407
	for i := range buf {
		state = state*6364136223846793005 + 1442695040888963407
		buf[i] = byte(state >> 33)
	}
	return buf
}
