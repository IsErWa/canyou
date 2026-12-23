package com.iserwa.canyou.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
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
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import com.iserwa.canyou.R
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
        const val KEY_TAB = "panel_tab"
    }

    private var controller: ServerController? = null

    private lateinit var status: TextView
    private lateinit var urlText: TextView
    private lateinit var connectRow: LinearLayout
    private lateinit var actionsRow: LinearLayout
    private lateinit var connectionBody: LinearLayout
    private lateinit var connectionHeading: TextView
    private lateinit var qrCaption: TextView
    private lateinit var homeDirText: TextView
    private lateinit var dirText: TextView
    private lateinit var uploadText: TextView
    private lateinit var uploadClear: TextView
    private lateinit var ipValue: TextView
    private lateinit var portEdit: EditText
    private lateinit var passEdit: EditText
    private lateinit var perIpUpEdit: EditText
    private lateinit var perIpDownEdit: EditText
    private lateinit var totalUpEdit: EditText
    private lateinit var totalDownEdit: EditText
    private lateinit var zipStore: ZipOption
    private lateinit var zipDeflate: ZipOption
    private lateinit var toggleRow: LinearLayout
    private lateinit var toggleIcon: ImageView
    private lateinit var toggleLabel: TextView
    private lateinit var qrImage: ImageView
    private lateinit var qrPlaceholder: TextView
    private lateinit var pageHost: LinearLayout
    private lateinit var pages: List<View>
    private lateinit var tabs: List<NavItem>
    private var currentTab = 0

    private var ips: List<LanAddress> = emptyList()
    private var selectedIpIndex = 0
    private var directory: String = ""
    private var uploadDirectory: String = ""
    private var zipMode: String = ZIP_MODE_STORE
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** 端口输入框程序化回填时不要触发「运行中改端口 → 自动重启」 */
    private var suppressPortWatcher = false

    private val faceMedium: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }

    private class NavItem(val root: LinearLayout, val icon: ImageView, val label: TextView)
    private class ZipOption(val root: LinearLayout, val radio: RadioButton)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = AppRuntime.ensure(this)
        setContentView(buildRoot())
        selectTab(savedInstanceState?.getInt(KEY_TAB) ?: 0)
        loadFromConfig()
        refreshIps()
        refreshStatus()
        requestNotificationPermission()
        registerNetworkWatch()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(KEY_TAB, currentTab)
        super.onSaveInstanceState(outState)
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

    private fun buildRoot(): LinearLayout {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Palette.BG)

        pageHost = LinearLayout(this)
        pageHost.orientation = LinearLayout.VERTICAL
        root.addView(
            pageHost,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        pages = listOf(buildHomePage(), buildSettingsPage(), buildBandwidthPage())
        for (page in pages) {
            pageHost.addView(
                page,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }

        root.addView(
            buildTabBar(),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(68)),
        )
        return root
    }

    private fun buildHomePage(): LinearLayout {
        val box = pageContent(Texts.WINDOW_TITLE, Texts.HOME_SUBTITLE, R.drawable.ic_link)
        val service = buildServiceStrip()
        box.addView(service, matchWidth())
        val card = buildConnectionCard()
        box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val shortcut = listCard()
        homeDirText = rowSub()
        homeDirText.textSize = 14f
        homeDirText.setTextColor(Palette.INK)
        addSettingRow(
            shortcut, true, R.drawable.ic_folder,
            Texts.LABEL_DIRECTORY, homeDirText, listOf(chevron()),
        ) { selectTab(1) }
        box.addView(shortcut, matchTop(8))
        box.fit = { size ->
            service.setMinimumHeight(dp(if (size.short) 48 else if (size.compact) 56 else 72))
            val servicePadding = if (size.short) 0 else if (size.compact) 4 else 12
            service.setPadding(dp(12), dp(servicePadding), dp(12), dp(servicePadding))
            (service.getChildAt(0) as LinearLayout).getChildAt(0).visibility = if (size.short) View.GONE else View.VISIBLE
            shortcut.visibility = if (size.short) View.GONE else View.VISIBLE
            fitSettingRows(shortcut, size.compact)
            val cardPadding = dp(if (size.short) 8 else 12)
            card.setPadding(cardPadding, cardPadding, cardPadding, cardPadding)
            gap(card, if (size.short) 4 else if (size.compact) 8 else 12)
            connectionHeading.visibility = if (size.short) View.GONE else View.VISIBLE
            qrCaption.visibility = if (size.short) View.GONE else View.VISIBLE
            connectionBody.orientation = if (size.wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            qrPlaceholder.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
            connectRow.layoutParams = if (size.wide) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            } else {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            actionsRow.layoutParams = if (size.wide) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(12), 0, 0, 0) }
            } else matchWidth()
        }
        return box
    }

    private fun buildServiceStrip(): LinearLayout {
        val strip = LinearLayout(this)
        strip.orientation = LinearLayout.HORIZONTAL
        strip.gravity = Gravity.CENTER_VERTICAL
        strip.setPadding(dp(16), dp(12), dp(12), dp(12))
        strip.setMinimumHeight(dp(76))
        strip.setBackground(rounded(Palette.ACCENT_SOFT, 16))

        val info = LinearLayout(this)
        info.orientation = LinearLayout.VERTICAL
        info.addView(hintText(Texts.GROUP_LOCAL_SHARE), matchWidth())
        status = TextView(this)
        status.textSize = 16f
        status.setTypeface(faceMedium)
        info.addView(status, matchTop(4))
        strip.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        toggleRow = LinearLayout(this)
        toggleRow.orientation = LinearLayout.HORIZONTAL
        toggleRow.gravity = Gravity.CENTER
        toggleRow.setMinimumHeight(dp(48))
        toggleRow.setMinimumWidth(dp(48))
        toggleRow.setPadding(dp(12), 0, dp(12), 0)
        toggleIcon = iconView(R.drawable.ic_play, 14, Palette.WHITE)
        toggleRow.addView(toggleIcon, LinearLayout.LayoutParams(dp(14), dp(14)))
        toggleLabel = TextView(this)
        toggleLabel.textSize = 12f
        toggleLabel.setTypeface(faceMedium)
        toggleRow.addView(
            toggleLabel,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(6), 0, 0, 0) },
        )
        toggleRow.setOnClickListener { onToggle() }
        toggleRow.setFocusable(true)
        strip.addView(
            toggleRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48))
                .apply { setMargins(dp(12), 0, 0, 0) },
        )
        return strip
    }

    private fun buildConnectionCard(): LinearLayout {
        val card = listCard()
        card.setPadding(dp(12), dp(12), dp(12), dp(12))
        connectionHeading = TextView(this)
        connectionHeading.text = Texts.GROUP_CONNECT
        connectionHeading.textSize = 16f
        connectionHeading.setTextColor(Palette.INK)
        connectionHeading.setTypeface(faceMedium)
        connectionHeading.gravity = Gravity.CENTER
        card.addView(connectionHeading, matchWidth())

        connectionBody = LinearLayout(this)
        connectionBody.orientation = LinearLayout.VERTICAL
        connectionBody.gravity = Gravity.CENTER_VERTICAL
        card.addView(connectionBody, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        connectRow = LinearLayout(this)
        connectRow.orientation = LinearLayout.VERTICAL
        connectRow.gravity = Gravity.CENTER_HORIZONTAL
        val frame = object : LinearLayout(this@MainActivity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val side = minOf(View.MeasureSpec.getSize(widthMeasureSpec), View.MeasureSpec.getSize(heightMeasureSpec), dp(184))
                val spec = View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY)
                super.onMeasure(spec, spec)
            }
        }
        frame.orientation = LinearLayout.VERTICAL
        frame.gravity = Gravity.CENTER
        frame.setBackground(getDrawable(R.drawable.qr_scan_frame))
        qrImage = ImageView(this)
        qrImage.setAdjustViewBounds(true)
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER)
        qrImage.setContentDescription(Texts.GROUP_CONNECT)
        frame.setPadding(dp(8), dp(8), dp(8), dp(8))
        frame.addView(qrImage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        connectRow.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        qrCaption = hintText(Texts.GROUP_QR)
        qrCaption.gravity = Gravity.CENTER
        connectRow.addView(qrCaption, matchTop(4))
        connectRow.setPadding(0, dp(4), 0, dp(4))
        connectionBody.addView(connectRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        qrPlaceholder = hintText("")
        qrPlaceholder.gravity = Gravity.CENTER
        qrPlaceholder.setPadding(dp(6), dp(30), dp(6), dp(14))
        qrPlaceholder.visibility = View.GONE
        connectionBody.addView(qrPlaceholder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        actionsRow = LinearLayout(this)
        actionsRow.orientation = LinearLayout.VERTICAL
        addDivider(actionsRow, 0)
        val addressRow = LinearLayout(this)
        addressRow.orientation = LinearLayout.HORIZONTAL
        addressRow.gravity = Gravity.CENTER_VERTICAL
        addressRow.setMinimumHeight(dp(48))
        addressRow.setPadding(0, 0, 0, 0)
        urlText = TextView(this)
        urlText.textSize = 16f
        urlText.setTypeface(Typeface.MONOSPACE)
        urlText.setTextColor(Palette.INK)
        urlText.setSingleLine(true)
        urlText.gravity = Gravity.CENTER_VERTICAL
        urlText.setEllipsize(TextUtils.TruncateAt.MIDDLE)
        urlText.setAutoSizeTextTypeUniformWithConfiguration(10, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        addressRow.addView(urlText, LinearLayout.LayoutParams(0, dp(48), 1f))
        val copy = iconView(R.drawable.ic_copy, 48, Palette.ACCENT)
        copy.setPadding(dp(14), dp(14), dp(14), dp(14))
        copy.setBackground(ripple(rounded(Palette.SURFACE, 12), withAlpha(Palette.ACCENT, 0x1F)))
        copy.setContentDescription(Texts.BUTTON_COPY_URL)
        copy.setOnClickListener { copyAddress() }
        copy.setFocusable(true)
        addressRow.addView(copy, LinearLayout.LayoutParams(dp(48), dp(48)))
        actionsRow.addView(addressRow, matchWidth())
        val open = actionButton(Texts.BUTTON_OPEN, R.drawable.ic_open)
        open.setOnClickListener { openWorkspace() }
        actionsRow.addView(open, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        connectionBody.addView(actionsRow, matchWidth())
        return card
    }

    private fun buildSettingsPage(): LinearLayout {
        val box = pageContent(Texts.TAB_SETTINGS, Texts.SETTINGS_SUBTITLE, R.drawable.ic_settings)
        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        box.addView(body, matchWidth())
        val directoryGroup = LinearLayout(this)
        directoryGroup.orientation = LinearLayout.VERTICAL
        directoryGroup.addView(hintText(Texts.GROUP_DIRECTORIES), matchWidth())
        val directories = listCard()
        dirText = rowSub()
        addSettingRow(
            directories, true, R.drawable.ic_folder,
            Texts.LABEL_DIRECTORY, dirText, listOf(chevron()),
        ) { pickDirectory(REQ_DIRECTORY) }

        uploadText = rowSub()
        uploadClear = textAction(Texts.BUTTON_CLEAR, Palette.ACCENT) {
            uploadDirectory = ""
            uploadText.text = Texts.HINT_NO_DIR
            uploadClear.visibility = View.GONE
            applyDirectoryChange()
        }
        uploadClear.visibility = View.GONE
        addSettingRow(
            directories, false, R.drawable.ic_upload,
            Texts.LABEL_UPLOAD_DIR, uploadText, listOf(uploadClear),
        ) { pickDirectory(REQ_UPLOAD) }
        directoryGroup.addView(directories, matchTop(4))
        body.addView(directoryGroup, matchWidth())

        val connectionGroup = LinearLayout(this)
        connectionGroup.orientation = LinearLayout.VERTICAL
        connectionGroup.addView(hintText(Texts.GROUP_CONNECTION), matchWidth())
        val connection = listCard()
        ipValue = rowSub()
        val refresh = textAction(Texts.BUTTON_REFRESH_IP, Palette.ACCENT) { refreshIps() }
        addSettingRow(
            connection, true, R.drawable.ic_wifi,
            Texts.LABEL_LOCAL_IP, ipValue, listOf(refresh),
        ) { chooseIp() }

        portEdit = insetField(104)
        portEdit.inputType = InputType.TYPE_CLASS_NUMBER
        portEdit.hint = Texts.PORT_RANGE_HINT
        portEdit.setContentDescription(Texts.LABEL_PORT)
        portEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = onPortEdited()
        })
        addSettingRow(connection, false, 0, Texts.LABEL_PORT, null, listOf(portEdit))

        passEdit = insetField(144)
        passEdit.setTypeface(Typeface.DEFAULT)
        passEdit.inputType = InputType.TYPE_CLASS_TEXT
        passEdit.hint = Texts.HINT_PASS_OFF
        passEdit.setContentDescription(Texts.LABEL_GATE_PASS)
        addSettingRow(connection, false, 0, Texts.LABEL_GATE_PASS, null, listOf(passEdit))
        connectionGroup.addView(connection, matchTop(4))
        val note = hintText(Texts.HINT_PORT_CHANGE)
        connectionGroup.addView(note, matchTop(8))
        body.addView(connectionGroup, matchTop(12))
        box.fit = { size ->
            body.orientation = if (size.wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            directoryGroup.layoutParams = if (size.wide) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            } else matchWidth()
            connectionGroup.layoutParams = if (size.wide) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(12), 0, 0, 0) }
            } else matchTop(if (size.compact) 8 else 16)
            fitSettingRows(directories, size.compact)
            fitSettingRows(connection, size.compact)
            note.visibility = if (size.short) View.GONE else View.VISIBLE
        }
        return box
    }

    private fun buildBandwidthPage(): LinearLayout {
        val box = pageContent(Texts.BUTTON_BANDWIDTH, Texts.BANDWIDTH_SUBTITLE, R.drawable.ic_speed)
        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        box.addView(body, matchWidth())
        val rates = LinearLayout(this)
        rates.orientation = LinearLayout.VERTICAL
        perIpUpEdit = rateEdit()
        perIpDownEdit = rateEdit()
        totalUpEdit = rateEdit()
        totalDownEdit = rateEdit()
        val perClient = speedCard(Texts.LABEL_BANDWIDTH_PER_IP, R.drawable.ic_link, perIpUpEdit, perIpDownEdit)
        val total = speedCard(Texts.LABEL_BANDWIDTH_TOTAL, R.drawable.ic_wifi, totalUpEdit, totalDownEdit)
        rates.addView(perClient, matchWidth())
        rates.addView(total, matchTop(8))
        val note = hintText(Texts.BANDWIDTH_HINT)
        rates.addView(note, matchTop(8))
        body.addView(rates, matchWidth())

        val options = LinearLayout(this)
        options.orientation = LinearLayout.VERTICAL
        val title = hintText(Texts.GROUP_ZIP)
        options.addView(title, matchWidth())
        val modes = LinearLayout(this)
        modes.orientation = LinearLayout.HORIZONTAL
        zipStore = zipOption(Texts.BUTTON_ZIP_STORE, Texts.HINT_ZIP_STORE, ZIP_MODE_STORE)
        zipDeflate = zipOption(Texts.BUTTON_ZIP_DEFLATE, Texts.HINT_ZIP_DEFLATE, ZIP_MODE_DEFLATE)
        modes.addView(zipStore.root, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        modes.addView(zipDeflate.root, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        options.addView(modes, matchTop(4))
        val save = actionButton(Texts.BUTTON_SAVE_BANDWIDTH)
        save.setOnClickListener { saveFromPanel() }
        options.addView(save, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        body.addView(options, matchTop(12))
        box.fit = { size ->
            body.orientation = if (size.wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            rates.layoutParams = if (size.wide) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
            } else matchWidth()
            options.layoutParams = if (size.wide) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(12), 0, 0, 0) }
            } else matchTop(if (size.compact) 8 else 12)
            fitSpeedCard(perClient, size.compact)
            fitSpeedCard(total, size.compact)
            note.visibility = if (size.compact) View.GONE else View.VISIBLE
            title.visibility = if (size.compact) View.GONE else View.VISIBLE
            modes.orientation = if (size.wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            listOf(zipStore, zipDeflate).forEachIndexed { index, option ->
                option.root.layoutParams = if (size.wide) matchTop(if (index == 0) 0 else 8) else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { setMargins(if (index == 0) 0 else dp(8), 0, 0, 0) }
                }
                option.root.setMinimumHeight(dp(if (size.compact) 48 else 64))
                option.root.setPadding(dp(8), dp(if (size.compact) 0 else 8), dp(8), dp(if (size.compact) 0 else 8))
                val words = option.root.getChildAt(1) as LinearLayout
                words.getChildAt(1).visibility = if (size.compact) View.GONE else View.VISIBLE
            }
            gap(modes, if (size.compact) 0 else 4)
            gap(save, if (size.compact) 8 else 12)
        }
        return box
    }

    private fun fitSpeedCard(card: LinearLayout, compact: Boolean) {
        card.orientation = if (compact) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        card.gravity = Gravity.CENTER_VERTICAL
        val vertical = if (compact) 4 else 12
        card.setPadding(dp(8), dp(vertical), dp(8), dp(vertical))
        val head = card.getChildAt(0) as LinearLayout
        head.getChildAt(0).visibility = if (compact) View.GONE else View.VISIBLE
        val label = head.getChildAt(1) as TextView
        label.textSize = if (compact) 12f else 14f
        gap(label, left = if (compact) 0 else 8)
        head.layoutParams = if (compact) LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT) else matchWidth()
        card.getChildAt(1).layoutParams = if (compact) {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(dp(8), 0, 0, 0) }
        } else matchTop(8)
    }

    private fun zipOption(label: String, description: String, mode: String): ZipOption {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.HORIZONTAL
        root.gravity = Gravity.CENTER_VERTICAL
        root.setPadding(dp(12), dp(10), dp(16), dp(10))
        root.setMinimumHeight(dp(72))
        root.setContentDescription("$label，$description")
        root.setOnClickListener { chooseZipMode(mode) }
        root.setFocusable(true)

        val radio = RadioButton(this)
        radio.setPadding(0, 0, 0, 0)
        radio.setBackground(null)
        radio.setClickable(false)
        radio.setFocusable(false)
        radio.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        root.addView(radio, LinearLayout.LayoutParams(dp(32), dp(48)))
        val words = LinearLayout(this)
        words.orientation = LinearLayout.VERTICAL
        val text = TextView(this)
        text.text = label
        text.textSize = 14f
        text.setTextColor(Palette.INK)
        text.setTypeface(faceMedium)
        words.addView(text, matchWidth())
        words.addView(hintText(description), matchTop(4))
        root.addView(
            words,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(dp(8), 0, 0, 0) },
        )
        return ZipOption(root, radio)
    }

    private fun buildTabBar(): LinearLayout {
        val shell = LinearLayout(this)
        shell.orientation = LinearLayout.VERTICAL
        shell.setBackgroundColor(Palette.SURFACE)

        val line = View(this)
        line.setBackgroundColor(Palette.LINE)
        shell.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(8), dp(6), dp(8), dp(6))
        shell.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val items = listOf(
            R.drawable.ic_home to Texts.TAB_HOME,
            R.drawable.ic_settings to Texts.TAB_SETTINGS,
            R.drawable.ic_speed to Texts.TAB_BANDWIDTH,
        )
        tabs = items.mapIndexed { index, (iconRes, label) ->
            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.gravity = Gravity.CENTER
            item.setMinimumHeight(dp(48))
            item.setContentDescription(label)
            item.setOnClickListener { selectTab(index) }
            item.setFocusable(true)

            val icon = iconView(iconRes, 22, Palette.FAINT)
            item.addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)))

            val text = TextView(this)
            text.text = label
            text.textSize = 12f
            text.gravity = Gravity.CENTER
            text.setTextColor(Palette.FAINT)
            item.addView(
                text,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { setMargins(0, dp(4), 0, 0) },
            )

            row.addView(
                item,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    .apply { setMargins(dp(4), 0, dp(4), 0) },
            )
            NavItem(item, icon, text)
        }
        return shell
    }

    private fun selectTab(index: Int) {
        currentTab = index
        pages.forEachIndexed { i, page ->
            page.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        tabs.forEachIndexed { i, tab ->
            val active = i == index
            val tint = if (active) Palette.ACCENT else Palette.FAINT
            tab.icon.setColorFilter(tint, PorterDuff.Mode.SRC_IN)
            tab.label.setTextColor(tint)
            tab.label.setTypeface(if (active) faceMedium else Typeface.DEFAULT)
            tab.root.setSelected(active)
            tab.root.setBackground(
                ripple(
                    rounded(if (active) Palette.ACCENT_SOFT else Palette.SURFACE, 12),
                    withAlpha(Palette.ACCENT, 0x1F),
                ),
            )
        }
    }

    // ---- 小部件 ----

    private data class PanelSize(val width: Int, val height: Int) {
        val compact = height < 620
        val short = height < 440
        val wide = width >= 480 && width > height
    }

    private inner class PanelPage(title: String, subtitle: String, iconRes: Int) : LinearLayout(this@MainActivity) {
        private val header = pageHeader(title, subtitle, iconRes)
        private var lastSize: PanelSize? = null
        var fit: (PanelSize) -> Unit = {}

        init {
            orientation = VERTICAL
            addView(header, matchWidth())
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val density = resources.displayMetrics.density
            val size = PanelSize(
                (View.MeasureSpec.getSize(widthMeasureSpec) / density).toInt(),
                (View.MeasureSpec.getSize(heightMeasureSpec) / density).toInt(),
            )
            if (size != lastSize) {
                lastSize = size
                val inset = if (size.short) 4 else if (size.compact) 8 else 16
                val horizontal = maxOf(if (size.compact) 8 else 16, (size.width - 840) / 2)
                setPadding(dp(horizontal), dp(inset), dp(horizontal), dp(inset))
                header.visibility = if (size.short) View.GONE else View.VISIBLE
                header.setPadding(0, 0, 0, dp(if (size.compact) 8 else 16))
                val words = header.getChildAt(0) as LinearLayout
                words.getChildAt(1).visibility = if (size.compact) View.GONE else View.VISIBLE
                fit(size)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private fun pageContent(title: String, subtitle: String, iconRes: Int) = PanelPage(title, subtitle, iconRes)

    private fun gap(view: View, top: Int = 0, left: Int = 0) {
        val params = view.layoutParams as LinearLayout.LayoutParams
        params.setMargins(dp(left), dp(top), 0, 0)
        view.layoutParams = params
    }

    private fun fitSettingRows(card: LinearLayout, compact: Boolean) {
        for (index in 0 until card.childCount) {
            val row = card.getChildAt(index)
            if (row is LinearLayout) {
                row.setMinimumHeight(dp(if (compact) 48 else 64))
                val vertical = if (compact) 0 else 8
                row.setPadding(dp(12), dp(vertical), dp(12), dp(vertical))
            }
        }
    }

    private fun pageHeader(title: String, subtitle: String, iconRes: Int): LinearLayout {
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.setPadding(0, dp(8), 0, dp(20))
        val words = LinearLayout(this)
        words.orientation = LinearLayout.VERTICAL
        val titleView = TextView(this)
        titleView.text = title
        titleView.textSize = 24f
        titleView.setTypeface(faceMedium)
        titleView.setTextColor(Palette.INK)
        words.addView(titleView, matchWidth())
        words.addView(hintText(subtitle), matchTop(4))
        head.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val icon = iconView(iconRes, 44, Palette.ACCENT)
        icon.setPadding(dp(11), dp(11), dp(11), dp(11))
        icon.setBackground(rounded(Palette.SURFACE, 16, 1, Palette.LINE))
        head.addView(
            icon,
            LinearLayout.LayoutParams(dp(44), dp(44)).apply { setMargins(dp(12), 0, 0, 0) },
        )
        return head
    }

    private fun listCard(): LinearLayout {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setBackground(rounded(Palette.SURFACE, 16))
        card.setClipToOutline(true)
        return card
    }

    private fun addSettingRow(
        card: LinearLayout,
        first: Boolean,
        iconRes: Int,
        label: String,
        sub: TextView?,
        trailing: List<View>,
        onClick: (() -> Unit)? = null,
    ) {
        if (!first) addDivider(card, 16)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(16), dp(12), dp(16), dp(12))
        row.setMinimumHeight(dp(72))
        if (iconRes != 0) {
            row.addView(iconView(iconRes, 20, Palette.MUTED), LinearLayout.LayoutParams(dp(20), dp(20)))
        }

        val main = LinearLayout(this)
        main.orientation = LinearLayout.VERTICAL
        val labelView = TextView(this)
        labelView.text = label
        labelView.textSize = 14f
        labelView.setTypeface(faceMedium)
        labelView.setTextColor(Palette.INK)
        main.addView(labelView, matchWidth())
        if (sub != null) main.addView(sub, matchTop(3))
        row.addView(
            main,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(if (iconRes != 0) dp(12) else 0, 0, 0, 0) },
        )

        for (view in trailing) {
            val params = view.layoutParams ?: LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            (params as? LinearLayout.LayoutParams)?.setMargins(dp(8), 0, 0, 0)
            row.addView(view, params)
        }

        if (onClick != null) {
            row.setBackground(ripple(rounded(0x00000000, 16), withAlpha(Palette.ACCENT, 0x14)))
            row.setOnClickListener { onClick() }
            row.setFocusable(true)
        }
        card.addView(row, matchWidth())
    }

    private fun addDivider(card: LinearLayout, insetLeft: Int) {
        val line = View(this)
        line.setBackgroundColor(Palette.LINE_SOFT)
        card.addView(
            line,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
                .apply { setMargins(dp(insetLeft), 0, dp(insetLeft), 0) },
        )
    }

    private fun rowSub(): TextView {
        val view = TextView(this)
        view.textSize = 12f
        view.setTextColor(Palette.MUTED)
        view.setSingleLine(true)
        view.setEllipsize(TextUtils.TruncateAt.MIDDLE)
        return view
    }

    private fun chevron(): ImageView = iconView(R.drawable.ic_chevron, 16, Palette.FAINT)

    private fun textAction(label: String, color: Int, action: () -> Unit): TextView {
        val view = TextView(this)
        view.text = label
        view.textSize = 12f
        view.setTypeface(faceMedium)
        view.setTextColor(color)
        view.gravity = Gravity.CENTER
        view.setMinimumWidth(dp(48))
        view.setMinimumHeight(dp(48))
        view.setPadding(dp(8), 0, dp(8), 0)
        view.setBackground(ripple(rounded(0x00000000, 8), withAlpha(color, 0x14)))
        view.setOnClickListener { action() }
        view.setFocusable(true)
        return view
    }

    private fun insetField(widthDp: Int): EditText {
        val edit = EditText(this)
        edit.textSize = 15f
        edit.setTypeface(Typeface.MONOSPACE)
        edit.setTextColor(Palette.INK)
        edit.setHintTextColor(Palette.FAINT)
        edit.setSingleLine(true)
        edit.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        edit.setPadding(dp(12), 0, dp(12), 0)
        edit.setBackground(rounded(Palette.FIELD, 12))
        edit.layoutParams = LinearLayout.LayoutParams(dp(widthDp), dp(48))
        return edit
    }

    private fun rateEdit(): EditText {
        val edit = insetField(0)
        edit.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        return edit
    }

    private fun speedCard(label: String, iconRes: Int, up: EditText, down: EditText): LinearLayout {
        val card = listCard()
        card.setPadding(dp(16), dp(16), dp(16), dp(16))
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(iconView(iconRes, 18, Palette.MUTED), LinearLayout.LayoutParams(dp(18), dp(18)))
        val name = TextView(this)
        name.text = label
        name.textSize = 14f
        name.setTypeface(faceMedium)
        name.setTextColor(Palette.INK)
        head.addView(
            name,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(dp(8), 0, 0, 0) },
        )
        card.addView(head, matchWidth())
        val fields = LinearLayout(this)
        fields.orientation = LinearLayout.HORIZONTAL
        fields.addView(
            speedColumn(label, Texts.LABEL_BANDWIDTH_UPLOAD, up),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(0, 0, dp(6), 0) },
        )
        fields.addView(
            speedColumn(label, Texts.LABEL_BANDWIDTH_DOWNLOAD, down),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(dp(6), 0, 0, 0) },
        )
        card.addView(fields, matchTop(8))
        return card
    }

    private fun speedColumn(group: String, label: String, edit: EditText): LinearLayout {
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.addView(hintText(label), matchWidth())
        edit.setContentDescription("$group，$label")
        column.addView(
            edit,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
                .apply { setMargins(0, dp(4), 0, 0) },
        )
        return column
    }

    private fun actionButton(label: String, iconRes: Int = R.drawable.ic_chevron): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER
        row.setMinimumHeight(dp(48))
        row.setBackground(ripple(rounded(Palette.ACCENT, 12), withAlpha(Palette.WHITE, 0x28)))
        row.setContentDescription(label)
        row.setFocusable(true)
        val text = TextView(this)
        text.text = label
        text.textSize = 15f
        text.setTypeface(faceMedium)
        text.setTextColor(Palette.WHITE)
        row.addView(
            text,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        row.addView(
            iconView(iconRes, 18, Palette.WHITE),
            LinearLayout.LayoutParams(dp(18), dp(18)).apply { setMargins(dp(12), 0, 0, 0) },
        )
        return row
    }

    private fun iconView(resId: Int, sizeDp: Int, tint: Int): ImageView {
        val view = ImageView(this)
        view.setImageDrawable(getDrawable(resId))
        view.setColorFilter(tint, PorterDuff.Mode.SRC_IN)
        view.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        return view
    }

    private fun hintText(text: String): TextView {
        val view = TextView(this)
        view.text = text
        view.textSize = 12f
        view.setTextColor(Palette.MUTED)
        view.setLineSpacing(dp(2).toFloat(), 1.15f)
        return view
    }

    private fun rounded(fill: Int, radiusDp: Int, strokeDp: Int = 0, strokeColor: Int = 0): GradientDrawable {
        val drawable = GradientDrawable()
        drawable.setShape(GradientDrawable.RECTANGLE)
        drawable.setColor(fill)
        drawable.setCornerRadius(dp(radiusDp).toFloat())
        if (strokeDp > 0) drawable.setStroke(dp(strokeDp), strokeColor)
        return drawable
    }

    private fun ripple(background: Drawable, rippleColor: Int): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(rippleColor), background, null)

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    private fun matchWidth() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun matchTop(top: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(0, dp(top), 0, 0) }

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
        refreshHomeDirectory()
        uploadText.text = uploadDirectory.ifEmpty { Texts.HINT_NO_DIR }
        uploadClear.visibility = if (uploadDirectory.isEmpty()) View.GONE else View.VISIBLE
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
        applyZipMode()
        refreshQr()
    }

    private fun refreshHomeDirectory() {
        homeDirText.text = directory.trimEnd('/').substringAfterLast('/').ifEmpty { Texts.HINT_NO_DIR }
    }

    private fun refreshStatus() {
        val live = liveController()
        val running = live.isRunning()
        status.text = if (running) Texts.STATUS_RUNNING else Texts.STATUS_IDLE
        status.setTextColor(if (running) Palette.GREEN else Palette.FAINT)
        if (running) {
            styleToggle(Texts.BUTTON_STOP, R.drawable.ic_stop, Palette.WHITE, Palette.INK, Palette.LINE)
        } else {
            styleToggle(Texts.BUTTON_START, R.drawable.ic_play, Palette.ACCENT, Palette.WHITE)
        }
    }

    private fun styleToggle(text: String, iconRes: Int, fill: Int, textColor: Int, stroke: Int = 0) {
        toggleLabel.text = text
        toggleLabel.setTextColor(textColor)
        toggleIcon.setImageDrawable(getDrawable(iconRes))
        toggleIcon.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        toggleRow.setBackground(
            ripple(rounded(fill, 12, if (stroke != 0) 1 else 0, stroke), withAlpha(textColor, 0x1F)),
        )
        toggleRow.setContentDescription(text)
    }

    private fun applyZipMode() {
        styleZipOption(zipStore, zipMode == ZIP_MODE_STORE)
        styleZipOption(zipDeflate, zipMode == ZIP_MODE_DEFLATE)
    }

    private fun styleZipOption(option: ZipOption, active: Boolean) {
        option.radio.setChecked(active)
        option.radio.setButtonTintList(ColorStateList.valueOf(if (active) Palette.ACCENT else Palette.MUTED))
        option.root.setSelected(active)
        option.root.setBackground(
            ripple(
                rounded(
                    if (active) Palette.ACCENT_SOFT else Palette.SURFACE,
                    12, 1, if (active) Palette.ACCENT else Palette.LINE,
                ),
                withAlpha(Palette.ACCENT, 0x1F),
            ),
        )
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
            refreshIps()
            refreshStatus()
        }
    }

    private fun refreshIps() {
        ips = try {
            AndroidNetInfo.scan(this)
        } catch (e: Exception) {
            toast(e.message ?: Texts.HINT_NO_IP)
            emptyList()
        }
        if (ips.isEmpty()) {
            selectedIpIndex = 0
            ipValue.text = Texts.HINT_NO_IP
            showUrlHint(Texts.HINT_NO_IP)
            return
        }
        val preferred = liveController().config().selectedIp.orEmpty()
        selectedIpIndex = NetInfo.preferredIndex(ips, preferred)
        updateIpValue()
        refreshQr()
    }

    private fun updateIpValue() {
        val current = ips.getOrNull(selectedIpIndex)
        ipValue.text = current?.let { "${it.ip}（${it.adapter}）" } ?: Texts.HINT_NO_IP
    }

    /** 网卡列表改成弹窗：面板只留一行，点整行才展开（PC 是下拉框，语义相同） */
    private fun chooseIp() {
        if (ips.isEmpty()) {
            refreshIps()
            if (ips.isEmpty()) {
                toast(Texts.HINT_NO_IP)
                return
            }
        }
        val labels = ips.map { "${it.ip}（${it.adapter}）" }.toTypedArray()
        AlertDialog.Builder(this, R.style.Theme_Canyou_Dialog)
            .setTitle(Texts.LABEL_LOCAL_IP)
            .setItems(labels) { _, which ->
                if (which in ips.indices) {
                    selectedIpIndex = which
                    updateIpValue()
                    refreshQr()
                    saveQuietly()
                }
            }
            .show()
    }

    /** 点选网卡后静默落盘（PC 的 `onIPChanged` 也会存配置）；限速没填好时不动配置 */
    private fun saveQuietly() {
        val live = liveController()
        val config = collectConfigQuietly() ?: return
        live.save(config)
    }

    private fun selectedIp(): String = ips.getOrNull(selectedIpIndex)?.ip.orEmpty()

    private fun address(): String {
        val ip = selectedIp()
        val port = portEdit.text.toString()
        if (ip.isEmpty() || parsePort(port) == null) return ""
        return "http://$ip:$port"
    }

    private fun refreshQr() {
        if (selectedIp().isEmpty()) {
            showUrlHint(Texts.HINT_NO_IP)
            return
        }
        if (parsePort(portEdit.text.toString()) == null) {
            showUrlHint(Texts.HINT_QR_PLACEHOLDER)
            return
        }
        val bitmap = QrCode.bitmap(address())
        if (bitmap == null) {
            showUrlHint(Texts.HINT_QR_PLACEHOLDER)
            return
        }
        urlText.text = address()
        qrImage.setImageBitmap(bitmap)
        connectRow.visibility = View.VISIBLE
        actionsRow.visibility = View.VISIBLE
        qrPlaceholder.visibility = View.GONE
    }

    /** 没有可用地址时收起二维码和动作，只留一句可读提示，避免空框占位 */
    private fun showUrlHint(text: String) {
        qrImage.setImageBitmap(null)
        connectRow.visibility = View.GONE
        actionsRow.visibility = View.GONE
        qrPlaceholder.text = text
        qrPlaceholder.visibility = View.VISIBLE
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
                refreshHomeDirectory()
                applyDirectoryChange()
            }
            REQ_UPLOAD -> {
                uploadDirectory = path
                uploadText.text = path
                uploadClear.visibility = View.VISIBLE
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

    private fun chooseZipMode(mode: String) {
        if (zipMode == mode) return
        zipMode = mode
        applyZipMode()
        val error = liveController().save(collectConfigQuietly() ?: return)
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

    /** 静默版本：IP 切换/打包模式这类副作用路径不弹窗，非法限速就不动配置 */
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

private object Palette {
    val BG = 0xFFF7F8FB.toInt()
    val SURFACE = 0xFFFFFFFF.toInt()
    val LINE = 0xFFE7EBF1.toInt()
    val LINE_SOFT = LINE
    val INK = 0xFF17243C.toInt()
    val MUTED = 0xFF637087.toInt()
    val FAINT = MUTED
    val ACCENT = 0xFF285BDB.toInt()
    val ACCENT_SOFT = 0xFFEDF2FF.toInt()
    val GREEN = 0xFF13744F.toInt()
    val FIELD = 0xFFF1F4F8.toInt()
    val WHITE = SURFACE
}
