// 目录列表接口（POST /api/list）的 Go oracle。
//
// 造一棵确定性夹具目录树，用真实的 share.NewHandler 跑一组请求，
// 把状态码、两个关键响应头与实体（base64）逐条打印出来；
// tools/probe/kotlin-listcheck 里的 Kotlin 实现要打印完全相同的格式，
// scripts/check-list.ps1 负责逐行比对。
//
// 用法：go run ./tools/probe/golist -root <夹具目录>
package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"flag"
	"fmt"
	"net/http/httptest"
	"os"
	"path/filepath"
	"time"

	"Canyou/internal/share"
)

// fileSpec 夹具中的一个文件：只关心大小与修改时间，内容本身不影响列表
type fileSpec struct {
	name  string
	size  int64
	mtime int64 // Unix 秒；只用整秒，避免 Go 的纳秒与 Java 的毫秒精度差异
}

// mtimeBase 固定的时间原点，保证每次生成的列表顺序一致
const mtimeBase = int64(1700000000)

var (
	rootFiles = []fileSpec{
		{"zero.txt", 0, mtimeBase + 1},
		{"one.txt", 1, mtimeBase + 2},
		{"k1023.bin", 1023, mtimeBase + 3},
		{"k1024.bin", 1024, mtimeBase + 4},
		{"k1280.bin", 1280, mtimeBase + 5}, // 1.25 KB：验证 %.1f 的银行家舍入
		{"k1536.bin", 1536, mtimeBase + 6},
		{"big1m.bin", 1024 * 1024, mtimeBase + 7},
		{"odd5m.bin", 5*1024*1024 + 7, mtimeBase + 8},
		{"a&b.txt", 12, mtimeBase + 9}, // JSON 必须转义成 \u0026
		{"line\u2028sep.txt", 15, mtimeBase + 12},
		{"tie-b.txt", 19, mtimeBase + 16}, // 与 tie-a 同时间，比名称升序
		{"tie-a.txt", 20, mtimeBase + 16},
		{"中文 名字.txt", 16, mtimeBase + 13},
		{"emoji-😀.txt", 17, mtimeBase + 14},
		{".hidden", 18, mtimeBase + 15},
	}
	subFiles = []fileSpec{
		{"s1.txt", 100, mtimeBase + 20},
		{"no-ext", 101, mtimeBase + 21},
		{"x.tar.gz", 102, mtimeBase + 22},
	}
	deepFiles = []fileSpec{
		{"d1.txt", 200, mtimeBase + 30},
	}

	// escapes 文件名里放不进去的字符（Windows 禁用 < > "），单独比对 JSON 字符串转义；
	// 两边都直接对着字符串跑各自的 writer，不经过文件系统。
	escapes = []string{
		"<>&",
		"\u2028\u2029",
		"q\"b\\s",
		"tab\tnl\r\n",
		"ctrl\u0001\u001f\u007f",
		"中文 😀",
		"\ufeffbom",
	}
)

// caseSpec 一个对拍用例
type caseSpec struct {
	name   string
	method string
	body   string
}

var cases = []caseSpec{
	{"root", "POST", `{"path":"/"}`},
	{"sub", "POST", `{"path":"/sub"}`},
	{"deep", "POST", `{"path":"/sub/deep"}`},
	{"sub-with-trailing-slash", "POST", `{"path":"/sub/"}`},
	{"emptydir", "POST", `{"path":"/emptydir"}`},
	{"missing", "POST", `{"path":"/nope"}`},
	{"traversal", "POST", `{"path":"../../"}`},
	{"dotdot-in-middle", "POST", `{"path":"/sub/../sub"}`},
	{"file-not-dir", "POST", `{"path":"/zero.txt"}`},
	{"drive-letter", "POST", `{"path":"C:/"}`},
	{"nul-char", "POST", `{"path":"/a\u0000b"}`},
	{"empty-body", "POST", ""},
	{"truncated-json", "POST", `{`},
	{"array-top", "POST", `[]`},
	{"path-number", "POST", `{"path":123}`},
	{"path-bool", "POST", `{"path":true}`},
	{"path-null", "POST", `{"path":null}`},
	{"top-null", "POST", `null`},
	{"extra-field", "POST", `{"path":"/","x":1}`},
	{"duplicate-key", "POST", `{"path":"/sub","path":"/nope"}`},
	{"escaped-slash", "POST", `{"path":"\/sub"}`},
	{"trailing-garbage", "POST", `{"path":"/"}trailing`},
	{"get", "GET", ""},
	{"put", "PUT", `{"path":"/"}`},
}

func main() {
	root := flag.String("root", filepath.Join("tools", "probe", "out", "a0", "listroot"), "夹具目录")
	flag.Parse()

	if err := buildFixture(*root); err != nil {
		fmt.Fprintln(os.Stderr, "构造夹具失败:", err)
		os.Exit(1)
	}
	if err := writeManifest(*root); err != nil {
		fmt.Fprintln(os.Stderr, "写清单失败:", err)
		os.Exit(1)
	}

	handler := share.NewHandler(*root, "", nil, "probe", nil, nil)
	for _, c := range cases {
		rec := httptest.NewRecorder()
		request := httptest.NewRequest(c.method, "/api/list", bytes.NewReader([]byte(c.body)))
		handler.ServeHTTP(rec, request)

		fmt.Printf("=== %s\n", c.name)
		fmt.Printf("status: %d\n", rec.Code)
		fmt.Printf("content-type: %s\n", rec.Header().Get("Content-Type"))
		fmt.Printf("cache-control: %s\n", rec.Header().Get("Cache-Control"))
		fmt.Printf("body-b64: %s\n", base64.StdEncoding.EncodeToString(rec.Body.Bytes()))
	}

	for i, s := range escapes {
		data, err := json.Marshal(struct {
			V string `json:"v"`
		}{V: s})
		if err != nil {
			fmt.Fprintln(os.Stderr, "escape 用例失败:", err)
			os.Exit(1)
		}
		fmt.Printf("=== escape:%d\n", i)
		fmt.Printf("body-b64: %s\n", base64.StdEncoding.EncodeToString(data))
	}
}

// buildFixture 重建夹具目录：目录与文件都在，修改时间固定到整秒
func buildFixture(root string) error {
	if err := os.RemoveAll(root); err != nil {
		return err
	}
	dirs := []string{root, filepath.Join(root, "sub"), filepath.Join(root, "sub", "deep"), filepath.Join(root, "emptydir"), filepath.Join(root, "adir")}
	for _, dir := range dirs {
		if err := os.MkdirAll(dir, 0o755); err != nil {
			return err
		}
	}
	if err := writeFiles(root, rootFiles); err != nil {
		return err
	}
	if err := writeFiles(filepath.Join(root, "sub"), subFiles); err != nil {
		return err
	}
	if err := writeFiles(filepath.Join(root, "sub", "deep"), deepFiles); err != nil {
		return err
	}
	// 目录的修改时间要最后设：前面写文件会把它改掉。从深到浅，避免创建子项又改父项。
	dirTimes := []struct {
		path  string
		mtime int64
	}{
		{filepath.Join(root, "sub", "deep"), mtimeBase + 40},
		{filepath.Join(root, "sub"), mtimeBase + 41},
		{filepath.Join(root, "emptydir"), mtimeBase + 42},
		{filepath.Join(root, "adir"), mtimeBase + 42}, // 与 emptydir 同时间，比名称升序
		{root, mtimeBase + 43},
	}
	for _, d := range dirTimes {
		if err := setMTime(d.path, d.mtime); err != nil {
			return err
		}
	}
	return nil
}

func writeFiles(dir string, specs []fileSpec) error {
	for _, spec := range specs {
		full := filepath.Join(dir, spec.name)
		if err := os.WriteFile(full, bytes.Repeat([]byte("x"), int(spec.size)), 0o644); err != nil {
			return fmt.Errorf("%s: %w", full, err)
		}
		if err := setMTime(full, spec.mtime); err != nil {
			return err
		}
	}
	return nil
}

func setMTime(full string, unix int64) error {
	t := time.Unix(unix, 0)
	if err := os.Chtimes(full, t, t); err != nil {
		return fmt.Errorf("%s: %w", full, err)
	}
	return nil
}

// writeManifest 把夹具路径与每个用例写进清单，Kotlin 侧读同一份，避免两边各写一套
func writeManifest(root string) error {
	var buf bytes.Buffer
	fmt.Fprintf(&buf, "# root=%s\n", root)
	for _, c := range cases {
		body := base64.StdEncoding.EncodeToString([]byte(c.body))
		fmt.Fprintf(&buf, "%s\t%s\t%s\n", c.name, c.method, body)
	}
	return os.WriteFile(filepath.Join(root, "..", "listcases.txt"), buf.Bytes(), 0o644)
}
