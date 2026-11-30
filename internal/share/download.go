package share

import (
	"encoding/json"
	"io"
	"log"
	"net/http"
	"path"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	"Canyou/internal/device"
	"Canyou/internal/storage"
)

// DownloadRecorder 记账授权设备（携带合法 did）的下载与预览传输：
// 请求发起时立刻在 storage 中插入一条 running 记录，同时把传输登记在内存 active map，
// 供面板实时显示“下载中数量”；传输结束时把 running 记录改写为 done/aborted，附上
// 起止时间、实际字节与声明总大小。打包/预览的文件明细在 Begin 时就随 Files 落库。
// 必须经 NewDownloadRecorder 构造；作为 nil 传入 handler 时安全降级为“不记账”。
type DownloadRecorder struct {
	mu     sync.Mutex
	seq    int64
	active map[int64]*downloadTransfer
}

// downloadTransfer 是一次在途或收尾的传输记录。id 为进程内自增序号，用作 active map 的键；
// storageID 是 StartDownload 分配的持久化 ID，Complete 用它把 running 记录改写为最终态。
type downloadTransfer struct {
	rec       *DownloadRecorder
	id        int64
	storageID int64
	did       string
	kind      string // file 单文件下载 / zip 打包下载 / preview 预览打开
	name      string
	files     []storage.DownloadFile
	count     int
	started   time.Time
	once      sync.Once
	bytes     atomic.Int64
	total     atomic.Int64
}

// NewDownloadRecorder 创建可安全并发使用的下载记账器。
func NewDownloadRecorder() *DownloadRecorder {
	return &DownloadRecorder{active: make(map[int64]*downloadTransfer)}
}

// didOf 提取请求携带的合法设备指纹：优先 X-Device-ID 头，其次 URL 的 ?did=（多个取最后有效者）。
// 与门禁 deviceID 的取值顺序一致，保证“记账归属设备”与“放行身份”同源。
func didOf(r *http.Request) string {
	if id := r.Header.Get("X-Device-ID"); device.ValidID(id) {
		return id
	}
	if values := r.URL.Query()["did"]; len(values) > 0 {
		for index := len(values) - 1; index >= 0; index-- {
			if device.ValidID(values[index]) {
				return values[index]
			}
		}
	}
	return ""
}

// Begin 登记一次传输并返回包装句柄；recorder 为 nil 或请求未携带合法 did 时返回 nil（调用方仍可照常 Wrap/Complete）。
// 传入的 files 会被截断到上限后既写入内存句柄，也立即落到 running 记录里，前端第一时间可见。
func (rec *DownloadRecorder) Begin(r *http.Request, kind, name string, files []storage.DownloadFile, count int, initialTotal int64) *downloadTransfer {
	if rec == nil {
		return nil
	}
	did := didOf(r)
	if did == "" {
		return nil
	}
	t := &downloadTransfer{rec: rec, did: did, kind: kind, name: name, files: capFiles(files), count: count, started: time.Now()}
	if t.count == 0 {
		t.count = len(t.files)
	}
	if initialTotal > 0 {
		t.total.Store(initialTotal)
	}
	rec.mu.Lock()
	rec.seq++
	t.id = rec.seq
	rec.active[t.id] = t
	rec.mu.Unlock()
	if stored, err := storage.StartDownload(did, storage.Download{
		Kind:    kind,
		Name:    name,
		Files:   t.files,
		Count:   t.count,
		Total:   initialTotal,
		Bytes:   0,
		Started: t.started.Format(time.RFC3339Nano),
	}); err != nil {
		log.Println("下载记账启动失败:", err)
	} else {
		t.storageID = stored.ID
	}
	return t
}

// ActiveCount 返回该设备当前在途的传输数量，供面板徽标与“下载中”统计。
func (rec *DownloadRecorder) ActiveCount(did string) int {
	if rec == nil {
		return 0
	}
	rec.mu.Lock()
	defer rec.mu.Unlock()
	n := 0
	for _, t := range rec.active {
		if t.did == did {
			n++
		}
	}
	return n
}

// Complete 注销在途登记并把 running 记录改写为 done/aborted；
// request 上下文已取消视为中断。幂等：同一句柄重复调用只生效一次，nil 句柄直接返回。
func (t *downloadTransfer) Complete(request *http.Request) {
	if t == nil || t.rec == nil {
		return
	}
	t.once.Do(func() {
		t.rec.mu.Lock()
		delete(t.rec.active, t.id)
		t.rec.mu.Unlock()
		status := "done"
		if request != nil && request.Context().Err() != nil {
			status = "aborted"
		}
		if t.storageID == 0 {
			return
		}
		if err := storage.FinishDownload(t.did, t.storageID, time.Now().Format(time.RFC3339Nano), t.bytes.Load(), t.total.Load(), status); err != nil {
			log.Println("下载记账收尾失败:", err)
		}
	})
}

// Wrap 把 writer 包装为计数写器以统计实际下发字节并在响应头里捕获声明总大小；
// 句柄为 nil 时原样返回，保证不记账路径零开销、零行为变化。
func (t *downloadTransfer) Wrap(writer http.ResponseWriter) http.ResponseWriter {
	if t == nil {
		return writer
	}
	return &countingWriter{ResponseWriter: writer, transfer: t}
}

// countingWriter 记录响应体字节数；因未实现 io.ReaderFrom，http.ServeContent 的发送
// 会退回逐块 Write，从而让字节统计准确（带宽限速写器本已禁用 sendfile，无额外损失）。
type countingWriter struct {
	http.ResponseWriter
	transfer *downloadTransfer
	wroteHdr bool
}

func (cw *countingWriter) captureHeader() {
	if cw.wroteHdr {
		return
	}
	cw.wroteHdr = true
	if cl := cw.Header().Get("Content-Length"); cl != "" {
		if n, err := strconv.ParseInt(cl, 10, 64); err == nil && n >= 0 {
			cw.transfer.total.Store(n)
		}
	}
}

func (cw *countingWriter) WriteHeader(status int) {
	cw.captureHeader()
	cw.ResponseWriter.WriteHeader(status)
}

func (cw *countingWriter) Write(p []byte) (int, error) {
	cw.captureHeader()
	n, err := cw.ResponseWriter.Write(p)
	if n > 0 {
		cw.transfer.bytes.Add(int64(n))
	}
	return n, err
}

func (cw *countingWriter) Flush() {
	if flusher, ok := cw.ResponseWriter.(http.Flusher); ok {
		flusher.Flush()
	}
}

// ServeAPI 处理 POST /api/downloads：默认返回当前设备的记录列表、在途数量与保留条数；
// action=clear 清空本设备记录、action=delete 按 ids 选择性删除（跳过进行中记录）、
// action=retention 设置保留条数（0 为不自动删除），随后一律回灌最新状态。
func (rec *DownloadRecorder) ServeAPI(writer http.ResponseWriter, request *http.Request) {
	if request.Method != http.MethodPost {
		http.Error(writer, "方法不允许", http.StatusMethodNotAllowed)
		return
	}
	writer.Header().Set("Content-Type", "application/json; charset=utf-8")
	writer.Header().Set("Cache-Control", "no-store")
	did := didOf(request)
	if did == "" {
		writeDownloadJSON(writer, http.StatusBadRequest, map[string]any{"ok": false, "message": "缺少有效的设备标识，无法查看下载记录"})
		return
	}
	var body struct {
		Action string  `json:"action"`
		Limit  int     `json:"limit"`
		IDs    []int64 `json:"ids"`
	}
	if request.Body != nil {
		_ = json.NewDecoder(io.LimitReader(request.Body, 1<<16)).Decode(&body)
	}
	switch body.Action {
	case "clear":
		if _, err := storage.ClearDownloads(did); err != nil {
			writeDownloadJSON(writer, http.StatusInternalServerError, map[string]any{"ok": false, "message": "清空下载记录失败，请重试"})
			return
		}
	case "delete":
		if _, err := storage.DeleteDownloads(did, body.IDs); err != nil {
			writeDownloadJSON(writer, http.StatusInternalServerError, map[string]any{"ok": false, "message": "删除下载记录失败，请重试"})
			return
		}
	case "retention":
		if err := storage.SetDownloadRetention(did, body.Limit); err != nil {
			writeDownloadJSON(writer, http.StatusBadRequest, map[string]any{"ok": false, "message": err.Error()})
			return
		}
	}
	records, err := storage.LoadDownloads(did, 0)
	if err != nil {
		writeDownloadJSON(writer, http.StatusInternalServerError, map[string]any{"ok": false, "message": "读取下载记录失败，请重试"})
		return
	}
	retention, err := storage.GetDownloadRetention(did)
	if err != nil {
		retention = 0
	}
	if records == nil {
		records = []storage.Download{}
	}
	writeDownloadJSON(writer, http.StatusOK, map[string]any{
		"ok":        true,
		"records":   records,
		"active":    rec.ActiveCount(did),
		"retention": retention,
	})
}

func writeDownloadJSON(writer http.ResponseWriter, status int, value any) {
	writer.WriteHeader(status)
	if err := json.NewEncoder(writer).Encode(value); err != nil {
		log.Println("共享服务异常:", err)
	}
}

// fileDisplayName 取 URL 路径末段作为展示名；根路径或空值回退为“文件”。
func fileDisplayName(urlPath string) string {
	name := path.Base(path.Clean("/" + urlPath))
	if name == "" || name == "/" || name == "." {
		return "文件"
	}
	return name
}

// maxStoredFiles 单条记录最多留存的文件明细条目数；打包大目录时截断防止记录膨胀，
// 真实条目数另由 Count 字段保存。
const maxStoredFiles = 500

// capFiles 复制并截断文件明细清单，避免把底层数组别名出去或落库超大列表。
func capFiles(files []storage.DownloadFile) []storage.DownloadFile {
	if len(files) == 0 {
		return nil
	}
	if len(files) > maxStoredFiles {
		files = files[:maxStoredFiles]
	}
	out := make([]storage.DownloadFile, len(files))
	copy(out, files)
	return out
}
