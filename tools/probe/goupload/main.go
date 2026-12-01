// /upload 的 Go oracle：用真实 share.NewHandler（真实带宽管理器、真实 multipart 解析、
// 真实 os.Create 落盘）跑一组上传用例，把「状态行 / 各响应头 / JSON 实体 / 落盘目录清单」
// 按固定格式打出来，由 scripts/check-upload.ps1 与 Kotlin 的 UploadApi 逐行比对。
//
// 刻意用 httptest.NewServer + 真 HTTP 连接（而不是 httptest.ResponseRecorder）：
// 小 JSON 响应在 net/http 里会被自动补上 Content-Length，Recorder 看不到这一步。
//
// 2 GB 上限用 K-12 的「声明超过上限、一个字节都不发」模拟：裸 socket 发完请求头就半关闭，
// 服务端在解析之前就返回 413，不需要真灌 2 GB。
package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"Canyou/internal/share"
)

const boundary = "----probeuploadboundary"

// 单次上传请求体上限，与 internal/share/upload.go 的 maxUploadBytes 一致
const maxUploadBytes = 2 << 30

type part struct {
	field    string
	filename string
	content  string
	// 原样写进 Content-Disposition 的额外属性（filename* / filename="" 这类无法用 filename 表达的）
	rawAttrs string
}

type preload struct {
	name    string
	content string
}

type caseSpec struct {
	name    string
	method  string
	ctype   string
	body    []byte
	preload []preload
	// 裸 socket：只发请求头，声明 maxUploadBytes+1，用于覆盖「声明超限即 413」
	rawOversize bool
	noUploadDir bool
}

func multipartBody(parts []part) []byte {
	var buf bytes.Buffer
	for _, p := range parts {
		buf.WriteString("--" + boundary + "\r\n")
		buf.WriteString(`Content-Disposition: form-data; name="` + p.field + `"`)
		switch {
		case p.rawAttrs != "":
			buf.WriteString("; " + p.rawAttrs)
		case p.filename != "":
			buf.WriteString(`; filename="` + escapeQuoted(p.filename) + `"`)
		}
		buf.WriteString("\r\n")
		if p.filename != "" || p.rawAttrs != "" {
			buf.WriteString("Content-Type: application/octet-stream\r\n")
		}
		buf.WriteString("\r\n")
		buf.WriteString(p.content)
		buf.WriteString("\r\n")
	}
	buf.WriteString("--" + boundary + "--\r\n")
	return buf.Bytes()
}

func escapeQuoted(s string) string {
	return strings.NewReplacer(`\`, `\\`, `"`, `\"`).Replace(s)
}

func file(field, name, content string) part {
	return part{field: field, filename: name, content: content}
}

func buildCases() []caseSpec {
	multipartType := "multipart/form-data; boundary=" + boundary
	single := multipartBody([]part{file("file", "a.txt", "hello")})
	return []caseSpec{
		{name: "get", method: "GET", ctype: "application/x-www-form-urlencoded"},
		{name: "no-upload-dir", method: "POST", ctype: multipartType, body: single, noUploadDir: true},
		{name: "oversize-declared", method: "POST", ctype: multipartType, rawOversize: true},
		{name: "not-multipart", method: "POST", ctype: "application/json", body: []byte("{\"a\":1}")},
		{name: "no-boundary", method: "POST", ctype: "multipart/form-data", body: single},
		{
			name:   "truncated",
			method: "POST",
			ctype:  multipartType,
			body:   single[:len(single)-len("--"+boundary+"--\r\n")],
		},
		{
			name:   "no-file-field",
			method: "POST",
			ctype:  multipartType,
			body:   multipartBody([]part{{field: "note", content: "hi"}, {field: "files", filename: "x.txt", content: "x"}}),
		},
		{name: "single", method: "POST", ctype: multipartType, body: single},
		{
			name:    "collision",
			method:  "POST",
			ctype:   multipartType,
			body:    single,
			preload: []preload{{"a.txt", "old"}, {"a(1).txt", "old"}},
		},
		{
			name:   "two-files",
			method: "POST",
			ctype:  multipartType,
			body: multipartBody([]part{
				file("file", "b.txt", "bbb"),
				file("file", "c.txt", "cccc"),
			}),
		},
		{
			name:   "dup-in-request",
			method: "POST",
			ctype:  multipartType,
			body: multipartBody([]part{
				file("file", "same.txt", "1"),
				file("file", "same.txt", "2"),
			}),
		},
		{
			name:   "illegal-dot-then-good",
			method: "POST",
			ctype:  multipartType,
			body: multipartBody([]part{
				file("file", ".", "x"),
				file("file", "good.txt", "ok"),
			}),
		},
		{
			name:   "illegal-dotdot",
			method: "POST",
			ctype:  multipartType,
			body:   multipartBody([]part{file("file", "..", "x")}),
		},
		{
			name:   "illegal-slash",
			method: "POST",
			ctype:  multipartType,
			body:   multipartBody([]part{file("file", "/", "x")}),
		},
		{
			name:   "illegal-backslash",
			method: "POST",
			ctype:  multipartType,
			body:   multipartBody([]part{file("file", `\`, "x")}),
		},
		{
			name:   "illegal-empty",
			method: "POST",
			ctype:  multipartType,
			body:   multipartBody([]part{{field: "file", rawAttrs: `filename=""`, content: "x"}}),
		},
		{
			name:   "path-traversal",
			method: "POST",
			ctype:  multipartType,
			body:   multipartBody([]part{file("file", "../../x.txt", "trav")}),
		},
		{
			name:   "windows-path",
			method: "POST",
			ctype:  multipartType,
			body:   multipartBody([]part{file("file", `C:\dir\y.txt`, "win")}),
		},
		{
			name:    "dotfile-collision",
			method:  "POST",
			ctype:   multipartType,
			body:    multipartBody([]part{file("file", ".bashrc", "rc")}),
			preload: []preload{{".bashrc", "old"}},
		},
		{
			name:    "trailing-dot-collision",
			method:  "POST",
			ctype:   multipartType,
			body:    multipartBody([]part{file("file", "a.", "dot")}),
			preload: []preload{{"a.", "old"}, {"a(1).", "old"}},
		},
		{
			name:    "double-ext-collision",
			method:  "POST",
			ctype:   multipartType,
			body:    multipartBody([]part{file("file", "a.tar.gz", "gz")}),
			preload: []preload{{"a.tar.gz", "old"}},
		},
		{
			name:   "cjk",
			method: "POST",
			ctype:  multipartType,
			body:   multipartBody([]part{file("file", "中文 文件.txt", "内容")}),
		},
		{
			name:   "emoji-order",
			method: "POST",
			ctype:  multipartType,
			body: multipartBody([]part{
				file("file", "😀.txt", "emoji"),
				file("file", "～.txt", "wave"),
			}),
		},
		{
			name:   "empty-file",
			method: "POST",
			ctype:  multipartType,
			body:   multipartBody([]part{file("file", "zero.bin", "")}),
		},
		{
			name:   "filename-star",
			method: "POST",
			ctype:  multipartType,
			body: multipartBody([]part{{
				field:    "file",
				rawAttrs: `filename*=UTF-8''%E4%B8%AD%E6%96%87.txt`,
				content:  "star",
			}}),
		},
		{
			name:   "five-files",
			method: "POST",
			ctype:  multipartType,
			body: multipartBody([]part{
				file("file", "f1.txt", "1"),
				file("file", "f2.txt", "22"),
				file("file", "f3.txt", "333"),
				file("file", "f4.txt", "4444"),
				file("file", "f5.txt", "55555"),
			}),
		},
	}
}

func main() {
	root := flag.String("root", "tools/probe/out/a0/uploadroot", "夹具根目录")
	manifest := flag.String("manifest", "", "用例清单输出路径")
	out := flag.String("out", "", "报告输出路径（空则写 stdout）")
	flag.Parse()

	view := filepath.Join(*root, "view")
	if err := os.RemoveAll(*root); err != nil {
		fail("清理夹具失败: %v", err)
	}
	for _, dir := range []string{view, *root} {
		if err := os.MkdirAll(dir, 0o755); err != nil {
			fail("创建夹具失败: %v", err)
		}
	}
	// recorder 的 bbolt 库落在 %LOCALAPPDATA%，指到夹具目录避免污染真实数据
	if err := os.Setenv("LOCALAPPDATA", filepath.Join(*root, "appdata")); err != nil {
		fail("设置 LOCALAPPDATA 失败: %v", err)
	}

	cases := buildCases()
	var report strings.Builder
	for _, c := range cases {
		dir := filepath.Join(*root, "uploads", c.name)
		if c.noUploadDir {
			dir = ""
		} else if err := os.MkdirAll(dir, 0o755); err != nil {
			fail("创建上传目录失败: %v", err)
		}
		for _, pre := range c.preload {
			if err := os.WriteFile(filepath.Join(dir, pre.name), []byte(pre.content), 0o644); err != nil {
				fail("预置文件失败: %v", err)
			}
		}
		writeCase(&report, c, view, dir)
	}

	if *manifest != "" {
		writeManifest(*manifest, cases)
	}
	if *out == "" {
		fmt.Print(report.String())
		return
	}
	if err := os.WriteFile(*out, []byte(report.String()), 0o644); err != nil {
		fail("写报告失败: %v", err)
	}
}

type envelope struct {
	status  int
	headers map[string]string
	body    []byte
}

func writeCase(sb *strings.Builder, c caseSpec, view, dir string) {
	server := httptest.NewServer(share.NewHandler(view, dir, nil, "probe", nil, nil))
	defer server.Close()

	var env envelope
	var err error
	if c.rawOversize {
		env, err = rawRequest(server.Listener.Addr().String(), c.ctype)
	} else {
		env, err = httpRequest(server, c)
	}
	if err != nil {
		fail("用例 %s 失败: %v", c.name, err)
	}

	fmt.Fprintf(sb, "=== %s\n", c.name)
	fmt.Fprintf(sb, "status: %d\n", env.status)
	fmt.Fprintf(sb, "content-type: %s\n", dash(env.headers["content-type"]))
	fmt.Fprintf(sb, "content-length: %s\n", dash(env.headers["content-length"]))
	fmt.Fprintf(sb, "connection: %s\n", dash(env.headers["connection"]))
	fmt.Fprintf(sb, "body: %s\n", dash(string(env.body)))
	fmt.Fprintf(sb, "files: %s\n", listing(dir))
}

func httpRequest(server *httptest.Server, c caseSpec) (envelope, error) {
	request, err := http.NewRequest(c.method, server.URL+"/upload", bytes.NewReader(c.body))
	if err != nil {
		return envelope{}, err
	}
	if c.ctype != "" {
		request.Header.Set("Content-Type", c.ctype)
	}
	response, err := server.Client().Do(request)
	if err != nil {
		return envelope{}, err
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		return envelope{}, err
	}
	headers := map[string]string{}
	for name := range response.Header {
		headers[strings.ToLower(name)] = response.Header.Get(name)
	}
	return envelope{status: response.StatusCode, headers: headers, body: body}, nil
}

// rawRequest 只发请求头就半关闭写端：服务端在解析之前返回 413，不需要真发 2 GB
func rawRequest(addr, ctype string) (envelope, error) {
	conn, err := net.Dial("tcp", addr)
	if err != nil {
		return envelope{}, err
	}
	defer conn.Close()
	head := fmt.Sprintf(
		"POST /upload HTTP/1.1\r\nHost: probe\r\nContent-Type: %s\r\nContent-Length: %d\r\n\r\n",
		ctype, int64(maxUploadBytes)+1,
	)
	if _, err := conn.Write([]byte(head)); err != nil {
		return envelope{}, err
	}
	if tcp, ok := conn.(*net.TCPConn); ok {
		if err := tcp.CloseWrite(); err != nil {
			return envelope{}, err
		}
	}
	raw, err := io.ReadAll(conn)
	if err != nil {
		return envelope{}, err
	}
	return parseResponse(raw)
}

// parseResponse 只处理裸 socket 用例：状态行 + 头 + Content-Length/chunked/断连三种实体
func parseResponse(raw []byte) (envelope, error) {
	headEnd := bytes.Index(raw, []byte("\r\n\r\n"))
	if headEnd < 0 {
		return envelope{}, fmt.Errorf("响应没有头部结束标记: %q", raw)
	}
	lines := strings.Split(string(raw[:headEnd]), "\r\n")
	fields := strings.Split(lines[0], " ")
	status, err := strconv.Atoi(fields[1])
	if err != nil {
		return envelope{}, fmt.Errorf("状态行异常: %q", lines[0])
	}
	headers := map[string]string{}
	for _, line := range lines[1:] {
		colon := strings.IndexByte(line, ':')
		if colon <= 0 {
			continue
		}
		headers[strings.ToLower(strings.TrimSpace(line[:colon]))] = strings.TrimSpace(line[colon+1:])
	}
	rest := raw[headEnd+4:]
	var body []byte
	switch {
	case headers["transfer-encoding"] == "chunked":
		body, err = dechunk(rest)
	case headers["content-length"] != "":
		n, convErr := strconv.Atoi(headers["content-length"])
		if convErr != nil {
			return envelope{}, convErr
		}
		if n > len(rest) {
			n = len(rest)
		}
		body = rest[:n]
	default:
		body = rest
	}
	return envelope{status: status, headers: headers, body: body}, err
}

func dechunk(data []byte) ([]byte, error) {
	var out bytes.Buffer
	for {
		lineEnd := bytes.Index(data, []byte("\r\n"))
		if lineEnd < 0 {
			return nil, fmt.Errorf("分块头截断")
		}
		size, err := strconv.ParseInt(strings.TrimSpace(string(data[:lineEnd])), 16, 64)
		if err != nil {
			return nil, err
		}
		data = data[lineEnd+2:]
		if size == 0 {
			return out.Bytes(), nil
		}
		if int64(len(data)) < size {
			return nil, fmt.Errorf("分块数据截断")
		}
		out.Write(data[:size])
		data = data[size+2:]
	}
}

// listing 落盘目录清单：名字|大小|内容 sha256 前 8 位，按名字字节序（os.ReadDir 已排序）
func listing(dir string) string {
	if dir == "" {
		return "-"
	}
	entries, err := os.ReadDir(dir)
	if err != nil || len(entries) == 0 {
		return "-"
	}
	parts := make([]string, 0, len(entries))
	for _, entry := range entries {
		info, err := entry.Info()
		if err != nil {
			continue
		}
		if info.IsDir() {
			parts = append(parts, entry.Name()+"|dir")
			continue
		}
		data, err := os.ReadFile(filepath.Join(dir, entry.Name()))
		if err != nil {
			continue
		}
		sum := sha256.Sum256(data)
		parts = append(parts, fmt.Sprintf("%s|%d|%s", entry.Name(), info.Size(), hex.EncodeToString(sum[:])[:8]))
	}
	return strings.Join(parts, ";")
}

func dash(text string) string {
	if text == "" {
		return "-"
	}
	return text
}

// writeManifest 写 7 字段 TSV，Kotlin 侧照单重放：
// 名字 / 方法 / Content-Type / 请求体 base64 / 预置文件 base64（name\tcontent 多行）/ 模式
func writeManifest(path string, cases []caseSpec) {
	var sb strings.Builder
	sb.WriteString("# boundary=" + boundary + "\n")
	for _, c := range cases {
		var pre strings.Builder
		for _, item := range c.preload {
			pre.WriteString(item.name + "\t" + item.content + "\n")
		}
		mode := "http"
		if c.rawOversize {
			mode = "raw"
		}
		sb.WriteString(strings.Join([]string{
			c.name,
			c.method,
			c.ctype,
			base64.StdEncoding.EncodeToString(c.body),
			base64.StdEncoding.EncodeToString([]byte(pre.String())),
			mode,
			strconv.FormatBool(c.noUploadDir),
		}, "\t") + "\n")
	}
	if err := os.WriteFile(path, []byte(sb.String()), 0o644); err != nil {
		fail("写用例清单失败: %v", err)
	}
}

func fail(format string, args ...any) {
	fmt.Fprintf(os.Stderr, format+"\n", args...)
	os.Exit(1)
}
