package com.iserwa.canyou.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.iserwa.canyou.bandwidth.BandwidthLimits
import com.iserwa.canyou.config.AppConfig
import com.iserwa.canyou.config.ZIP_MODE_DEFLATE
import com.iserwa.canyou.config.ZIP_MODE_STORE
import com.iserwa.canyou.config.formatBandwidthRate
import com.iserwa.canyou.config.hashAccessPassword
import com.iserwa.canyou.config.parseBandwidthRate
import com.iserwa.canyou.net.LanAddress
import com.iserwa.canyou.net.NetInfo

/**
 * A3-3：控制面板。字段、按钮、文案与 PC 的 `internal/desktop` 一一对应：
 * 查看目录 / 上传目录 / 本机IP / 端口 / 访问密码 / 传输限速 / 打包模式 / 启停 / 复制地址 / 浏览器打开 / 二维码。
 *
 * 平台差异只有三处，都是「PC 有、安卓没有的控件」：
 * - 目录选择用 SAF 的「选择文件夹」，再把树 URI 映射成真实路径（[StorageAccess]）；
 * - 浏览器打开走 App 内的 [WorkspaceActivity]（WebView），不是系统浏览器；
 * - 启停直接控制前台服务（[ShareService]），面板只是它的方向盘。
 */
class MainActivity : Activity() {

    private companion object {
        const val REQ_DIRECTORY = 101
        const val REQ_UPLOAD = 102
        const val REQ_NOTIFICATIONS = 103
        const val REQ_STORAGE = 104
    }

    private var controller: ServerController? = null

    private lateinit var status: TextView
    private lateinit var dirText: TextView
    private lateinit var uploadText: TextView
    private lateinit var ipSpinner: Spinner
    private lateinit var portEdit: EditText
    private lateinit var passEdit: EditText
    private lateinit var perIpUpEdit: EditText
    private lateinit var perIpDownEdit: EditText
    private lateinit var totalUpEdit: EditText
    private lateinit var totalDownEdit: EditText
    private lateinit var zipButton: Button
    private lateinit var toggleButton: Button
    private lateinit var qrHint: TextView
    private lateinit var qrImage: ImageView

    private var ips: List<LanAddress> = emptyList()
    private var directory: String = ""
    private var uploadDirectory: String = ""
    private var zipMode: String = ZIP_MODE_STORE
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** 端口输入框程序化回填时不要触发「运行中改端口 → 自动重启」 */
    private var suppressPortWatcher = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = AppRuntime.ensure(this)
        setContentView(buildRoot())
        loadFromConfig()
        refreshIps()
        refreshStatus()
        requestNotificationPermission()
        registerNetworkWatch()
    }

    override fun onDestroy() {
        unregisterNetworkWatch()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        val current = AppRuntime.controller
        if (current == null || current !== controller) {
            controller = AppRuntime.ensure(this)
            loadFromConfig()
            refreshIps()
        }
        // 上次是「开着」的状态、这次进程是新起的：直接按落盘配置恢复（粘性服务重建也走这里）
        val live = controller
        if (live != null && ShareService.isEnabled(this) && !live.isRunning()) {
            if (live.config().directory.isNotEmpty()) {
                val error = live.start()
                if (error != null) toast(error) else ShareService.start(this)
            }
        }
        refreshStatus()
    }

    // ---- 界面搭建 ----

    private fun buildRoot(): ScrollView {
        val scroll = ScrollView(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        val pad = dp(16)
        root.setPadding(pad, pad, pad, pad)
        scroll.addView(root)

        status = TextView(this)
        status.textSize = 18f
        root.addView(status, matchWidth())

        root.addView(section(Texts.GROUP_SHARE))

        dirText = TextView(this)
        root.addView(fieldRow(Texts.LABEL_DIRECTORY, dirText, button(Texts.BUTTON_CHOOSE_DIR) { pickDirectory(REQ_DIRECTORY) }))

        uploadText = TextView(this)
        val uploadRow = fieldRow(Texts.LABEL_UPLOAD_DIR, uploadText, button(Texts.BUTTON_CHOOSE_DIR) { pickDirectory(REQ_UPLOAD) })
        root.addView(uploadRow)
        root.addView(button(Texts.BUTTON_CLEAR) {
            uploadDirectory = ""
            uploadText.text = Texts.HINT_NO_DIR
            applyDirectoryChange()
        }, matchWidth())

        val ipRow = LinearLayout(this)
        ipRow.orientation = LinearLayout.HORIZONTAL
        ipRow.gravity = Gravity.CENTER_VERTICAL
        ipRow.addView(label(Texts.LABEL_LOCAL_IP))
        ipSpinner = Spinner(this)
        ipRow.addView(ipSpinner, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        ipRow.addView(button(Texts.BUTTON_REFRESH_IP) { refreshIps() })
        root.addView(ipRow, matchWidth())

        portEdit = EditText(this)
        portEdit.inputType = InputType.TYPE_CLASS_NUMBER
        portEdit.hint = Texts.PORT_RANGE_HINT
        portEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = onPortEdited()
        })
        root.addView(labeled(Texts.LABEL_PORT, portEdit))

        passEdit = EditText(this)
        passEdit.inputType = InputType.TYPE_CLASS_TEXT
        passEdit.hint = Texts.HINT_PASS_OFF
        root.addView(labeled(Texts.LABEL_GATE_PASS, passEdit))

        root.addView(section(Texts.BUTTON_BANDWIDTH))
        val hint = TextView(this)
        hint.text = Texts.BANDWIDTH_HINT
        root.addView(hint, matchWidth())
        perIpUpEdit = rateEdit()
        perIpDownEdit = rateEdit()
        totalUpEdit = rateEdit()
        totalDownEdit = rateEdit()
        root.addView(labeled("${Texts.LABEL_BANDWIDTH_PER_IP} ${Texts.LABEL_BANDWIDTH_UPLOAD}", perIpUpEdit))
        root.addView(labeled("${Texts.LABEL_BANDWIDTH_PER_IP} ${Texts.LABEL_BANDWIDTH_DOWNLOAD}", perIpDownEdit))
        root.addView(labeled("${Texts.LABEL_BANDWIDTH_TOTAL} ${Texts.LABEL_BANDWIDTH_UPLOAD}", totalUpEdit))
        root.addView(labeled("${Texts.LABEL_BANDWIDTH_TOTAL} ${Texts.LABEL_BANDWIDTH_DOWNLOAD}", totalDownEdit))
        root.addView(button(Texts.BUTTON_SAVE_BANDWIDTH) { saveFromPanel() }, matchWidth())

        zipButton = button(Texts.BUTTON_ZIP_STORE) { toggleZipMode() }
        root.addView(zipButton, matchWidth())

        toggleButton = button(Texts.BUTTON_START) { onToggle() }
        root.addView(toggleButton, matchWidth())

        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        actions.addView(button(Texts.BUTTON_COPY_URL) { copyAddress() }, weight())
        actions.addView(button(Texts.BUTTON_OPEN) { openWorkspace() }, weight())
        root.addView(actions, matchWidth())

        root.addView(section(Texts.GROUP_QR))
        qrHint = TextView(this)
        qrHint.text = Texts.HINT_QR_PLACEHOLDER
        root.addView(qrHint, matchWidth())
        qrImage = ImageView(this)
        root.addView(qrImage, matchWidth())
        return scroll
    }

    private fun section(title: String): TextView {
        val view = TextView(this)
        view.text = title
        view.textSize = 16f
        view.setPadding(0, dp(20), 0, dp(6))
        return view
    }

    private fun label(text: String): TextView {
        val view = TextView(this)
        view.text = text
        view.setPadding(0, dp(10), dp(8), dp(4))
        return view
    }

    private fun labeled(text: String, edit: EditText): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.VERTICAL
        row.addView(label(text))
        row.addView(edit, matchWidth())
        return row
    }

    private fun fieldRow(text: String, value: TextView, action: Button): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(label(text))
        row.addView(value, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(action)
        return row
    }

    private fun button(text: String, action: () -> Unit): Button {
        val view = Button(this)
        view.text = text
        view.setOnClickListener { action() }
        return view
    }

    private fun rateEdit(): EditText {
        val edit = EditText(this)
        edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        return edit
    }

    private fun matchWidth() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun weight() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /**
     * 取进程级控制器。`ShareService.onDestroy` 会走 `AppRuntime.close()` 关库并把控制器置空（K-57），
     * 而面板停服务后并没有发生 onResume，缓存实例就会指向一条已关闭的连接：启动服务时下载记录
     * 清理失败、门禁名单读成空、消息室开不起来（模拟器实测）。所以每个动作入口都要先重新取一次。
     */
    private fun liveController(): ServerController {
        val current = AppRuntime.controller
        if (current != null && current === controller) return current
        val live = AppRuntime.ensure(this)
        controller = live
        return live
    }

    // ---- 状态同步 ----

    private fun loadFromConfig() {
        val config = liveController().config()
        directory = config.directory.ifEmpty {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path
        }
        uploadDirectory = config.uploadDirectory
        zipMode = if (config.zipMode == ZIP_MODE_DEFLATE) ZIP_MODE_DEFLATE else ZIP_MODE_STORE
        dirText.text = directory.ifEmpty { Texts.HINT_NO_DIR }
        uploadText.text = uploadDirectory.ifEmpty { Texts.HINT_NO_DIR }
        suppressPortWatcher = true
        // EditText 的 getText() 返回 Editable（覆盖了 TextView 的 CharSequence），Kotlin 合成的
        // `text` 属性因此要求 Editable —— 直接 setText 更不容易踩坑。写成 Int 会被当成资源 id
        // 走 setText(resid) 重载，运行时抛 NotFoundException，所以这里显式 toString()。
        portEdit.setText(config.port.toString())
        suppressPortWatcher = false
        passEdit.setText(config.password)
        passEdit.hint = if (config.passwordHash.isEmpty()) Texts.HINT_PASS_OFF else Texts.HINT_PASS_ON
        perIpUpEdit.setText(formatBandwidthRate(config.bandwidth.perIpUpload))
        perIpDownEdit.setText(formatBandwidthRate(config.bandwidth.perIpDownload))
        totalUpEdit.setText(formatBandwidthRate(config.bandwidth.totalUpload))
        totalDownEdit.setText(formatBandwidthRate(config.bandwidth.totalDownload))
        zipButton.text = if (zipMode == ZIP_MODE_DEFLATE) Texts.BUTTON_ZIP_DEFLATE else Texts.BUTTON_ZIP_STORE
        refreshQr()
    }

    private fun refreshStatus() {
        val live = liveController()
        val running = live.isRunning()
        status.text = if (running) "${Texts.STATUS_RUNNING}（${live.port()}）" else Texts.STATUS_IDLE
        toggleButton.text = if (running) Texts.BUTTON_STOP else Texts.BUTTON_START
    }

    /** 换网时自动重扫，让面板地址与二维码跟上（系统事件不改用户落盘的选择） */
    private fun registerNetworkWatch() {
        if (networkCallback != null) return
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refreshFromNetwork()
            override fun onLost(network: Network) = refreshFromNetwork()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
                refreshFromNetwork()
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (e: Exception) {
            // 注册失败就退回纯手动「刷新」，不影响其余功能
        }
    }

    private fun unregisterNetworkWatch() {
        val callback = networkCallback ?: return
        networkCallback = null
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        try {
            manager.unregisterNetworkCallback(callback)
        } catch (e: Exception) {
            // Activity 已结束/回调未注册成功时忽略
        }
    }

    private fun refreshFromNetwork() {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            refreshIps(saveOnSelect = false)
            refreshStatus()
        }
    }

    private fun refreshIps(saveOnSelect: Boolean = true) {
        ips = try {
            AndroidNetInfo.scan(this)
        } catch (e: Exception) {
            toast(e.message ?: Texts.HINT_NO_IP)
            emptyList()
        }
        val labels = ips.map { "${it.ip}（${it.adapter}）" }
        ipSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        if (ips.isEmpty()) {
            qrHint.text = Texts.HINT_NO_IP
            qrImage.setImageBitmap(null)
            return
        }
        val preferred = liveController().config().selectedIp.orEmpty()
        ipSpinner.setSelection(NetInfo.preferredIndex(ips, preferred))
        ipSpinner.setOnItemSelectedListener(object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                refreshQr()
                if (saveOnSelect) saveQuietly()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        })
        refreshQr()
    }

    /** 点选网卡后静默落盘（PC 的 `onIPChanged` 也会存配置）；限速没填好时不动配置 */
    private fun saveQuietly() {
        val live = liveController()
        val config = collectConfigQuietly() ?: return
        live.save(config)
    }

    private fun selectedIp(): String {
        val index = ipSpinner.selectedItemPosition
        return ips.getOrNull(index)?.ip.orEmpty()
    }

    private fun address(): String {
        val ip = selectedIp()
        val port = portEdit.text.toString()
        if (ip.isEmpty() || parsePort(port) == null) return ""
        return "http://$ip:$port"
    }

    private fun refreshQr() {
        val url = address()
        if (url.isEmpty()) {
            qrHint.text = Texts.HINT_QR_PLACEHOLDER
            qrImage.setImageBitmap(null)
            return
        }
        val bitmap = QrCode.bitmap(url)
        if (bitmap == null) {
            qrHint.text = Texts.HINT_QR_PLACEHOLDER
            qrImage.setImageBitmap(null)
            return
        }
        qrHint.text = url
        qrImage.setImageBitmap(bitmap)
    }

    // ---- 动作 ----

    private fun pickDirectory(requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        startActivityForResult(intent, requestCode)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val path = StorageAccess.realPathForTreeUri(uri.toString())?.path
        if (path == null) {
            toast(Texts.MSG_DIR_UNMAPPED)
            return
        }
        when (requestCode) {
            REQ_DIRECTORY -> {
                directory = path
                dirText.text = path
                applyDirectoryChange()
            }
            REQ_UPLOAD -> {
                uploadDirectory = path
                uploadText.text = path
                applyDirectoryChange()
            }
        }
    }

    /** 目录变更：运行中按 PC 的 `applyRunningConfig` 即时生效（先停后起，失败就停在未运行） */
    private fun applyDirectoryChange() {
        val live = liveController()
        val config = collectConfig() ?: return
        if (!live.isRunning()) {
            live.save(config)
            return
        }
        val error = live.restart(config)
        if (error != null) {
            toast(error)
            ShareService.stop(this)
        }
        refreshStatus()
    }

    private fun onPortEdited() {
        if (suppressPortWatcher) return
        refreshQr()
        val live = liveController()
        if (!live.isRunning()) return
        val port = parsePort(portEdit.text.toString())
        if (port == null) {
            live.stop()
            ShareService.stop(this)
            toast("端口不能为空：请输入 1-65535 的数字")
            refreshStatus()
            return
        }
        val config = collectConfig() ?: return
        val error = live.restart(config)
        if (error != null) toast(error)
        refreshStatus()
    }

    private fun onToggle() {
        val live = liveController()
        if (live.isRunning()) {
            live.stop()
            ShareService.stop(this)
            toast(Texts.MSG_SERVICE_STOPPED)
            refreshStatus()
            return
        }
        if (!storageReady()) {
            requestStoragePermission()
            return
        }
        val config = collectConfig() ?: return
        val error = live.start(config)
        if (error != null) {
            toast(error)
            refreshStatus()
            return
        }
        ShareService.start(this)
        toast(Texts.MSG_SERVICE_STARTED)
        refreshStatus()
        refreshQr()
    }

    private fun saveFromPanel() {
        val live = liveController()
        val config = collectConfig() ?: return
        val error = live.save(config)
        if (error != null) {
            toast(error)
            return
        }
        toast(Texts.MSG_SAVED)
        refreshStatus()
    }

    private fun toggleZipMode() {
        zipMode = if (zipMode == ZIP_MODE_DEFLATE) ZIP_MODE_STORE else ZIP_MODE_DEFLATE
        zipButton.text = if (zipMode == ZIP_MODE_DEFLATE) Texts.BUTTON_ZIP_DEFLATE else Texts.BUTTON_ZIP_STORE
        val live = liveController()
        val config = collectConfig() ?: return
        val error = live.save(config)
        if (error != null) toast(error)
    }

    private fun copyAddress() {
        val url = address()
        if (url.isEmpty()) {
            toast(Texts.MSG_NO_ADDRESS)
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(Texts.WINDOW_TITLE, url))
        toast(Texts.MSG_COPIED)
    }

    /**
     * App 内 WebView 的入口地址固定 `127.0.0.1`（PLAN §6.4 第 8 条），不能用面板上给其它设备看的
     * 局域网地址：模拟器实测（K-59）门禁页会 `location.replace('/?did=…')` 整页跳转，而
     * [WorkspaceActivity] 的 `shouldOverrideUrlLoading` 只把回环地址当本机服务，用 10.0.2.16
     * 打开时这次跳转会被当成外部链接直接弹到系统浏览器，WebView 根本走不过门禁。
     */
    private fun workspaceUrl(): String {
        if (selectedIp().isEmpty()) return ""
        val port = parsePort(portEdit.text.toString()) ?: return ""
        return "http://127.0.0.1:$port"
    }

    private fun openWorkspace() {
        val url = workspaceUrl()
        if (url.isEmpty()) {
            toast(Texts.MSG_NO_ADDRESS)
            return
        }
        startActivity(Intent(this, WorkspaceActivity::class.java).putExtra(WorkspaceActivity.EXTRA_URL, url))
    }

    /** 面板控件 → 配置；限速解析失败直接提示并返回 null（与 PC 的 `ParseBandwidthRate` 同文案） */
    private fun collectConfig(): AppConfig? = try {
        buildConfig()
    } catch (e: IllegalStateException) {
        toast(e.message ?: "")
        null
    }

    /** 静默版本：IP 切换/目录重启这类副作用路径不弹窗，非法限速就不动配置 */
    private fun collectConfigQuietly(): AppConfig? = try {
        buildConfig()
    } catch (e: IllegalStateException) {
        null
    }

    private fun buildConfig(): AppConfig? {
        if (controller == null) return null
        val bandwidth = BandwidthLimits(
            perIpUpload = parseBandwidthRate(perIpUpEdit.text.toString()),
            perIpDownload = parseBandwidthRate(perIpDownEdit.text.toString()),
            totalUpload = parseBandwidthRate(totalUpEdit.text.toString()),
            totalDownload = parseBandwidthRate(totalDownEdit.text.toString()),
        )
        val plain = passEdit.text.toString()
        return AppConfig(
            bandwidth = bandwidth,
            directory = directory,
            uploadDirectory = uploadDirectory,
            port = portEdit.text.toString(),
            selectedIp = selectedIp(),
            passwordHash = hashAccessPassword(plain),
            password = plain,
            zipMode = zipMode,
        )
    }

    // ---- 权限 ----

    private fun storageReady(): Boolean = Permissions.storageReady(
        Build.VERSION.SDK_INT,
        Environment.isExternalStorageManager(),
        checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED,
    )

    private fun requestStoragePermission() {
        val plan = Permissions.plan(Build.VERSION.SDK_INT)
        if (plan.legacyRead) {
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), REQ_STORAGE)
            return
        }
        toast(Texts.MSG_NEED_STORAGE)
        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
        intent.data = Uri.fromParts("package", packageName, null)
        startActivity(intent)
    }

    private fun requestNotificationPermission() {
        val plan = Permissions.plan(Build.VERSION.SDK_INT)
        if (plan.runtime.isEmpty()) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        requestPermissions(plan.runtime.toTypedArray(), REQ_NOTIFICATIONS)
    }

    /**
     * A3-2：通知被拒也要给一句可读提示 —— 服务照样起得来（前台服务不依赖通知授权），
     * 但通知栏里看不到常驻通知，用户会以为服务没跑（模拟器实测 7.1）。
     */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_NOTIFICATIONS) return
        if (grantResults.isNotEmpty() && grantResults[0] != PackageManager.PERMISSION_GRANTED) {
            toast(Texts.MSG_NOTIFY_OFF)
        }
    }

    private fun toast(text: String) {
        if (text.isEmpty()) return
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun parsePort(text: String): Int? = text.toIntOrNull()?.takeIf { it in 1..65535 }
}
