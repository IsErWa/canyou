package share

import (
	"log"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"time"

	"Canyou/internal/bandwidth"
	"Canyou/internal/device"
	"Canyou/internal/storage"
	"Canyou/internal/webui"
)

// isDirectoryPath 判断请求路径映射到 viewDir 下是否为目录
func isDirectoryPath(viewDir, urlPath string) bool {
	name := filepath.FromSlash(path.Clean("/" + urlPath))
	info, err := os.Stat(filepath.Join(viewDir, name))
	return err == nil && info.IsDir()
}

// serveIndexPage 渲染单页壳：不再读盘列目录，列表由前端 POST /api/list 获取
func serveIndexPage(writer http.ResponseWriter, request *http.Request, uploadDir string, canChat bool, version string) {
	data := webui.FilesData{CanUpload: uploadDir != "", CanChat: canChat, ClientIP: device.PeerIP(request), Version: version}
	writer.Header().Set("Cache-Control", "no-store")
	writer.Header().Set("Content-Type", "text/html; charset=utf-8")
	if err := webui.RenderFiles(writer, data); err != nil {
		log.Println("共享服务异常:", err) // 响应已部分写出，仅记录
	}
}

// NewHandler 处理目录、文件、上传及 ZIP；聊天可用性由组装方查询。
// zipStore 返回多文件打包是否使用 store 模式（不压缩、预报总大小），nil 视为默认的 store。
func NewHandler(viewDir, uploadDir string, canChat func() bool, version string, limits *bandwidth.Manager, zipStore func() bool) http.Handler {
	if limits == nil {
		limits = bandwidth.New()
	}
	fileServer := http.FileServer(http.Dir(viewDir))
	recorder := NewDownloadRecorder()
	return http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		switch {
		case request.URL.Path == "/upload":
			handleFileUpload(writer, request, uploadDir, limits)
		case request.URL.Path == "/api/downloads":
			recorder.ServeAPI(writer, request)
		case request.URL.Path == "/zip":
			transfer := limits.Open(request.Context(), request.RemoteAddr, bandwidth.Download)
			defer transfer.Close()
			handleZipDownload(transfer.Writer(writer, request.Method), request, viewDir, zipStore, recorder)
		case request.URL.Path == "/api/list":
			serveListAPI(writer, request, viewDir)
		case isDirectoryPath(viewDir, request.URL.Path):
			serveIndexPage(writer, request, uploadDir, canChat != nil && canChat(), version)
		default:
			// 单文件下载 / 预览：前端用 ?cy= 标注意图（download 下载、preview 预览），
			// 缺省时按 Range 头兜底判为预览（视频/音频拖动会发带 Range 的 GET）。
			tracker := recorder.Begin(request, fileKind(request), fileDisplayName(request.URL.Path), statFile(viewDir, request.URL.Path), 1, 0)
			transfer := limits.Open(request.Context(), request.RemoteAddr, bandwidth.Download)
			defer transfer.Close()
			fileServer.ServeHTTP(tracker.Wrap(transfer.Writer(writer, request.Method)), request)
			tracker.Complete(request)
		}
	})
}

// fileKind 判定单文件传输记录分类：preview 预览 / file 下载。
func fileKind(request *http.Request) string {
	switch request.URL.Query().Get("cy") {
	case "preview":
		return "preview"
	case "download":
		return "file"
	}
	if request.Header.Get("Range") != "" {
		return "preview" // 未能带 ?cy= 的旧链接/直连，拖动续传视为预览
	}
	return "file"
}

// statFile 为单文件下载/预览生成一条明细，包含文件大小与修改时间；不可读时返回空切片，
// 前端点击详情时会退回到仅有名字的展示。
func statFile(viewDir, urlPath string) []storage.DownloadFile {
	name := path.Clean("/" + urlPath)
	full := filepath.Join(viewDir, filepath.FromSlash(name))
	info, err := os.Stat(full)
	if err != nil || info.IsDir() {
		return nil
	}
	return []storage.DownloadFile{{
		Name:     path.Base(name),
		Size:     info.Size(),
		Modified: info.ModTime().Format(time.RFC3339Nano),
	}}
}
