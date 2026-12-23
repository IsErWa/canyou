package com.iserwa.canyou.app

/**
 * A3-3：控制面板的文案。
 *
 * 与 PC 的 `internal/desktop/text.go` 逐条同名同字：两端界面必须看起来是同一个产品，
 * 文案分叉和布局分叉一样属于「UI 分叉」。改这里之前先改 PC 的同名常量。
 */
object Texts {

    const val WINDOW_TITLE = "Canyou"
    const val GROUP_SHARE = "设置参数"
    const val GROUP_QR = "访问地址（需在同一局域网内访问，手机可以直接扫码）"

    const val LABEL_DIRECTORY = "查看目录"
    const val LABEL_UPLOAD_DIR = "上传目录"
    const val LABEL_LOCAL_IP = "本机IP"
    const val LABEL_PORT = "端口"
    const val LABEL_GATE_PASS = "访问密码"
    const val PORT_RANGE_HINT = "范围 1-65535"
    const val HINT_PASS_OFF = "未设置"
    const val HINT_PASS_ON = "已启用"
    const val HINT_NO_DIR = "尚未选择目录"
    const val HINT_NO_IP = "未找到局域网IP，连接网络后点击刷新"
    const val HINT_QR_PLACEHOLDER = "选择IP并输入合法端口后自动生成二维码"

    const val BUTTON_CHOOSE_DIR = "选择目录"
    const val BUTTON_CLEAR = "清除"
    const val BUTTON_REFRESH_IP = "刷新"
    const val BUTTON_START = "启动服务"
    const val BUTTON_STOP = "停止服务"
    const val BUTTON_COPY_URL = "复制地址"
    const val BUTTON_OPEN = "浏览器打开"
    const val BUTTON_BANDWIDTH = "传输限速"
    const val BUTTON_SAVE_BANDWIDTH = "保存并应用"
    const val BUTTON_ZIP_STORE = "打包直装"
    const val BUTTON_ZIP_DEFLATE = "打包压缩"

    const val STATUS_IDLE = "● 未运行"
    const val STATUS_RUNNING = "● 运行中"

    const val LABEL_BANDWIDTH_PER_IP = "单客户端"
    const val LABEL_BANDWIDTH_TOTAL = "所有客户端"
    const val LABEL_BANDWIDTH_UPLOAD = "上传（MB/s）"
    const val LABEL_BANDWIDTH_DOWNLOAD = "下载（MB/s）"
    const val BANDWIDTH_HINT = "0 表示不限速；支持小数，最大 10000 MB/s。"

    const val MSG_NEED_DIR = "请先选择查看目录"
    const val MSG_NEED_STORAGE = "需要「所有文件访问」权限才能浏览共享目录"

    /** 安卓独有：PC 没有通知权限，所以这条不进 `internal/desktop/text.go` 的同字对比 */
    const val MSG_NOTIFY_OFF = "通知未授权：服务仍会运行，但系统不会显示常驻通知"
    const val MSG_DIR_UNMAPPED = "该目录无法映射到本地路径，请换一个目录"
    const val MSG_COPIED = "已复制"
    const val MSG_SAVED = "已保存"
    const val MSG_NO_ADDRESS = "请先选择 IP 并输入合法端口"
    const val MSG_SERVICE_STARTED = "服务已启动"
    const val MSG_SERVICE_STOPPED = "服务已停止"

    /** 安卓独有导航与分组文案，不进 PC 同字对比。 */
    const val TAB_HOME = "主页"
    const val TAB_SETTINGS = "设置"
    const val TAB_BANDWIDTH = "限速"
    const val HOME_SUBTITLE = "设备之间，轻松分享"
    const val SETTINGS_SUBTITLE = "目录、连接与访问"
    const val BANDWIDTH_SUBTITLE = "按设备与总带宽分别设置"
    const val GROUP_LOCAL_SHARE = "本机共享"
    const val GROUP_CONNECT = "扫码连接这台设备"
    const val GROUP_DIRECTORIES = "共享目录"
    const val GROUP_CONNECTION = "连接与访问"
    const val GROUP_ZIP = "打包模式"
    const val HINT_PORT_CHANGE = "端口范围 1–65535。运行中修改端口会自动重启服务。"
    const val HINT_ZIP_STORE = "按原始大小打包"
    const val HINT_ZIP_DEFLATE = "压缩内容后打包"
}
