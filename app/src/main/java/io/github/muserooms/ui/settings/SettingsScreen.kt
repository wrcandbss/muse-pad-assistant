package io.github.muserooms.ui.settings

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.muserooms.R
import io.github.muserooms.input.KeyBinding
import io.github.muserooms.input.OverlayDock
import io.github.muserooms.service.CallPhase
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.MuseRoomsUiState
import io.github.muserooms.service.OwnerPin
import io.github.muserooms.service.RootHelper
import io.github.muserooms.service.ScreenControls
import io.github.muserooms.talk.ChatTargets
import io.github.muserooms.ui.SegmentedChoice
import io.github.muserooms.ui.overlay.WarmOverlayTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the settings dashboard needs of the host activity. */
internal interface SettingsHost {
    fun touched()
    fun close()
    fun message(text: String)
    fun requestMicPermission()
}

/**
 * Sharp native-dp/sp Settings console matching the warm-ivory ("素笺浅米") call card theme.
 * Organized into four focused sections: Key & Overlay, Voice & Chat, Device Link, Permissions & Security.
 */
internal class SettingsScreen(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val host: SettingsHost,
    private val app: ScreenControls,
    private val pickers: SettingsPickers,
    private val tokenDialog: TokenDialog,
    private val owner: OwnerGate,
    private val pin: OwnerPin,
) {
    private fun dp(v: Int): Int = WarmOverlayTheme.dp(activity, v)
    private fun dpf(v: Float): Float = WarmOverlayTheme.dpf(activity, v)

    private val pane = SettingsPane(activity, host::touched)

    private lateinit var headerAvatar: ImageView
    private lateinit var headerTitle: TextView
    private lateinit var headerDot: View
    private lateinit var keyStatus: TextView
    private lateinit var bindButton: TextView
    private lateinit var dockChoice: SegmentedChoice
    private lateinit var testCallButton: TextView
    private lateinit var previewCardButton: TextView
    private lateinit var testNoticeButton: TextView

    private lateinit var modeChoice: SegmentedChoice
    private lateinit var silenceChoice: SegmentedChoice
    private lateinit var chatButton: TextView

    private lateinit var linkRowStatus: TextView
    private lateinit var pairStatus: TextView
    private lateinit var tokenStatus: TextView

    private lateinit var permStatus: TextView
    private lateinit var batteryStatus: TextView
    private lateinit var pinStatus: TextView
    private lateinit var pinButton: TextView
    private lateinit var pinClearButton: TextView

    private var lastAvatarBitmap: Bitmap? = null
    private var circularAvatar: Bitmap? = null

    fun build(): FrameLayout {
        val root = FrameLayout(activity).apply {
            setBackgroundColor(SCREEN_BG)
            visibility = View.GONE
            isClickable = true
        }

        // Top header bar: compact Muse avatar + title + connection dot on left, circular close button on right
        headerAvatar = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ic_person)
            setColorFilter(WarmOverlayTheme.ICON_MUTED)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFE1DACB.toInt())
            }
            setPadding(dp(7), dp(7), dp(7), dp(7))
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
        }
        headerTitle = TextView(activity).apply {
            text = "MuseRooms"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(WarmOverlayTheme.TEXT_PRIMARY)
            includeFontPadding = false
        }
        headerDot = View(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(WarmOverlayTheme.RING_IDLE)
            }
        }
        val headerLeft = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(headerAvatar, LinearLayout.LayoutParams(dp(36), dp(36)))
            addView(headerTitle, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(12) })
            addView(headerDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginStart = dp(8) })
        }

        val closeBtn = ImageView(activity).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(WarmOverlayTheme.ICON_MUTED)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFE6DFD2.toInt())
                setStroke(dp(1), 0x80FFFFFF.toInt())
            }
            contentDescription = activity.getString(R.string.cd_close)
            setOnClickListener { host.close() }
        }

        val topBar = FrameLayout(activity).apply {
            addView(headerLeft, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL))
            addView(closeBtn, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END or Gravity.CENTER_VERTICAL))
        }

        val contentRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            addView(pane.rail, LinearLayout.LayoutParams(dp(208), MATCH_PARENT).apply { marginEnd = dp(20) })
            addView(pane.scroll, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }

        val shell = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(28), dp(22), dp(28), dp(24))
            addView(topBar, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
            addView(contentRow, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(18) })
        }

        root.addView(shell, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        addKeyAndOverlaySection()
        addVoiceAndChatSection()
        addDeviceLinkSection()
        addPermissionsAndSecuritySection()
        pane.select(0)
        return root
    }

    private fun addKeyAndOverlaySection() {
        pane.section("按键与悬浮", R.drawable.ic_bolt)

        val keyRow = pane.row("物理按键")
        keyStatus = keyRow.status()
        bindButton = keyRow.option("录制按键") {
            if (KeyBinding.isCapturing) {
                KeyBinding.isCapturing = false
                KeyBinding.onCaptured = null
                render(app.state.value, lastAvatarBitmap)
            } else {
                KeyBinding.isCapturing = true
                KeyBinding.onCaptured = { trigger ->
                    KeyBinding.onCaptured = null
                    host.message("已绑定: ${trigger.label()}")
                    render(app.state.value, lastAvatarBitmap)
                }
                host.message("请按下目标按键...")
                render(app.state.value, lastAvatarBitmap)
            }
        }
        keyRow.option("重置") {
            KeyBinding.isCapturing = false
            KeyBinding.onCaptured = null
            KeyBinding.resetDefault(activity)
            host.message("已重置为 ${KeyBinding.triggerLabel(activity)}")
            render(app.state.value, lastAvatarBitmap)
        }
        keyRow.option("清除") {
            KeyBinding.isCapturing = false
            KeyBinding.onCaptured = null
            KeyBinding.clearTrigger(activity)
            host.message("已清除物理按键绑定")
            render(app.state.value, lastAvatarBitmap)
        }

        val dockRow = pane.row("通话大卡片位置")
        dockChoice = dockRow.choice(OverlayDock.entries.map { it.label }) { idx ->
            dockChoice.choose(idx)
            KeyBinding.setOverlayDock(activity, OverlayDock.entries[idx])
        }

        val debugRow = pane.row("悬浮调试")
        testCallButton = debugRow.option("测试通话") {
            if (!KeyBinding.isOverlayAllowed(activity)) {
                host.message("请先授权悬浮窗权限")
            }
            MuseRoomsRuntime.onShortKeyPress()
        }
        previewCardButton = debugRow.option("预览卡片") {
            if (!KeyBinding.isOverlayAllowed(activity)) {
                host.message("请先授权悬浮窗权限")
            } else {
                MuseRoomsRuntime.toggleCallPreview()
            }
        }
        testNoticeButton = debugRow.option("测试文字") {
            if (!KeyBinding.isOverlayAllowed(activity)) {
                host.message("请先授权悬浮窗权限")
            } else if (app.state.value.pinnedNotice.isNotBlank()) {
                MuseRoomsRuntime.dismissPinnedNotice()
            } else {
                MuseRoomsRuntime.showPinnedNotice("下午 3 点产品评审，左右滑动此卡片可取消。")
            }
        }
    }

    private fun addVoiceAndChatSection() {
        pane.section("语音与对话", R.drawable.ic_mic)

        chatButton = pane.row("当前对话分支").picker { pickers.showChat() }

        val modes = pane.row("通话模式")
        modeChoice = modes.choice(listOf(R.string.settings_mode_voice, R.string.settings_mode_video).map(activity::getString)) {
            if (app.state.value.videoCallEnabled != (it == 1)) app.talk.toggleVideo()
        }

        val silence = pane.row("静默挂断等待")
        silenceChoice = silence.choice(listOf(R.string.settings_silence_short, R.string.settings_silence_standard, R.string.settings_silence_long).map(activity::getString)) {
            app.talk.setSilenceLength(it)
        }
    }

    private fun addDeviceLinkSection() {
        pane.section("设备连接", R.drawable.ic_bluetooth)

        val linkRow = pane.row("Muse 在线状态")
        linkRowStatus = linkRow.status()
        linkRow.option("重连") {
            MuseRoomsRuntime.reconnectNow()
            host.message("正在重连...")
        }

        val pairing = pane.row("设备配对")
        pairStatus = pairing.status()
        pairing.option(activity.getString(R.string.settings_action_repair)) {
            app.pairing.openSetupStep(2)
        }

        val token = pane.row("SDK 密钥")
        tokenStatus = token.status()
        token.option(activity.getString(R.string.settings_action_change)) {
            tokenDialog.show()
        }
    }

    private fun addPermissionsAndSecuritySection() {
        pane.section("权限与安全", R.drawable.ic_gear)

        val permRow = pane.row("系统权限")
        permStatus = permRow.status()
        permRow.option("Root授权", primary = true) {
            scope.launch {
                val res = RootHelper.grantAllPermissions(activity)
                MuseRoomsRuntime.refreshPermissions()
                render(app.state.value, lastAvatarBitmap)
                host.message(if (res.ok) "Root 授权完成" else "未检测到 Root，请使用右侧手动授权")
            }
        }
        permRow.option("无障碍") {
            runCatching { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        permRow.option("悬浮窗") {
            runCatching {
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")),
                )
            }
        }
        permRow.option("麦克风") {
            if (KeyBinding.hasMicPermission(activity)) host.message("麦克风已授权")
            else host.requestMicPermission()
        }

        val batteryRow = pane.row("后台保活")
        batteryStatus = batteryRow.status()
        batteryRow.option("省电白名单") {
            if (KeyBinding.isBatteryIgnored(activity)) {
                host.message("已在省电白名单中")
            } else {
                runCatching {
                    @android.annotation.SuppressLint("BatteryLife")
                    val intent = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${activity.packageName}"),
                    )
                    activity.startActivity(intent)
                }.onFailure {
                    runCatching { activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                }
            }
        }

        val pinRow = pane.row("访问密码 (PIN)")
        pinStatus = pinRow.status()
        pinButton = pinRow.option(activity.getString(R.string.settings_action_change)) { owner.setNewPin() }
        pinClearButton = pinRow.option(activity.getString(R.string.settings_action_pin_clear)) {
            pin.clear()
            render(app.state.value, lastAvatarBitmap)
        }
    }

    fun render(st: MuseRoomsUiState, avatarBitmap: Bitmap? = lastAvatarBitmap) {
        updateHeader(st, avatarBitmap)

        val trigger = KeyBinding.currentTrigger(activity)
        keyStatus.text = if (KeyBinding.isCapturing) {
            "等待按下物理按键..."
        } else {
            "当前按键: ${trigger.label()}"
        }
        bindButton.text = if (KeyBinding.isCapturing) "取消录制" else "录制按键"

        dockChoice.choose(KeyBinding.overlayDock(activity).ordinal)
        val inCall = st.callPhase != CallPhase.IDLE
        testCallButton.text = if (inCall) "挂断通话" else "测试通话"
        previewCardButton.text = if (st.previewCallCard) "关闭预览" else "预览卡片"
        testNoticeButton.text = if (st.pinnedNotice.isNotBlank()) "关闭文字" else "测试文字"

        val selectedChat = st.chats?.selected
        chatButton.text = when (selectedChat) {
            null -> activity.getString(R.string.settings_chat_load_error)
            ChatTargets.MAIN -> activity.dropdown(activity.getString(R.string.chat_main))
            else -> activity.dropdown(selectedChat)
        }
        chatButton.isEnabled = st.isPaired && st.chats != null
        modeChoice.choose(if (st.videoCallEnabled) 1 else 0)
        silenceChoice.choose(st.silenceLength)

        linkRowStatus.text = when {
            !st.isPaired -> "未配对"
            st.linkConnected -> "${st.museName} 已在线 (${st.linkStatusText})"
            else -> st.linkStatusText
        }
        linkRowStatus.setTextColor(if (st.linkConnected) STATUS_OK else WarmOverlayTheme.TEXT_SECONDARY)
        pairStatus.text = activity.getString(
            R.string.settings_pair_status,
            st.bleName,
            if (st.isPaired) st.linkStatusText else activity.getString(R.string.settings_pair_disconnected),
        )
        tokenStatus.text = if (st.hasSdkToken) {
            activity.getString(R.string.settings_token_registered)
        } else {
            activity.getString(R.string.settings_token_unregistered)
        }

        val acc = KeyBinding.isAccessibilityEnabled(activity)
        val ovl = KeyBinding.isOverlayAllowed(activity)
        val mic = KeyBinding.hasMicPermission(activity)
        val bat = KeyBinding.isBatteryIgnored(activity)
        fun mark(name: String, ok: Boolean) = (if (ok) "✓" else "✗") + name
        permStatus.text = listOf(
            mark("无障碍", acc),
            mark("悬浮窗", ovl),
            mark("麦克风", mic),
        ).joinToString("  ")
        permStatus.setTextColor(if (acc && ovl && mic) STATUS_OK else STATUS_WARN)
        batteryStatus.text = if (bat) "✓ 已加入省电白名单" else "✗ 建议开启以防锁屏断连"
        batteryStatus.setTextColor(if (bat) STATUS_OK else STATUS_WARN)

        val pinSet = pin.isSet
        pinStatus.text = activity.getString(if (pinSet) R.string.settings_pin_set else R.string.settings_pin_unset)
        pinStatus.setTextColor(if (pinSet) WarmOverlayTheme.TEXT_SECONDARY else STATUS_WARN)
        pinButton.text = activity.getString(if (pinSet) R.string.settings_action_change else R.string.settings_action_pin_set)
        pinClearButton.visibility = if (pinSet) View.VISIBLE else View.GONE
    }

    private fun updateHeader(st: MuseRoomsUiState, avatarBitmap: Bitmap?) {
        val name = st.museName.ifBlank { "MuseRooms" }
        if (headerTitle.text != name) headerTitle.text = name
        (headerDot.background as? GradientDrawable)?.setColor(
            if (st.linkConnected) WarmOverlayTheme.RING_LISTENING else WarmOverlayTheme.RING_IDLE,
        )
        if (avatarBitmap == null) {
            if (lastAvatarBitmap != null) {
                lastAvatarBitmap = null
                circularAvatar = null
                headerAvatar.setImageResource(R.drawable.ic_person)
                headerAvatar.setColorFilter(WarmOverlayTheme.ICON_MUTED)
                headerAvatar.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFFE1DACB.toInt())
                }
                headerAvatar.setPadding(dp(7), dp(7), dp(7), dp(7))
            }
        } else if (avatarBitmap !== lastAvatarBitmap) {
            lastAvatarBitmap = avatarBitmap
            circularAvatar = WarmOverlayTheme.cropCircleBitmap(avatarBitmap)
            headerAvatar.clearColorFilter()
            headerAvatar.background = null
            headerAvatar.setPadding(0, 0, 0, 0)
            headerAvatar.setImageBitmap(circularAvatar)
        }
    }

    private companion object {
        const val SCREEN_BG = 0xFFEAE4D8.toInt()
        const val STATUS_OK = 0xFF4C8054.toInt()
        const val STATUS_WARN = 0xFFC45249.toInt()
    }
}
