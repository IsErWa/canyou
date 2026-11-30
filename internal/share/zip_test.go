package share

import (
	"archive/zip"
	"bytes"
	"fmt"
	"io"
	"io/fs"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
)

// zipTestRoot 造一个含普通文件、子目录文件与空文件的共享根目录
func zipTestRoot(t *testing.T) string {
	t.Helper()
	root := t.TempDir()
	payload := make([]byte, 4100) // 跨 deflate 块尺寸，验证 store 逐字节对齐
	for i := range payload {
		payload[i] = byte(i % 251)
	}
	if err := os.WriteFile(filepath.Join(root, "a.txt"), []byte("hello 打包"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.Mkdir(filepath.Join(root, "sub"), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "sub", "b.bin"), payload, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "c.txt"), nil, 0o600); err != nil {
		t.Fatal(err)
	}
	return root
}

func postZip(t *testing.T, handler http.Handler, paths ...string) *httptest.ResponseRecorder {
	t.Helper()
	form := url.Values{"base": {"/"}}
	for _, raw := range paths {
		form.Add("paths", raw)
	}
	request := httptest.NewRequest(http.MethodPost, "/zip", strings.NewReader(form.Encode()))
	request.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	recorder := httptest.NewRecorder()
	handler.ServeHTTP(recorder, request)
	if recorder.Code != http.StatusOK {
		t.Fatalf("打包请求失败: %d %s", recorder.Code, recorder.Body.String())
	}
	return recorder
}

func readZipFile(t *testing.T, file *zip.File) []byte {
	t.Helper()
	reader, err := file.Open()
	if err != nil {
		t.Fatal(err)
	}
	defer reader.Close()
	data, err := io.ReadAll(reader)
	if err != nil {
		t.Fatal(err)
	}
	return data
}

// TestZipStoreContentLengthExact store 模式核心承诺：声明的 Content-Length 与实写字节分毫不差，
// 且全部条目为 Store（不压缩）、内容与原文件一致
func TestZipStoreContentLengthExact(t *testing.T) {
	root := zipTestRoot(t)
	handler := NewHandler(root, t.TempDir(), func() bool { return false }, "dev", nil, func() bool { return true })
	recorder := postZip(t, handler, "/a.txt", "/sub", "/c.txt")

	declared := recorder.Header().Get("Content-Length")
	if declared == "" {
		t.Fatal("store 模式应携带 Content-Length")
	}
	if size, err := strconv.Atoi(declared); err != nil || size != recorder.Body.Len() {
		t.Fatalf("声明长度与实写字节不一致: declared=%q actual=%d", declared, recorder.Body.Len())
	}
	archive, err := zip.NewReader(bytes.NewReader(recorder.Body.Bytes()), int64(recorder.Body.Len()))
	if err != nil {
		t.Fatalf("zip 回读失败（帧结构与预估不符）: %v", err)
	}
	if len(archive.File) != 3 {
		t.Fatalf("条目数错误: %d", len(archive.File))
	}
	want := map[string][]byte{
		"a.txt":     []byte("hello 打包"),
		"sub/b.bin": nil, // 断言前用同一规则重建
		"c.txt":     {},
	}
	payload := make([]byte, 4100)
	for i := range payload {
		payload[i] = byte(i % 251)
	}
	want["sub/b.bin"] = payload
	for _, file := range archive.File {
		if file.Method != zip.Store {
			t.Fatalf("store 模式条目不应压缩: %s method=%v", file.Name, file.Method)
		}
		data := readZipFile(t, file)
		if !bytes.Equal(data, want[file.Name]) {
			t.Fatalf("条目内容不一致: %s (%d 字节)", file.Name, len(data))
		}
	}
}

// TestZipStoreRealServerContentLength 走真实 HTTP/1.1 socket 验证 net/http 协议层
// 不会把手工设置的 Content-Length 改写成 chunked；httptest.NewRecorder 不做协议编码，替代不了本测试
func TestZipStoreRealServerContentLength(t *testing.T) {
	root := zipTestRoot(t)
	handler := NewHandler(root, t.TempDir(), func() bool { return false }, "dev", nil, func() bool { return true })
	server := httptest.NewServer(handler)
	defer server.Close()

	form := url.Values{"base": {"/"}, "paths": {"/a.txt", "/sub", "/c.txt"}}
	response, err := http.Post(server.URL+"/zip", "application/x-www-form-urlencoded", strings.NewReader(form.Encode()))
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		t.Fatalf("状态码异常: %d", response.StatusCode)
	}
	if te := response.Header.Get("Transfer-Encoding"); te != "" {
		t.Fatalf("store 模式不应 chunked: %q", te)
	}
	if response.ContentLength < 0 {
		t.Fatal("store 模式真实响应应携带 Content-Length")
	}
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatal(err)
	}
	if int64(len(body)) != response.ContentLength {
		t.Fatalf("声明 %d 实收 %d", response.ContentLength, len(body))
	}
	archive, err := zip.NewReader(bytes.NewReader(body), int64(len(body)))
	if err != nil || len(archive.File) != 3 {
		t.Fatalf("zip 回读失败: %v 条目=%d", err, len(archive.File))
	}
}

// TestZipDeflateModeKeepsChunked deflate 模式保持旧行为：不预报长度、正常压缩且可回读
func TestZipDeflateModeKeepsChunked(t *testing.T) {
	root := zipTestRoot(t)
	handler := NewHandler(root, t.TempDir(), func() bool { return false }, "dev", nil, func() bool { return false })
	recorder := postZip(t, handler, "/a.txt", "/sub", "/c.txt")

	if declared := recorder.Header().Get("Content-Length"); declared != "" {
		t.Fatalf("deflate 模式不应预报长度: %q", declared)
	}
	archive, err := zip.NewReader(bytes.NewReader(recorder.Body.Bytes()), int64(recorder.Body.Len()))
	if err != nil {
		t.Fatal(err)
	}
	if len(archive.File) != 3 {
		t.Fatalf("条目数错误: %d", len(archive.File))
	}
	for _, file := range archive.File {
		if file.Method != zip.Deflate {
			t.Fatalf("deflate 模式条目应压缩: %s method=%v", file.Name, file.Method)
		}
	}
	if got := string(readZipFile(t, archive.File[0])); got != "hello 打包" {
		t.Fatalf("内容不一致: %q", got)
	}
}

// fixedInfo 合成文件信息，用于构造无法廉价落盘的大尺寸条目（4GiB 边界护栏）
type fixedInfo struct {
	name string
	size int64
	mod  time.Time
}

func (f fixedInfo) Name() string       { return f.name }
func (f fixedInfo) Size() int64        { return f.size }
func (f fixedInfo) Mode() fs.FileMode  { return 0o644 }
func (f fixedInfo) ModTime() time.Time { return f.mod }
func (f fixedInfo) IsDir() bool        { return false }
func (f fixedInfo) Sys() any           { return nil }

func newGuardEntry(name string, size int64, mod time.Time) zipEntry {
	info := fixedInfo{name: filepath.Base(name), size: size, mod: mod}
	header, err := zip.FileInfoHeader(info)
	if err != nil {
		panic(err)
	}
	header.Name = name
	header.Modified = mod
	return zipEntry{name: name, info: info, header: header}
}

// TestStoreZipLengthGuards 触及 zip64 帧的三种情形必须拒绝预估、交由上层降级为压缩流式
func TestStoreZipLengthGuards(t *testing.T) {
	mod := time.Now()
	if _, ok := storeZipLength([]zipEntry{newGuardEntry("big.bin", zip32Limit, mod)}); ok {
		t.Fatal("单文件达到 4GiB 边界应拒绝预估")
	}
	if _, ok := storeZipLength([]zipEntry{
		newGuardEntry("x1.bin", 2<<30, mod),
		newGuardEntry("x2.bin", 2<<30, mod),
		newGuardEntry("x3.bin", 1<<30, mod),
	}); ok {
		t.Fatal("累计体积达到 4GiB 边界应拒绝预估")
	}
	many := make([]zipEntry, zipMaxRecords)
	for i := range many {
		many[i] = newGuardEntry(fmt.Sprintf("f%05d.bin", i), 1, mod)
	}
	if _, ok := storeZipLength(many); ok {
		t.Fatal("条目数触及 zip64 上限应拒绝预估")
	}
	// 零值时间的文件不携带 9 字节扩展时间戳 extra，预估须按无 extra 计算
	if total, ok := storeZipLength([]zipEntry{newGuardEntry("epoch.txt", 3, time.Time{})}); !ok || total != zipEndRecordLen+zipLocalHeaderLen+int64(len("epoch.txt"))+zipDescriptorLen+3+zipCentralHeaderLen+int64(len("epoch.txt")) {
		t.Fatalf("零时间条目预估错误: %d %v", total, ok)
	}
}

// TestZipStoreMissingFilePadsZeros 清单收集后文件被删的极端竞态：store 条目不能缺席，
// 必须按声明大小补零，保住整包结构与 Content-Length 一致
func TestZipStoreMissingFilePadsZeros(t *testing.T) {
	path := filepath.Join(t.TempDir(), "gone.txt")
	if err := os.WriteFile(path, []byte("12345"), 0o600); err != nil {
		t.Fatal(err)
	}
	info, err := os.Lstat(path)
	if err != nil {
		t.Fatal(err)
	}
	header, err := zip.FileInfoHeader(info)
	if err != nil {
		t.Fatal(err)
	}
	header.Name = "gone.txt"
	header.Modified = info.ModTime()
	entry := zipEntry{name: "gone.txt", path: path, info: info, header: header}
	if err := os.Remove(path); err != nil {
		t.Fatal(err)
	}

	buf := &bytes.Buffer{}
	zipWriter := zip.NewWriter(buf)
	if err := appendZipEntry(zipWriter, entry, true); err != nil {
		t.Fatalf("补零不应中断打包: %v", err)
	}
	if err := zipWriter.Close(); err != nil {
		t.Fatal(err)
	}
	archive, err := zip.NewReader(bytes.NewReader(buf.Bytes()), int64(buf.Len()))
	if err != nil {
		t.Fatal(err)
	}
	if len(archive.File) != 1 || archive.File[0].UncompressedSize64 != 5 {
		t.Fatalf("缺失文件必须保留占位条目: %+v", archive.File)
	}
	if data := readZipFile(t, archive.File[0]); !bytes.Equal(data, make([]byte, 5)) {
		t.Fatal("占位条目应按原大小补零")
	}
}
