package server

import (
	"context"
	"errors"
	"fmt"
	"log"
	"net"
	"net/http"
	"sync"
	"sync/atomic"
	"syscall"

	"Canyou/internal/bandwidth"
	"Canyou/internal/chat"
	"Canyou/internal/config"
	"Canyou/internal/gate"
	"Canyou/internal/storage"
)

// ErrServerAlreadyRunning 服务已在运行中，禁止重复启动
var ErrServerAlreadyRunning = errors.New("服务已在运行中")

// FileServer 基于 net/http 的静态目录共享服务，支持一键启停与端口确定性释放
type FileServer struct {
	mu       sync.Mutex
	httpSrv  *http.Server
	listener net.Listener
	running  bool
	chat     *chat.Manager
	gate     *gate.Gate
	version  string
	limits   *bandwidth.Manager
	cancel   context.CancelFunc
	zipStore atomic.Bool // 多文件打包用 store（不压缩、预报总大小）还是 deflate（流式压缩）；可热切换
}

// NewFileServer 创建一个处于空闲状态的共享服务实例
func NewFileServer(version string) *FileServer {
	server := &FileServer{gate: gate.New(version), version: version, limits: bandwidth.New()}
	server.zipStore.Store(true) // 产品默认 store：浏览器可显示下载百分比
	return server
}

// Windows Winsock 监听失败的常见错误码。
// 注：Go 在 Windows 上的 syscall.EADDRINUSE 是占位值（不等于真实 Winsock 码），故显式定义
const (
	wsaAddrInUse syscall.Errno = 10048 // 端口已被其它连接占用
	wsaAccess    syscall.Errno = 10013 // 端口落在系统保留区间或缺少权限
)

// listenError 把监听失败错误翻译成友好中文提示；无法归类的错误返回 false，交由调用方保留原始详情
func listenError(err error, port int) (string, bool) {
	var errno syscall.Errno
	if errors.As(err, &errno) {
		switch errno {
		case wsaAddrInUse:
			return fmt.Sprintf("端口 %d 已被占用，请更换端口", port), true
		case wsaAccess:
			return fmt.Sprintf("端口 %d 被系统保留或需要管理员权限，请更换端口", port), true
		}
	}
	return "", false
}

// Start 在指定端口启动目录共享服务；viewDir 供浏览下载，uploadDir 接收网页上传；端口被占用时返回友好错误，不进入运行状态
func (server *FileServer) Start(viewDir, uploadDir string, port int) error {
	server.mu.Lock()
	defer server.mu.Unlock()

	if server.running {
		return ErrServerAlreadyRunning
	}

	address := fmt.Sprintf("0.0.0.0:%d", port)
	listener, err := net.Listen("tcp", address)
	if err != nil {
		if msg, ok := listenError(err, port); ok {
			return errors.New(msg)
		}
		return fmt.Errorf("启动服务失败: %w", err)
	}

	server.chat = chat.NewManager("")
	// 消息随服务启动而开启、随停止而关闭，界面不再有独立开关；打开失败不影响文件共享
	if err := server.chat.Enable(); err != nil {
		log.Println("打开消息失败:", err)
	}
	// 进程重启前遗留在 running 状态的下载记录不可能再被更新，统一改写为 aborted，避免面板永远显示下载中
	if err := storage.MarkStaleRunning(); err != nil {
		log.Println("清理遗留下载记录失败:", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	server.cancel = cancel
	httpSrv := &http.Server{
		Handler:     server.gate.Wrap(NewHandler(viewDir, uploadDir, server.chat, server.version, server.limits, server.ZipIsStore)),
		BaseContext: func(net.Listener) context.Context { return ctx },
	}
	server.httpSrv = httpSrv
	server.listener = listener
	server.running = true

	// 服务在独立协程运行，避免阻塞 UI 主线程；Close() 触发的 ErrServerClosed 属正常停止
	go func() {
		if err := httpSrv.Serve(listener); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Println("共享服务异常:", err)
		}
	}()
	return nil
}

// Stop 关闭服务并释放端口，空闲状态下调用无副作用
func (server *FileServer) Stop() {
	server.mu.Lock()
	defer server.mu.Unlock()

	if server.httpSrv == nil {
		return
	}
	server.cancel()
	server.chat.Disable()
	server.httpSrv.Close()
	server.httpSrv = nil
	server.listener = nil
	server.running = false
}

// ChatEnabled 消息随共享服务同生命周期，仅用于状态查询与测试断言。
func (server *FileServer) ChatEnabled() bool {
	server.mu.Lock()
	defer server.mu.Unlock()
	return server.running && server.chat != nil && server.chat.Enabled()
}

// SetAccessPasswordHash 热更新门禁密码哈希（SHA-256 hex，空串取消密码），无需重启服务；
// 已授权设备名单保持不变
func (server *FileServer) SetAccessPasswordHash(hash string) {
	server.gate.SetPasswordHash(hash)
}

// SetBandwidthLimits 热更新所有文件传输的共享配额，不重启服务或聊天室。
func (server *FileServer) SetBandwidthLimits(limits config.BandwidthLimits) error {
	return server.limits.Update(limits)
}

// SetZipMode 热更新多文件打包模式（config.ZipModeStore / ZipModeDeflate），下一个打包请求即生效；
// 非 deflate 的取值一律按默认的 store 处理，进行中的传输不受影响
func (server *FileServer) SetZipMode(mode string) {
	server.zipStore.Store(mode != config.ZipModeDeflate)
}

// ZipIsStore 报告当前打包模式是否为 store（不压缩、预报总大小）
func (server *FileServer) ZipIsStore() bool {
	return server.zipStore.Load()
}

// IsRunning 返回服务当前是否处于运行状态
func (server *FileServer) IsRunning() bool {
	server.mu.Lock()
	defer server.mu.Unlock()
	return server.running
}
