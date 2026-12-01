// 页面壳渲染（`internal/webui`）的 Go oracle。
//
// 直接调 `webui.RenderFiles` / `webui.RenderGate`（真模板、真内联注入），把每个用例的
// HTML 写到 `-dir` 下，报告里只留长度与 sha256：两边报告逐行相等且产物逐字节相等，
// 才算「同一份模板 + 同一套转义语义」。
//
// 用法：go run ./tools/probe/gowebui -dir <HTML 目录> -out <报告> [-cases <清单>]
package main

import (
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"Canyou/internal/webui"
)

const caseSep = "\t"

func b64(text string) string { return base64.StdEncoding.EncodeToString([]byte(text)) }

func dash(text string) string {
	if text == "" {
		return "-"
	}
	return text
}

func main() {
	dir := flag.String("dir", filepath.Join("tools", "probe", "out", "a0", "webui", "go"), "HTML 产物目录")
	outPath := flag.String("out", "", "报告输出文件（空则写 stdout）")
	casesPath := flag.String("cases", "", "步骤清单输出路径")
	flag.Parse()

	if err := os.RemoveAll(*dir); err != nil {
		fail("清理产物目录失败", err)
	}
	if err := os.MkdirAll(*dir, 0o755); err != nil {
		fail("创建产物目录失败", err)
	}

	lines := buildSteps()
	cases := *casesPath
	if cases == "" {
		if *outPath != "" {
			cases = filepath.Join(filepath.Dir(*outPath), "webuicases.txt")
		} else {
			cases = filepath.Join("tools", "probe", "out", "a0", "webuicases.txt")
		}
	}
	if err := os.MkdirAll(filepath.Dir(cases), 0o755); err != nil {
		fail("创建清单目录失败", err)
	}
	if err := os.WriteFile(cases, []byte(strings.Join(lines, "\n")+"\n"), 0o644); err != nil {
		fail("写步骤清单失败", err)
	}

	var out *os.File = os.Stdout
	if *outPath != "" {
		file, err := os.Create(*outPath)
		if err != nil {
			fail("创建报告文件失败", err)
		}
		defer file.Close()
		out = file
	}

	for index, line := range lines {
		id := strconv.Itoa(index + 1)
		fields := strings.Split(line, caseSep)
		fmt.Fprintf(out, "# %s\n", line)
		var body []byte
		var err error
		switch fields[0] {
		case "files":
			data := webui.FilesData{
				CanUpload: fields[1] == "1",
				CanChat:   fields[2] == "1",
				ClientIP:  unb64(fields[3]),
				Version:   unb64(fields[4]),
			}
			body, err = renderFiles(data)
		case "gate":
			body, err = renderGate(unb64(fields[1]), unb64(fields[2]))
		default:
			fmt.Fprintf(out, "fatal 未知步骤 %s\n", fields[0])
			continue
		}
		if err != nil {
			fmt.Fprintf(out, "%s %s err %s\n", fields[0], id, dash(b64(err.Error())))
			continue
		}
		path := filepath.Join(*dir, id+".html")
		if writeErr := os.WriteFile(path, body, 0o644); writeErr != nil {
			fail("写 HTML 产物失败", writeErr)
		}
		fmt.Fprintf(out, "%s %s len %d sha256 %s\n", fields[0], id, len(body), sha256Hex(body))
	}
}

func fail(message string, err error) {
	fmt.Fprintf(os.Stderr, "%s: %v\n", message, err)
	os.Exit(2)
}

// ---- 用例清单 ----

func buildSteps() []string {
	files := func(upload, chat bool, clientIP, version string) string {
		flag := func(value bool) string {
			if value {
				return "1"
			}
			return "0"
		}
		return strings.Join([]string{
			"files", flag(upload), flag(chat), b64(clientIP), b64(version),
		}, caseSep)
	}
	gate := func(target, version string) string {
		return strings.Join([]string{"gate", b64(target), b64(version)}, caseSep)
	}
	evil := "<b>&\"'`+=</b>"
	return []string{
		// ---- 页面壳：四个字段的四种开关组合 ----
		files(true, true, "192.168.1.42", "2.0.0"),
		files(false, false, "192.168.1.42", "2.0.0"),
		files(true, false, "192.168.1.42", "2.0.0"),
		files(false, true, "192.168.1.42", "2.0.0"),
		// ---- 版本为空回 dev ----
		files(true, true, "192.168.1.42", ""),
		// ---- 需要转义的值 ----
		files(true, true, evil, evil),
		files(true, true, "内网·设备😀", "v1.2.3-测试"),
		files(true, true, "", ""),
		files(false, true, "fe80::1%wlan0", "2.0.0+build.7"),

		// ---- 密码页：next 只允许站内路径 ----
		gate("/files?path=a", "2.0.0"),
		gate("/", "2.0.0"),
		gate("/index.html#top", ""),
		gate("//evil.com/x", "2.0.0"),
		gate("http://evil.com/", "2.0.0"),
		gate("", ""),
		gate("relative/path", "2.0.0"),
		gate("/a\"b", "2.0.0"),
		gate("/a`b", "2.0.0"),
		gate("/a<b>", "2.0.0"),
		gate("/a b", "2.0.0"),
		gate("/a\\b", "2.0.0"),
		gate("/a\nb", "2.0.0"),
		gate("/a\rb", "2.0.0"),
		gate("/a+b=c", "2.0.0"),
		gate("/路径/文件?x=1&y=2", "2.0.0"),
		gate(evil, evil),
	}
}

// ---- 渲染 ----

func renderFiles(data webui.FilesData) ([]byte, error) {
	var buf strings.Builder
	if err := webui.RenderFiles(&buf, data); err != nil {
		return nil, err
	}
	return []byte(buf.String()), nil
}

func renderGate(target, version string) ([]byte, error) {
	var buf strings.Builder
	if err := webui.RenderGate(&buf, target, version); err != nil {
		return nil, err
	}
	return []byte(buf.String()), nil
}

func sha256Hex(data []byte) string {
	sum := sha256.Sum256(data)
	return hex.EncodeToString(sum[:])
}

func unb64(text string) string {
	raw, err := base64.StdEncoding.DecodeString(text)
	if err != nil {
		fail("base64 解码失败", err)
	}
	return string(raw)
}
