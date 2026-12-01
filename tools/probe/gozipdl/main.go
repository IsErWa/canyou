// 打包下载接口（POST /zip）的 Go oracle。
//
// 造一棵确定性夹具目录树，用真实的 share.NewHandler（连带真实的 DownloadRecorder +
// bbolt 记账）跑一组请求，把状态码、关键响应头、实体摘要、zip 条目清单与**落库后的
// 下载记录**逐条打印出来；tools/probe/kotlin-zipdlcheck 里的 Kotlin 实现要打印完全
// 相同的格式，scripts/check-zipdl.ps1 负责逐行比对。
//
// 记账库通过 LOCALAPPDATA 指到临时目录，避免污染真实用户数据。
//
// 用法：go run ./tools/probe/gozipdl -root <夹具目录> -dbhome <数据库目录>
package main

import (
	"archive/zip"
	"bytes"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"flag"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"

	"Canyou/internal/share"
	"Canyou/internal/storage"
)

// mtimeBase 固定时间原点：只用整秒，避免 Go 纳秒与 Java 毫秒的精度差异
const mtimeBase = int64(1700000000)

// testDID 合法设备指纹（8–64 位小写十六进制），用来验证记账归属
const testDID = "0123456789abcdef0123"

// fixture 里的文件：路径（相对夹具根）、字节数、修改时间（Unix 秒）
var fixtureFiles = []struct {
	path  string
	size  int64
	mtime int64
}{
	{"a.txt", 5, mtimeBase + 1},
	{"big.bin", 1024, mtimeBase + 2},
	{"zero.bin", 0, mtimeBase + 3},
	{"中.txt", 6, mtimeBase + 4},
	// ～(U+FF5E) 与 😀(U+1F600) 构成「UTF-8 字节序 vs UTF-16 码元序」的分歧点：
	// 字节序 ～(EF) 在 😀(F0) 之前，码元序 😀(D83D) 在 ～(FF5E) 之前
	{"～.txt", 8, mtimeBase + 5},
	{"😀.txt", 9, mtimeBase + 6},
	{"sub/b.txt", 3, mtimeBase + 10},
	{"sub/e.txt", 4, mtimeBase + 11},
	{"sub/deep/c.bin", 10, mtimeBase + 12},
	{"order/～.txt", 11, mtimeBase + 20},
	{"order/😀.txt", 12, mtimeBase + 21},
}

var fixtureDirs = []string{"", "sub", "sub/deep", "z-empty", "order"}

// caseSpec 一个对拍用例；paths 与 base 走 urlencoded 表单，rawBody 非空时原样作为请求体
type caseSpec struct {
	name     string
	method   string
	store    bool
	base     string
	paths    []string
	rawBody  string
	query    url.Values
	did      string
	didQuery bool
}

var cases = []caseSpec{
	{name: "single-file", method: "POST", store: true, paths: []string{"a.txt"}, did: testDID},
	{name: "single-dir", method: "POST", store: true, paths: []string{"sub"}, did: testDID},
	{name: "multi", method: "POST", store: true, paths: []string{"a.txt", "sub/deep"}, did: testDID},
	{name: "comma", method: "POST", store: true, paths: []string{"a.txt,big.bin"}, did: testDID},
	{name: "blank-pieces", method: "POST", store: true, paths: []string{" , a.txt , "}, did: testDID},
	{name: "trailing-slash", method: "POST", store: true, paths: []string{"sub/"}, did: testDID},
	{name: "base-sub", method: "POST", store: true, base: "sub", paths: []string{"sub/b.txt"}, did: testDID},
	{name: "base-sub-deep", method: "POST", store: true, base: "sub", paths: []string{"sub/deep"}, did: testDID},
	{name: "base-nested", method: "POST", store: true, base: "sub/deep", paths: []string{"sub/deep/c.bin"}, did: testDID},
	{name: "base-root", method: "POST", store: true, base: "/", paths: []string{"a.txt"}, did: testDID},
	{name: "empty-dir", method: "POST", store: true, paths: []string{"z-empty"}, did: testDID},
	{name: "order", method: "POST", store: true, paths: []string{"order"}, did: testDID},
	{name: "root-mixed", method: "POST", store: true, paths: []string{"sub", "order", "a.txt", "zero.bin", "中.txt", "～.txt", "😀.txt"}, did: testDID},
	{name: "missing", method: "POST", store: true, paths: []string{"nope"}, did: testDID},
	{name: "no-paths", method: "POST", store: true, did: testDID},
	{name: "empty-paths-field", method: "POST", store: true, paths: []string{""}, did: testDID},
	{name: "get", method: "GET", store: true, query: url.Values{"paths": []string{"a.txt"}}, did: testDID},
	{name: "outside-base", method: "POST", store: true, base: "sub", paths: []string{"a.txt"}, did: testDID},
	{name: "base-eq-target", method: "POST", store: true, base: "sub", paths: []string{"sub"}, did: testDID},
	{name: "base-is-parent", method: "POST", store: true, base: "sub/deep", paths: []string{"sub"}, did: testDID},
	{name: "dotdot-into-base", method: "POST", store: true, base: "sub", paths: []string{"sub/deep/../b.txt"}, did: testDID},
	{name: "escape-outside", method: "POST", store: true, paths: []string{"../../etc/passwd"}, did: testDID},
	{name: "semicolon", method: "POST", store: true, rawBody: "paths=a.txt;b.txt", did: testDID},
	{name: "bad-escape", method: "POST", store: true, rawBody: "paths=%zz", did: testDID},
	{name: "query-only", method: "POST", store: true, query: url.Values{"paths": []string{"a.txt"}}, did: testDID},
	{name: "did-query", method: "POST", store: true, paths: []string{"a.txt"}, did: testDID, didQuery: true},
	{name: "no-did", method: "POST", store: true, paths: []string{"a.txt"}},
	{name: "did-invalid", method: "POST", store: true, paths: []string{"a.txt"}, did: "XYZ123"},
	{name: "deflate", method: "POST", store: false, paths: []string{"sub"}, did: testDID},
	{name: "deflate-multi", method: "POST", store: false, paths: []string{"a.txt", "sub", "order"}, did: testDID},
}

var stampPattern = regexp.MustCompile(`Canyou-\d{8}-\d{6}\.zip`)

func main() {
	root := flag.String("root", filepath.Join("tools", "probe", "out", "a0", "ziproot"), "夹具目录")
	dbHome := flag.String("dbhome", filepath.Join("tools", "probe", "out", "a0", "zipdb"), "记账数据库目录")
	outPath := flag.String("out", "", "报告输出文件（空则写 stdout）")
	flag.Parse()

	absRoot, err := filepath.Abs(*root)
	if err != nil {
		fail("解析夹具路径失败", err)
	}
	absDB, err := filepath.Abs(*dbHome)
	if err != nil {
		fail("解析数据库路径失败", err)
	}
	// config.DatabasePath() 读 LOCALAPPDATA：必须在任何存储访问之前改掉
	if err := os.RemoveAll(absDB); err != nil {
		fail("清理数据库目录失败", err)
	}
	if err := os.Setenv("LOCALAPPDATA", absDB); err != nil {
		fail("设置 LOCALAPPDATA 失败", err)
	}
	defer storage.CloseAll()

	var report io.Writer = os.Stdout
	if *outPath != "" {
		// 直接写文件：CJK 文件名若经 PowerShell 的 stdout 管道会被按 GBK 解码后再编码，
		// 与 Kotlin 侧对不上（A2-6 的教训）
		file, err := os.Create(*outPath)
		if err != nil {
			fail("创建报告文件失败", err)
		}
		defer file.Close()
		report = file
	}

	if err := buildFixture(absRoot); err != nil {
		fail("构造夹具失败", err)
	}
	absManifest := filepath.Join(filepath.Dir(absRoot), "zipcases.txt")
	if err := writeManifest(absManifest, absRoot); err != nil {
		fail("写清单失败", err)
	}

	for _, c := range cases {
		runCase(report, absRoot, c)
	}
}

// runCase 跑单个用例并打印比对所需的一切
func runCase(report io.Writer, root string, c caseSpec) {
	form := url.Values{}
	if c.base != "" {
		form.Set("base", c.base)
	}
	for _, p := range c.paths {
		form.Add("paths", p)
	}
	body := form.Encode()
	if c.rawBody != "" {
		body = c.rawBody
	}
	query := url.Values{}
	for key, values := range c.query {
		for _, value := range values {
			query.Add(key, value)
		}
	}
	if c.did != "" && c.didQuery {
		query.Add("did", c.did)
	}
	target := "/zip"
	if len(query) > 0 {
		target += "?" + query.Encode()
	}

	before := latestRecordID(testDID)
	// 用真实 HTTP 服务端（而不是 ResponseRecorder）：Content-Length 自动补全、分块成帧
	// 都是 net/http 在写线时决定的，只有走真连接才能拿到与线上完全一致的头部
	server := httptest.NewServer(share.NewHandler(root, "", nil, "probe", nil, func() bool { return c.store }))
	defer server.Close()
	request, err := http.NewRequest(c.method, server.URL+target, strings.NewReader(body))
	if err != nil {
		fail(c.name+": 构造请求失败", err)
	}
	request.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	if c.did != "" && !c.didQuery {
		request.Header.Set("X-Device-ID", c.did)
	}
	response, err := server.Client().Do(request)
	if err != nil {
		fail(c.name+": 发送请求失败", err)
	}
	data, err := io.ReadAll(response.Body)
	_ = response.Body.Close()
	if err != nil {
		fail(c.name+": 读取响应失败", err)
	}

	fmt.Fprintf(report, "=== %s\n", c.name)
	fmt.Fprintf(report, "status: %d\n", response.StatusCode)
	fmt.Fprintf(report, "content-type: %s\n", orDash(response.Header.Get("Content-Type")))
	fmt.Fprintf(report, "content-disposition: %s\n", normalizeStamp(orDash(response.Header.Get("Content-Disposition"))))
	fmt.Fprintf(report, "content-length: %s\n", orDash(response.Header.Get("Content-Length")))
	fmt.Fprintf(report, "x-content-type-options: %s\n", orDash(response.Header.Get("X-Content-Type-Options")))
	if c.store {
		fmt.Fprintf(report, "body-length: %d\n", len(data))
		sum := sha256.Sum256(data)
		fmt.Fprintf(report, "body-sha256: %s\n", hex.EncodeToString(sum[:]))
	} else {
		// deflate 的压缩字节数由各自的 flate 实现决定，与 Kotlin 不可能相等，只比条目结构
		fmt.Fprintf(report, "body-length: -\n")
		fmt.Fprintf(report, "body-sha256: -\n")
	}
	if response.StatusCode == 200 {
		fmt.Fprintf(report, "zip: %s\n", zipSummary(data))
	}
	fmt.Fprintf(report, "record: %s\n", recordLine(testDID, before, c.store))
}

// zipSummary 解析产物 zip 的条目清单：名字|压缩方法|原始大小|CRC32
func zipSummary(data []byte) string {
	reader, err := zip.NewReader(bytes.NewReader(data), int64(len(data)))
	if err != nil {
		return "ERR:" + err.Error()
	}
	parts := make([]string, 0, len(reader.File))
	for _, f := range reader.File {
		parts = append(parts, fmt.Sprintf("%s|%d|%d|%08x", f.Name, f.Method, f.UncompressedSize64, f.CRC32))
	}
	return strings.Join(parts, ";")
}

// latestRecordID 当前该设备已落库的最大记录 ID，用作「本次请求新增了哪条」的水位线
func latestRecordID(did string) int64 {
	records, err := storage.LoadDownloads(did, 0)
	if err != nil {
		fail("读取下载记录失败", err)
	}
	var max int64
	for _, r := range records {
		if r.ID > max {
			max = r.ID
		}
	}
	return max
}

// recordLine 打印本次请求新增的下载记录（没有则 none）；deflate 模式的实际字节数
// 由压缩实现决定，与 Kotlin 无可比性，统一写成 -
func recordLine(did string, after int64, store bool) string {
	if did == "" {
		return "none"
	}
	records, err := storage.LoadDownloads(did, 0)
	if err != nil {
		return "ERR:" + err.Error()
	}
	var newest *storage.Download
	for i := range records {
		if records[i].ID <= after {
			continue
		}
		if newest == nil || records[i].ID > newest.ID {
			newest = &records[i]
		}
	}
	if newest == nil {
		return "none"
	}
	files := make([]string, 0, len(newest.Files))
	for _, f := range newest.Files {
		files = append(files, fmt.Sprintf("%s:%d:%s", f.Name, f.Size, f.Modified))
	}
	bytesText := strconv.FormatInt(newest.Bytes, 10)
	if !store {
		bytesText = "-"
	}
	return fmt.Sprintf("%s|%s|%d|%d|%s|%s|%s",
		newest.Kind, normalizeStamp(newest.Name), newest.Count, newest.Total, bytesText, newest.Status, strings.Join(files, ";"))
}

func normalizeStamp(s string) string { return stampPattern.ReplaceAllString(s, "Canyou-STAMP.zip") }

func orDash(s string) string {
	if s == "" {
		return "-"
	}
	return s
}

func fail(message string, err error) {
	fmt.Fprintln(os.Stderr, message+":", err)
	os.Exit(1)
}

// buildFixture 重建夹具目录：先建目录与文件，最后从深到浅固定修改时间
func buildFixture(root string) error {
	if err := os.RemoveAll(root); err != nil {
		return err
	}
	for _, dir := range fixtureDirs {
		full := root
		if dir != "" {
			full = filepath.Join(root, filepath.FromSlash(dir))
		}
		if err := os.MkdirAll(full, 0o755); err != nil {
			return err
		}
	}
	for _, spec := range fixtureFiles {
		full := filepath.Join(root, filepath.FromSlash(spec.path))
		content := bytes.Repeat([]byte("x"), int(spec.size))
		if err := os.WriteFile(full, content, 0o644); err != nil {
			return err
		}
		if err := setMTime(full, spec.mtime); err != nil {
			return err
		}
	}
	// 目录时间放在最后：写文件会把它改掉，从深到浅避免创建子项又改父项
	dirTimes := []struct {
		path  string
		mtime int64
	}{
		{"sub/deep", mtimeBase + 40},
		{"sub", mtimeBase + 41},
		{"z-empty", mtimeBase + 42},
		{"order", mtimeBase + 43},
		{"", mtimeBase + 44},
	}
	for _, d := range dirTimes {
		full := root
		if d.path != "" {
			full = filepath.Join(root, filepath.FromSlash(d.path))
		}
		if err := setMTime(full, d.mtime); err != nil {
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

// writeManifest 把夹具根与每个用例的请求规格写进清单，Kotlin 侧读同一份，避免两边各写一套
func writeManifest(path, root string) error {
	var buf bytes.Buffer
	fmt.Fprintf(&buf, "# root=%s\n", root)
	for _, c := range cases {
		form := url.Values{}
		if c.base != "" {
			form.Set("base", c.base)
		}
		for _, p := range c.paths {
			form.Add("paths", p)
		}
		body := form.Encode()
		if c.rawBody != "" {
			body = c.rawBody
		}
		query := url.Values{}
		for key, values := range c.query {
			for _, value := range values {
				query.Add(key, value)
			}
		}
		if c.did != "" && c.didQuery {
			query.Add("did", c.did)
		}
		target := "/zip"
		if len(query) > 0 {
			target += "?" + query.Encode()
		}
		didHeader := ""
		if c.did != "" && !c.didQuery {
			didHeader = c.did
		}
		storeFlag := "deflate"
		if c.store {
			storeFlag = "store"
		}
		fmt.Fprintf(&buf, "%s\t%s\t%s\t%s\t%s\t%s\n",
			c.name, c.method, storeFlag,
			base64.StdEncoding.EncodeToString([]byte(target)),
			base64.StdEncoding.EncodeToString([]byte(body)),
			base64.StdEncoding.EncodeToString([]byte(didHeader)))
	}
	return os.WriteFile(path, buf.Bytes(), 0o644)
}
