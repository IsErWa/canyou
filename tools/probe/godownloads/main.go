// 下载记账（`share.DownloadRecorder` + `storage/downloads.go` + `POST /api/downloads`）的 Go oracle。
//
// 记账语义（running/done/aborted、preview 合并窗口、保留条数裁剪、进行中不可删、启动清理）
// 与接口响应（`/api/downloads` 的 JSON）都是 A2-9 的移植对象。这里用一串**步骤**驱动真实的
// 记账器与 bbolt 存储，把状态快照与响应逐行打印；`tools/probe/kotlin-downloadscheck` 读同一份
// 步骤清单跑 Kotlin 实现，`scripts/check-downloads.ps1` 逐行比对。
//
// 步骤清单既是输入也是唯一的事实来源：Go 侧先从同一批字符串里执行，再写盘给 Kotlin 读，
// 两边不可能因为「各自硬编码一套用例」而分叉。
//
// 时间戳（RFC3339Nano）两边各自取时钟，打印时统一归一化成 TS；其余字段逐字比对。
//
// 用法：go run ./tools/probe/godownloads -dbhome <数据库目录> -out <报告> [-cases <清单>]
package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"flag"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"

	"Canyou/internal/share"
	"Canyou/internal/storage"
)

// 两个合法设备指纹（8–64 位小写十六进制）；分桶靠它们区分归属
const (
	didA = "0123456789abcdef0123"
	didB = "fedcba9876543210fedc"
	didC = "00112233445566778899"
)

// handle 对应 `*share.downloadTransfer` 的导出方法集：类型本身不可命名，方法可用
type handle interface {
	Wrap(http.ResponseWriter) http.ResponseWriter
	Complete(*http.Request)
}

type probe struct {
	rec     *share.DownloadRecorder
	handles []handle
	// declared 每个句柄在 write 步骤里声明的 Content-Length（-1 表示未声明）
	declared []int64
	report   io.Writer
}

func main() {
	dbHome := flag.String("dbhome", filepath.Join("tools", "probe", "out", "a0", "dldb"), "记账数据库目录")
	outPath := flag.String("out", "", "报告输出文件（空则写 stdout）")
	casesPath := flag.String("cases", "", "步骤清单输出路径（空则与报告同目录）")
	flag.Parse()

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
			cases = filepath.Join(filepath.Dir(*outPath), "downloadcases.txt")
		} else {
			cases = filepath.Join("tools", "probe", "out", "a0", "downloadcases.txt")
		}
	}
	if err := os.MkdirAll(filepath.Dir(cases), 0o755); err != nil {
		fail("创建清单目录失败", err)
	}
	if err := os.WriteFile(cases, []byte(strings.Join(lines, "\n")+"\n"), 0o644); err != nil {
		fail("写用例清单失败", err)
	}

	p := &probe{rec: share.NewDownloadRecorder(), report: report}
	for index, line := range lines {
		p.run(index, line)
	}
}

// ---- 步骤清单 ----

func b64(text string) string { return base64.StdEncoding.EncodeToString([]byte(text)) }

// buildSteps 生成步骤清单。字段一律用 tab 分隔，自由文本先 base64，避免中文或空白被拆错。
func buildSteps() []string {
	const (
		t1 = "2023-11-14T22:13:21Z"
		t2 = "2023-11-14T22:13:22Z"
		t3 = "2023-11-14T22:13:23Z"
	)
	steps := []string{
		"reset",
		"dump\t" + didA,

		// 1) 单文件下载：Begin 落 running → 写实体（声明长度=文件大小）→ Complete 覆盖 total
		"begin\tfile\t" + b64("a.txt") + "\t" + b64("a.txt:5:"+t1) + "\t1\t0\theader\t" + didA,
		"write\t0\t5\t5",
		"complete\t0",
		"dump\t" + didA,

		// 2) zip 打包：Begin 时声明总大小为 0，写实体时由 Content-Length 捕获
		"begin\tzip\t" + b64("Canyou-20231114-221321.zip (打包 3 项)") + "\t" +
			b64("a.txt:5:"+t1+";b.txt:3:"+t2+";sub/c.bin:10:"+t3) + "\t3\t0\theader\t" + didA,
		"write\t1\t1234\t1234",
		"complete\t1",

		// 3) zip deflate：未声明长度，total 保持 Begin 给的值（0），只有实际字节
		"begin\tzip\t" + b64("Canyou-20231114-221322.zip") + "\t" + b64("sub/c.bin:10:"+t3) + "\t1\t0\theader\t" + didA,
		"write\t2\t321\t-1",
		"complete\t2",
		"dump\t" + didA,

		// 4) preview 合并：5 分钟窗口内同文件同名的 done 记录并成一条（bytes/total 累加、count++）
		"begin\tpreview\t" + b64("v.mp4") + "\t" + b64("v.mp4:900:"+t1) + "\t0\t0\theader\t" + didA,
		"write\t3\t900\t900",
		"complete\t3",
		"dump\t" + didA,
		"begin\tpreview\t" + b64("v.mp4") + "\t" + b64("v.mp4:900:"+t1) + "\t0\t0\theader\t" + didA,
		"write\t4\t900\t900",
		"complete\t4",
		"dump\t" + didA,

		// 5) 同名但不同文件（name 不同）不合并
		"begin\tpreview\t" + b64("other.mp4") + "\t" + b64("other.mp4:100:"+t2) + "\t0\t0\theader\t" + didA,
		"write\t5\t100\t100",
		"complete\t5",

		// 6) aborted 的 preview 既不合并也不改写历史
		"begin\tpreview\t" + b64("v.mp4") + "\t" + b64("v.mp4:900:"+t1) + "\t0\t0\theader\t" + didA,
		"write\t6\t50\t50",
		"abort\t6",
		"dump\t" + didA,

		// 7) 设备指纹取值：无 did / 非法 did 不记账，头非法时回落到 query
		"begin\tfile\t" + b64("nope.txt") + "\t" + b64("") + "\t0\t0\tnone\t",
		"begin\tfile\t" + b64("nope.txt") + "\t" + b64("") + "\t0\t0\tinvalid\t" + didA,
		"begin\tfile\t" + b64("fallback.txt") + "\t" + b64("") + "\t0\t0\tfallback\t" + didA,
		"complete\t7",
		"begin\tfile\t" + b64("query.txt") + "\t" + b64("") + "\t0\t0\tquery\t" + didA,
		"complete\t8",
		// 非法 kind：Begin 拿到句柄但落库失败（storageID=0），Complete 不再写
		"begin\tbogus\t" + b64("bad") + "\t" + b64("") + "\t0\t0\theader\t" + didA,
		"write\t9\t10\t-1",
		"complete\t9",
		"dump\t" + didA,

		// 8) 保留条数：设成 2 后立即裁剪到最新两条
		"retention\t" + didA + "\t2",
		"dump\t" + didA,

		// 9) 直接落库（append）的合并窗口边界：恰好 5 分钟仍合并，5 分 1 秒不再合并
		"append\t" + didB + "\tpreview\t" + b64("x.mp4") + "\t" + b64("") + "\t0\t10\t10\t" + t1 + "\t" + t1 + "\tdone",
		"append\t" + didB + "\tpreview\t" + b64("x.mp4") + "\t" + b64("") + "\t0\t10\t10\t2023-11-14T22:18:21Z\t2023-11-14T22:18:21Z\tdone",
		"dump\t" + didB,
		"append\t" + didB + "\tpreview\t" + b64("x.mp4") + "\t" + b64("") + "\t0\t10\t10\t2023-11-14T22:23:22Z\t2023-11-14T22:23:22Z\tdone",
		"dump\t" + didB,

		// 10) 向后探测上限：8 条无关记录之后就看不到更早的同名预览
		"append\t" + didC + "\tpreview\t" + b64("keep.mp4") + "\t" + b64("") + "\t0\t7\t7\t" + t1 + "\t" + t1 + "\tdone",
		"append\t" + didC + "\tfile\t" + b64("f1") + "\t" + b64("") + "\t0\t1\t1\t" + t1 + "\t" + t1 + "\tdone",
		"append\t" + didC + "\tfile\t" + b64("f2") + "\t" + b64("") + "\t0\t1\t1\t" + t1 + "\t" + t1 + "\tdone",
		"append\t" + didC + "\tfile\t" + b64("f3") + "\t" + b64("") + "\t0\t1\t1\t" + t1 + "\t" + t1 + "\tdone",
		"append\t" + didC + "\tfile\t" + b64("f4") + "\t" + b64("") + "\t0\t1\t1\t" + t1 + "\t" + t1 + "\tdone",
		"append\t" + didC + "\tfile\t" + b64("f5") + "\t" + b64("") + "\t0\t1\t1\t" + t1 + "\t" + t1 + "\tdone",
		"append\t" + didC + "\tfile\t" + b64("f6") + "\t" + b64("") + "\t0\t1\t1\t" + t1 + "\t" + t1 + "\tdone",
		"append\t" + didC + "\tfile\t" + b64("f7") + "\t" + b64("") + "\t0\t1\t1\t" + t1 + "\t" + t1 + "\tdone",
		"append\t" + didC + "\tfile\t" + b64("f8") + "\t" + b64("") + "\t0\t1\t1\t" + t1 + "\t" + t1 + "\tdone",
		"append\t" + didC + "\tpreview\t" + b64("keep.mp4") + "\t" + b64("") + "\t0\t1\t1\t2023-11-14T22:01:00Z\t2023-11-14T22:01:00Z\tdone",
		"dump\t" + didC,

		// 11) 参数校验：非法 kind / 非法 id / 越界保留条数
		"start\t" + didB + "\tbogus\t" + b64("x") + "\t" + b64("") + "\t0\t0\t" + t1,
		"start\t\tfile\t" + b64("x") + "\t" + b64("") + "\t0\t0\t" + t1,
		"finish\t" + didB + "\t0\t" + t1 + "\t1\t1\tdone",
		"finish\t" + didB + "\t999\t" + t1 + "\t1\t1\tdone",
		"retention\t" + didB + "\t-1",
		"retention\t" + didB + "\t100001",
		"retention\t" + didB + "\t0",

		// 12) 删除：跳过 running、忽略不存在与非法 id
		"delete\t" + didB + "\t1,2,0,-3,999",
		"begin\tfile\t" + b64("running.bin") + "\t" + b64("running.bin:3:"+t2) + "\t1\t0\theader\t" + didB,
		"dump\t" + didB,
		"delete\t" + didB + "\t1,2,3,4,5",
		"dump\t" + didB,

		// 13) 清空：running 记录也一并清掉，保留条数设置不动
		"clear\t" + didB,
		"dump\t" + didB,

		// 14) 启动清理：把残留 running 改写成 aborted（跨设备）
		"begin\tzip\t" + b64("stale.zip") + "\t" + b64("a:1:"+t1) + "\t1\t0\theader\t" + didB,
		"begin\tpreview\t" + b64("stale.mp4") + "\t" + b64("") + "\t0\t0\theader\t" + didC,
		"markstale",
		"dump\t" + didB,
		"dump\t" + didC,

		// 15) HTTP 接口：方法、设备指纹、清空/删除/保留条数、坏 JSON
		"http\tGET\theader\t" + didA + "\t/api/downloads\t",
		"http\tPOST\tnone\t\t/api/downloads\t" + b64("{}"),
		"http\tPOST\tinvalid\t" + didA + "\t/api/downloads\t" + b64("{}"),
		"http\tPOST\theader\t" + didA + "\t/api/downloads\t",
		"http\tPOST\theader\t" + didA + "\t/api/downloads\t" + b64("{\"action\":\"nope\"}"),
		"http\tPOST\tquery\t" + didA + "\t/api/downloads\t" + b64("{\"action\":\"delete\",\"ids\":[2,3]}"),
		"http\tPOST\theader\t" + didA + "\t/api/downloads\t" + b64("{\"action\":\"delete\",\"ids\":[1,\"x\"]}"),
		"http\tPOST\theader\t" + didA + "\t/api/downloads\t" + b64("{\"action\":\"retention\",\"limit\":2}"),
		"http\tPOST\theader\t" + didA + "\t/api/downloads\t" + b64("{\"action\":\"retention\",\"limit\":-1}"),
		"http\tPOST\theader\t" + didA + "\t/api/downloads\t" + b64("{\"action\":\"retention\",\"limit\":1.5}"),
		"http\tPOST\theader\t" + didA + "\t/api/downloads\t" + b64("{\"action\":\"clear\"}"),
		"http\tPOST\theader\t" + didA + "\t/api/downloads\t" + b64("{\"action\":\"clear\",\"unknown\":{\"deep\":[1,2,{\"x\":null}]}}"),
		"http\tPOST\theader\t" + didA + "\t/api/downloads\t" + b64("{\"action\":\""+strings.Repeat("z", 70000)+"\"}"),
		"dump\t" + didA,
	}
	return steps
}

// ---- 步骤执行 ----

func (p *probe) run(index int, line string) {
	fields := strings.Split(line, "\t")
	op := fields[0]
	fmt.Fprintf(p.report, "=== %02d %s\n", index, op)
	switch op {
	case "reset":
		fmt.Fprintln(p.report, "ok")
	case "dump":
		p.dump(fields[1])
	case "begin":
		p.begin(fields)
	case "start":
		p.start(fields)
	case "append":
		p.append(fields)
	case "finish":
		id := atoi64(fields[2])
		err := storage.FinishDownload(fields[1], id, fields[3], atoi64(fields[4]), atoi64(fields[5]), fields[6])
		reportErr(p.report, err)
	case "write":
		p.write(fields)
	case "complete":
		p.complete(fields, false)
	case "abort":
		p.complete(fields, true)
	case "retention":
		reportErr(p.report, storage.SetDownloadRetention(fields[1], atoi(fields[2])))
	case "clear":
		removed, err := storage.ClearDownloads(fields[1])
		if err != nil {
			fmt.Fprintf(p.report, "err: %v\n", err)
			return
		}
		fmt.Fprintf(p.report, "removed: %d\n", removed)
	case "delete":
		removed, err := storage.DeleteDownloads(fields[1], parseIDs(fields[2]))
		if err != nil {
			fmt.Fprintf(p.report, "err: %v\n", err)
			return
		}
		fmt.Fprintf(p.report, "removed: %d\n", removed)
	case "markstale":
		reportErr(p.report, storage.MarkStaleRunning())
	case "http":
		p.http(fields)
	default:
		fail("未知步骤", fmt.Errorf("%s", line))
	}
}

func (p *probe) dump(did string) {
	records, err := storage.LoadDownloads(did, 0)
	if err != nil {
		fmt.Fprintf(p.report, "load: err %v\n", err)
		return
	}
	fmt.Fprintf(p.report, "active: %d\n", p.rec.ActiveCount(did))
	if retention, rerr := storage.GetDownloadRetention(did); rerr != nil {
		fmt.Fprintf(p.report, "retention: err %v\n", rerr)
	} else {
		fmt.Fprintf(p.report, "retention: %d\n", retention)
	}
	for _, record := range records {
		fmt.Fprintf(p.report, "rec: %s\n", normalize(recordText(record)))
	}
}

func (p *probe) begin(fields []string) {
	kind := fields[1]
	name := unb64(fields[2])
	files := parseFiles(unb64(fields[3]))
	count := atoi(fields[4])
	total := atoi64(fields[5])
	req := httptest.NewRequest("GET", "/share/x", nil)
	attachDid(req, fields[6], fields[7])
	h := p.rec.Begin(req, kind, name, files, count, total)
	if h == nil {
		fmt.Fprintln(p.report, "handle: none")
		return
	}
	p.handles = append(p.handles, h)
	p.declared = append(p.declared, -1)
	fmt.Fprintf(p.report, "handle: %d\n", len(p.handles)-1)
}

func (p *probe) start(fields []string) {
	record, err := storage.StartDownload(fields[1], storage.Download{
		Kind:    fields[2],
		Name:    unb64(fields[3]),
		Files:   parseFiles(unb64(fields[4])),
		Count:   atoi(fields[5]),
		Total:   atoi64(fields[6]),
		Started: fields[7],
	})
	if err != nil {
		fmt.Fprintf(p.report, "err: %v\n", err)
		return
	}
	fmt.Fprintf(p.report, "id: %d\n", record.ID)
}

func (p *probe) append(fields []string) {
	record, err := storage.AppendDownload(fields[1], storage.Download{
		Kind:    fields[2],
		Name:    unb64(fields[3]),
		Files:   parseFiles(unb64(fields[4])),
		Count:   atoi(fields[5]),
		Total:   atoi64(fields[6]),
		Bytes:   atoi64(fields[7]),
		Started: fields[8],
		Ended:   fields[9],
		Status:  fields[10],
	})
	if err != nil {
		fmt.Fprintf(p.report, "err: %v\n", err)
		return
	}
	fmt.Fprintf(p.report, "id: %d\n", record.ID)
}

func (p *probe) write(fields []string) {
	index := atoi(fields[1])
	count := atoi(fields[2])
	declared := atoi64(fields[3])
	p.declared[index] = declared
	recorder := httptest.NewRecorder()
	if declared >= 0 {
		recorder.Header().Set("Content-Length", strconv.FormatInt(declared, 10))
	}
	sink := p.handles[index].Wrap(recorder)
	if _, err := sink.Write(bytes.Repeat([]byte("x"), count)); err != nil {
		fmt.Fprintf(p.report, "err: %v\n", err)
		return
	}
	fmt.Fprintf(p.report, "written: %d\n", count)
}

func (p *probe) complete(fields []string, abort bool) {
	index := atoi(fields[1])
	req := httptest.NewRequest("GET", "/share/a.txt", nil)
	if abort {
		ctx, cancel := context.WithCancel(req.Context())
		cancel()
		req = req.WithContext(ctx)
	}
	p.handles[index].Complete(req)
	fmt.Fprintf(p.report, "declared: %s\n", dashInt(p.declared[index]))
}

func (p *probe) http(fields []string) {
	method := fields[1]
	mode := fields[2]
	did := fields[3]
	target := fields[4]
	body := unb64(fields[5])

	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		p.rec.ServeAPI(writer, request)
	}))
	defer server.Close()

	var reader io.Reader
	if body != "" {
		reader = strings.NewReader(body)
	}
	request, err := http.NewRequest(method, server.URL+target, reader)
	if err != nil {
		fail("构造请求失败", err)
	}
	attachDid(request, mode, did)
	response, err := server.Client().Do(request)
	if err != nil {
		fail("发送请求失败", err)
	}
	data, err := io.ReadAll(response.Body)
	_ = response.Body.Close()
	if err != nil {
		fail("读取响应失败", err)
	}

	fmt.Fprintf(p.report, "status: %d\n", response.StatusCode)
	fmt.Fprintf(p.report, "content-type: %s\n", orDash(response.Header.Get("Content-Type")))
	fmt.Fprintf(p.report, "cache-control: %s\n", orDash(response.Header.Get("Cache-Control")))
	// 实体里的时间戳两边长度不同（Go 带纳秒、Kotlin 固定整秒），因此比「成帧方式 + 归一化后的字节数」
	// 而不是原始 Content-Length；归一化前两者长度必然不等
	fmt.Fprintf(p.report, "framing: %s\n", framing(response))
	fmt.Fprintf(p.report, "body-length: %d\n", len(normalize(strings.TrimSuffix(string(data), "\n"))))
	fmt.Fprintf(p.report, "x-content-type-options: %s\n", orDash(response.Header.Get("X-Content-Type-Options")))
	fmt.Fprintf(p.report, "body: %s\n", normalize(strings.TrimSuffix(string(data), "\n")))
}

// ---- 装配 ----

// framing 响应成帧：显式长度 / 分块 / 断连收尾
func framing(response *http.Response) string {
	if len(response.TransferEncoding) > 0 {
		return strings.Join(response.TransferEncoding, ",")
	}
	if response.ContentLength >= 0 {
		return "length"
	}
	return "close"
}

// attachDid 按步骤里声明的模式挂设备指纹
func attachDid(request *http.Request, mode, did string) {
	switch mode {
	case "header":
		request.Header.Set("X-Device-ID", did)
	case "query":
		query := request.URL.Query()
		query.Set("did", did)
		request.URL.RawQuery = query.Encode()
	case "invalid":
		request.Header.Set("X-Device-ID", "XYZ123")
	case "fallback":
		// 头非法时回落到 query（didOf 的优先级）
		request.Header.Set("X-Device-ID", "XYZ123")
		query := request.URL.Query()
		query.Set("did", did)
		request.URL.RawQuery = query.Encode()
	case "none":
	}
}

func recordText(record storage.Download) string {
	files := "-"
	if len(record.Files) > 0 {
		parts := make([]string, 0, len(record.Files))
		for _, file := range record.Files {
			parts = append(parts, fmt.Sprintf("%s:%d:%s", file.Name, file.Size, file.Modified))
		}
		files = strings.Join(parts, ";")
	}
	return fmt.Sprintf("%d|%s|%s|%d|%d|%d|%s|%s|%s|%s",
		record.ID, record.Kind, record.Name, record.Count, record.Total, record.Bytes,
		record.Started, record.Ended, record.Status, files)
}

func parseFiles(spec string) []storage.DownloadFile {
	if spec == "" {
		return nil
	}
	var files []storage.DownloadFile
	for _, part := range strings.Split(spec, ";") {
		pieces := strings.SplitN(part, ":", 3)
		if len(pieces) < 2 {
			continue
		}
		file := storage.DownloadFile{Name: pieces[0], Size: atoi64(pieces[1])}
		if len(pieces) > 2 {
			file.Modified = pieces[2]
		}
		files = append(files, file)
	}
	return files
}

func parseIDs(text string) []int64 {
	if text == "" {
		return nil
	}
	var ids []int64
	for _, part := range strings.Split(text, ",") {
		ids = append(ids, atoi64(part))
	}
	return ids
}

var stampPattern = regexp.MustCompile(`\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})`)

func normalize(text string) string { return stampPattern.ReplaceAllString(text, "TS") }

func reportErr(writer io.Writer, err error) {
	if err != nil {
		fmt.Fprintf(writer, "err: %v\n", err)
		return
	}
	fmt.Fprintln(writer, "err: -")
}

func dashInt(value int64) string {
	if value < 0 {
		return "-"
	}
	return strconv.FormatInt(value, 10)
}

func orDash(text string) string {
	if text == "" {
		return "-"
	}
	return text
}

func unb64(text string) string {
	raw, err := base64.StdEncoding.DecodeString(text)
	if err != nil {
		fail("解码失败", err)
	}
	return string(raw)
}

func atoi(text string) int { return int(atoi64(text)) }

func atoi64(text string) int64 {
	if text == "" {
		return 0
	}
	value, err := strconv.ParseInt(text, 10, 64)
	if err != nil {
		fail("解析数字失败: "+text, err)
	}
	return value
}

func fail(message string, err error) {
	fmt.Fprintln(os.Stderr, message+":", err)
	os.Exit(1)
}
