// 配置（`internal/config`）的 Go oracle。
//
// 这里刻意不重写规则，而是把 `%AppData%` 指向临时目录、调**真的**
// `config.LoadAppConfig` 与 `AppConfig.Save`，再读回落盘文件：配置的默认值、
// 非法值归一、限速对象「出错就整段清零」、`MarshalIndent` 的字节形状，全部由 PC 自己给出。
//
// `tools/probe/kotlin-configcheck` 读同一份步骤清单跑 `AppConfigStore` + `AppConfigJson`，
// `scripts/check-config.ps1` 逐行比对。
//
// 用法：go run ./tools/probe/goconfig -dbhome <目录> -out <报告> [-cases <清单>]
package main

import (
	"encoding/base64"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"Canyou/internal/config"
)

// 步骤行里统一用 base64 承载自由文本（路径、JSON、CJK），避免分隔符与编码问题。
const caseSep = "\t"

func b64(text string) string { return base64.StdEncoding.EncodeToString([]byte(text)) }

func dash(text string) string {
	if text == "" {
		return "-"
	}
	return text
}

func main() {
	dbHome := flag.String("dbhome", filepath.Join("tools", "probe", "out", "a0", "confighome"), "临时配置根目录")
	outPath := flag.String("out", "", "报告输出文件（空则写 stdout）")
	casesPath := flag.String("cases", "", "步骤清单输出路径")
	flag.Parse()

	absHome, err := filepath.Abs(*dbHome)
	if err != nil {
		fail("解析临时目录失败", err)
	}
	if err := os.RemoveAll(absHome); err != nil {
		fail("清理临时目录失败", err)
	}
	if err := os.MkdirAll(absHome, 0o755); err != nil {
		fail("创建临时目录失败", err)
	}

	var report *os.File
	if *outPath != "" {
		file, err := os.Create(*outPath)
		if err != nil {
			fail("创建报告文件失败", err)
		}
		defer file.Close()
		report = file
	}

	lines := buildSteps()
	cases := *casesPath
	if cases == "" {
		if *outPath != "" {
			cases = filepath.Join(filepath.Dir(*outPath), "configcases.txt")
		} else {
			cases = filepath.Join("tools", "probe", "out", "a0", "configcases.txt")
		}
	}
	if err := os.MkdirAll(filepath.Dir(cases), 0o755); err != nil {
		fail("创建清单目录失败", err)
	}
	if err := os.WriteFile(cases, []byte(strings.Join(lines, "\n")+"\n"), 0o644); err != nil {
		fail("写步骤清单失败", err)
	}

	var out *os.File = os.Stdout
	if report != nil {
		out = report
	}
	p := &probe{home: absHome, out: out, caseNo: 0}
	for _, line := range lines {
		p.run(line)
	}
}

func fail(message string, err error) {
	fmt.Fprintf(os.Stderr, "%s: %v\n", message, err)
	os.Exit(2)
}

type probe struct {
	home   string // 假装成 %AppData% 的目录
	out    *os.File
	caseNo int
}

func (p *probe) printf(format string, args ...any) {
	fmt.Fprintf(p.out, format, args...)
}

// ---- 步骤清单 ----

// saveSpec 是一组 "key=value" 用 `;` 连接；空值也要保留（`port=` 合法）。
type saveSpec map[string]string

const (
	specDir    = "dir"
	specUpload = "upload"
	specPort   = "port"
	specIP     = "ip"
	specHash   = "hash"
	specPass   = "pass"
	specZip    = "zip"
	specBW     = "bw"
)

func buildSteps() []string {
	load := func(content string) string { return "load" + caseSep + b64(content) }
	missing := "load" + caseSep + "-"
	save := func(spec string) string { return "save" + caseSep + b64(spec) }
	rate := func(text string) string { return "rate" + caseSep + b64(text) }

	full := `{"bandwidth":{"per_ip_upload_bytes_per_second":1000000,"per_ip_download_bytes_per_second":2000000,` +
		`"total_upload_bytes_per_second":3000000,"total_download_bytes_per_second":0},` +
		`"directory":"/srv/share","upload_directory":"/srv/up","port":"9090",` +
		`"selected_ip":"192.168.1.5","password_hash":"ab12","password":"p@ss","zip_mode":"deflate"}`

	steps := []string{
		// ---- 读配置 ----
		missing,
		load(`{}`),
		load(full),
		load(`{"port":""}`),
		load(`{"zip_mode":"deflate"}`),
		load(`{"zip_mode":"STORE"}`),
		load(`{"zip_mode":"gzip"}`),
		load(`{"zip_mode":null}`),
		load(`{"bandwidth":{"per_ip_upload_bytes_per_second":0}}`),
		load(`{"bandwidth":{"total_upload_bytes_per_second":-1}}`),
		load(`{"bandwidth":{"total_download_bytes_per_second":10000000001}}`),
		load(`{"bandwidth":[]}`),
		load(`{"bandwidth":null}`),
		load(`{"bandwidth":"x"}`),
		load(`{"bandwidth":true}`),
		load(`null`),
		load(`{"port":`),
		load(`{"port":"1",`),
		load(`{"port":8080,"directory":"/x"}`),
		load(`{"port":"1","port":"2"}`),
		load(`{"Port":"9000","ZIP_MODE":"deflate","Bandwidth":{"PER_IP_UPLOAD_BYTES_PER_SECOND":5}}`),
		load(`{"nope":{"a":[1,2,{"b":null}]},"port":"81"}`),
		load(`{"bandwidth":{"per_ip_upload_bytes_per_second":null,"x":1}}`),
		load(`{"port":"1111"} {"port":"2222"}`),
		load(`[]`),
		load(`{"directory":"a\/b\u003cc\u003e\n\ud83d\ude00中"}`),
		load(`{"bandwidth":{"per_ip_upload_bytes_per_second":1e6}}`),
		load(`{"bandwidth":{"per_ip_upload_bytes_per_second":9223372036854775808}}`),
		load(`{"password":null,"password_hash":"h"}`),
		load("{\"directory\":\"\u00a0前后空白\u00a0\"}"),

		// ---- 写配置（再读回来做一次往返）----
		save(""),
		save("dir=/srv/共享;upload=/srv/up;port=9090;ip=10.0.0.7;hash=ab12;pass=<p@ss&>;zip=deflate;bw=1000000,2000000,3000000,4000000"),
		save("bw=-1,0,0,0"),
		save("bw=0,0,0,10000000001"),
		save("port=;zip=gzip"),
		save("dir=带空格 的目录;pass=密码😀"),

		// ---- 限速数值 ----
		rate("0"),
		rate("1"),
		rate("1.5"),
		rate(" 2 "),
		rate("0.000001"),
		rate("10000"),
		rate("10000.000001"),
		rate("10001"),
		rate("-1"),
		rate("1."),
		rate(".5"),
		rate(""),
		rate("1.2.3"),
		rate("abc"),
		rate("1e3"),
		rate("00001"),
		rate("0.0000009"),
		rate("0.999999"),
		rate("\u00a010\u00a0"),

		// ---- 限速格式化 ----
		"fmt" + caseSep + "0",
		"fmt" + caseSep + "1",
		"fmt" + caseSep + "999999",
		"fmt" + caseSep + "1000000",
		"fmt" + caseSep + "1500000",
		"fmt" + caseSep + "10000000",
		"fmt" + caseSep + "10000000000",

		// ---- 密码哈希 ----
		"hash" + caseSep + b64(""),
		"hash" + caseSep + b64("abc"),
		"hash" + caseSep + b64("密码😀"),
	}
	return steps
}

// ---- 执行 ----

func (p *probe) run(line string) {
	p.printf("# %s\n", line)
	fields := strings.Split(line, caseSep)
	switch fields[0] {
	case "load":
		p.caseNo++
		content := fields[1]
		if content != "-" {
			content = unb64(content)
		}
		p.load(content)
	case "save":
		p.caseNo++
		p.save(fields[1])
	case "rate":
		p.printf("rate %s\n", p.rate(fields[1]))
	case "fmt":
		p.printf("fmt %s\n", dash(b64(config.FormatBandwidthRate(atoi(fields[1])))))
	case "hash":
		p.printf("hash %s\n", dash(b64(config.HashAccessPassword(unb64(fields[1])))))
	default:
		p.printf("fatal 未知步骤 %s\n", fields[0])
	}
}

// caseDir 给每个用例一个干净的 %AppData%，避免上一例的 config.json 影响下一例。
func (p *probe) caseDir() string {
	return filepath.Join(p.home, "case"+strconv.Itoa(p.caseNo))
}

func (p *probe) load(content string) {
	dir := p.caseDir()
	if err := os.MkdirAll(dir, 0o755); err != nil {
		p.printf("fatal mkdir %v\n", err)
		return
	}
	if content != "-" {
		appDir := filepath.Join(dir, "Canyou")
		if err := os.MkdirAll(appDir, 0o755); err != nil {
			p.printf("fatal mkdir %v\n", err)
			return
		}
		if err := os.WriteFile(filepath.Join(appDir, "config.json"), []byte(content), 0o600); err != nil {
			p.printf("fatal write %v\n", err)
			return
		}
	}
	if err := os.Setenv("AppData", dir); err != nil {
		p.printf("fatal env %v\n", err)
		return
	}
	p.printConfig(config.LoadAppConfig())
}

func (p *probe) save(encoded string) {
	dir := p.caseDir()
	if err := os.MkdirAll(dir, 0o755); err != nil {
		p.printf("fatal mkdir %v\n", err)
		return
	}
	if err := os.Setenv("AppData", dir); err != nil {
		p.printf("fatal env %v\n", err)
		return
	}
	limits := config.DefaultBandwidthLimits()
	cfg := config.AppConfig{Port: config.DefaultPort, Bandwidth: limits, ZipMode: config.ZipModeStore}
	for _, pair := range splitSpec(unb64(encoded)) {
		key, value, _ := strings.Cut(pair, "=")
		switch key {
		case specDir:
			cfg.Directory = value
		case specUpload:
			cfg.UploadDirectory = value
		case specPort:
			cfg.Port = value
		case specIP:
			cfg.SelectedIP = value
		case specHash:
			cfg.PasswordHash = value
		case specPass:
			cfg.Password = value
		case specZip:
			cfg.ZipMode = value
		case specBW:
			cfg.Bandwidth = parseLimits(value)
		}
	}
	err := cfg.Save()
	path := filepath.Join(dir, "Canyou", "config.json")
	if err != nil {
		p.printf("save err %s\n", dash(b64(err.Error())))
	} else {
		data, readErr := os.ReadFile(path)
		if readErr != nil {
			p.printf("fatal read %v\n", readErr)
			return
		}
		p.printf("save ok %s\n", dash(b64(string(data))))
	}
	_, statErr := os.Stat(path)
	p.printf("file %t\n", statErr == nil)
	if err == nil {
		p.printConfig(config.LoadAppConfig())
	}
}

func (p *probe) rate(encoded string) string {
	value, err := config.ParseBandwidthRate(unb64(encoded))
	if err != nil {
		return "err " + dash(b64(err.Error()))
	}
	return "ok " + strconv.FormatInt(value, 10)
}

func (p *probe) printConfig(cfg config.AppConfig) {
	p.printf("cfg bw %d,%d,%d,%d dir %s upload %s port %s ip %s hash %s pass %s zip %s\n",
		cfg.Bandwidth.PerIPUpload, cfg.Bandwidth.PerIPDownload, cfg.Bandwidth.TotalUpload, cfg.Bandwidth.TotalDownload,
		dash(b64(cfg.Directory)), dash(b64(cfg.UploadDirectory)), dash(b64(cfg.Port)), dash(b64(cfg.SelectedIP)),
		dash(b64(cfg.PasswordHash)), dash(b64(cfg.Password)), dash(b64(cfg.ZipMode)))
}

func parseLimits(text string) config.BandwidthLimits {
	parts := strings.Split(text, ",")
	values := make([]int64, 4)
	for i := 0; i < 4 && i < len(parts); i++ {
		values[i] = atoi(parts[i])
	}
	return config.BandwidthLimits{
		PerIPUpload: values[0], PerIPDownload: values[1], TotalUpload: values[2], TotalDownload: values[3],
	}
}

// splitSpec 按 `;` 切开，但保留空串（`save("")` 表示一个字段都不设）
func splitSpec(text string) []string {
	if text == "" {
		return nil
	}
	return strings.Split(text, ";")
}

func unb64(text string) string {
	raw, err := base64.StdEncoding.DecodeString(text)
	if err != nil {
		fail("base64 解码失败", err)
	}
	return string(raw)
}

func atoi(text string) int64 {
	value, err := strconv.ParseInt(text, 10, 64)
	if err != nil {
		fail("解析整数失败: "+text, err)
	}
	return value
}
