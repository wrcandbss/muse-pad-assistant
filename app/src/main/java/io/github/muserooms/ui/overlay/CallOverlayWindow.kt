package io.github.muserooms.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.text.LineBreakConfig
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.github.muserooms.R
import io.github.muserooms.input.KeyBinding
import io.github.muserooms.input.OverlayDock
import io.github.muserooms.muse.protocol.AvatarAssets
import io.github.muserooms.service.CallPhase
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.MuseRoomsUiState
import io.github.muserooms.talk.CallFailure
import io.github.muserooms.ui.StillPicture
import io.github.muserooms.ui.call.formatAiCaptions
import io.github.muserooms.ui.call.latestAiCaptionLine
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Global floating call & PTT overlay (`TYPE_APPLICATION_OVERLAY`) styled in the warm-ivory ("素笺浅米")
 * frosted theme with a unified [WarmOverlayTheme.topMargin] across all floating windows:
 * - **Expanded Phone Card (`340×720`)**: centered or docked Left/Right, animated/still Muse
 *   avatar with implicit status ring, borderless AI-only captions faded purely on text alpha,
 *   and icon-only Interrupt + Hangup buttons.
 * - **Collapsed Mini Card (`340×64`)**: top-right docked compact bar during active calls, matching
 *   the expanded card width; tap body to expand.
 * - **PTT Bar (`340` wide)**: warm-ivory compact capsule with animated [VoiceWaveformView], hiding
 *   stale transcripts while holding PTT and dismissing cleanly on hangup/finish.
 */
@SuppressLint("ClickableViewAccessibility")
internal class CallOverlayWindow(private val context: Context) {
    private enum class DisplayMode { PHONE_EXPANDED, PHONE_MINI, PTT_BAR }

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectorJob: Job? = null

    private val scale = WarmOverlayTheme.designScale(context)
    private fun u(designPx: Int): Int = (designPx * scale).roundToInt().coerceAtLeast(1)
    private fun uf(designPx: Int): Float = designPx * scale
    private fun dp(v: Int): Int = WarmOverlayTheme.dp(context, v)
    private fun dpf(v: Float): Float = WarmOverlayTheme.dpf(context, v)

    private val still = StillPicture(scope) { renderLatest() }
    private var sourceAvatar: Bitmap? = null
    private var circularAvatar: Bitmap? = null

    // Animated avatar loop playback
    private var avatarPlayer: MediaPlayer? = null
    private var avatarClipFile: File? = null
    private var avatarVideoW = 0
    private var avatarVideoH = 0

    private var latestState = MuseRoomsUiState()
    private var latestDock = KeyBinding.overlayDock(context)
    private var attached = false
    private var currentMode: DisplayMode? = null
    private var currentDock: OverlayDock? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var minimized = false
    private var wasPhoneEligible = false

    private var lastActionKey = ""
    private var phoneLastTranscript = ""
    private var pttLastTranscript = ""
    private var pttLastCaptionShown = false
    private var pttLastBtnKey = ""
    private var pttLastDotColor = 0

    private val rootContainer: FrameLayout

    // --- 1. Expanded Phone Card (340 x 720, corner 28) ---
    private val phoneCard: FrameLayout
    private val collapseHitArea: FrameLayout
    private val phoneAvatarRing: AvatarStatusRingView
    private val phoneAvatarImage: ImageView
    private val phoneAvatarVideo: TextureView
    private val phoneNameView: TextView
    private val phoneCaptionScroll: TopFadeScrollView
    private val phoneCaptionText: TextView
    private val phoneLeftBtn: FrameLayout
    private val phoneRightBtn: FrameLayout

    // --- 2. Collapsed In-Call Mini Card (340 x 64, corner 18, top-right) ---
    private val miniCard: LinearLayout
    private val miniAvatarRing: AvatarStatusRingView
    private val miniAvatarImage: ImageView
    private val miniLineView: TextView
    private val miniHangupBtn: ImageView

    // --- 3. PTT Compact Card (width 340, corner 18, top-center) ---
    private val pttCard: LinearLayout
    private val pttDot: View
    private val pttDotBg = circleBg(WarmOverlayTheme.RING_LISTENING)
    private val pttStatusView: TextView
    private val pttWaveform: VoiceWaveformView
    private val pttActionBtn: ImageView
    private val pttCaptionScroll: TopFadeScrollView
    private val pttCaptionText: TextView

    init {
        val circularOutline = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }

        // ==================== Expanded Phone Card ====================
        val ringPad = dp(18)
        val avatarDia = u(220)
        val avatarOuterSize = avatarDia + ringPad * 2

        phoneAvatarRing = AvatarStatusRingView(context, ringInsetPx = ringPad.toFloat())
        phoneAvatarImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        // Keep TextureView VISIBLE (using alpha 0..1) so SurfaceTexture always attaches & renders
        phoneAvatarVideo = TextureView(context).apply {
            isOpaque = false
            visibility = View.VISIBLE
            alpha = 0f
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    if (latestState.let { isPhoneEligible(it) && !minimized }) {
                        syncAvatarClip(latestState)
                    }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                    applyVideoCrop()
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    stopAvatarVideo()
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                    if (alpha < 1f && avatarPlayer != null) {
                        applyVideoCrop()
                        alpha = 1f
                    }
                }
            }
        }

        val avatarClipHost = FrameLayout(context).apply {
            outlineProvider = circularOutline
            clipToOutline = true
            addView(phoneAvatarImage, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(phoneAvatarVideo, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val borderPx = dp(4)
        val avatarWhiteFrame = FrameLayout(context).apply {
            background = circleBg(Color.WHITE)
            setPadding(borderPx, borderPx, borderPx, borderPx)
            addView(avatarClipHost, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val avatarGroup = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            addView(phoneAvatarRing, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(avatarWhiteFrame, FrameLayout.LayoutParams(avatarDia, avatarDia, Gravity.CENTER))
        }

        phoneNameView = TextView(context).apply {
            setTextColor(WarmOverlayTheme.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        phoneCaptionText = TextView(context).apply {
            setTextColor(WarmOverlayTheme.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setLineSpacing(0f, 1.55f)
            gravity = Gravity.CENTER_HORIZONTAL
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                lineBreakStyle = LineBreakConfig.LINE_BREAK_STYLE_STRICT
                lineBreakWordStyle = LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
            }
        }
        phoneCaptionScroll = TopFadeScrollView(context, fadeLengthPx = u(22)).apply {
            setPadding(u(26), 0, u(26), 0)
            addView(phoneCaptionText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        val btnDia = u(62)
        phoneLeftBtn = FrameLayout(context).apply { elevation = dpf(4f) }
        phoneRightBtn = FrameLayout(context).apply { elevation = dpf(4f) }
        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(phoneLeftBtn, LinearLayout.LayoutParams(btnDia, btnDia).apply { marginEnd = u(48) })
            addView(phoneRightBtn, LinearLayout.LayoutParams(btnDia, btnDia))
        }

        val cardColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            addView(
                avatarGroup,
                LinearLayout.LayoutParams(avatarOuterSize, avatarOuterSize).apply {
                    topMargin = (u(120) - ringPad).coerceAtLeast(0)
                },
            )
            addView(
                phoneNameView,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = (u(18) - ringPad).coerceAtLeast(0)
                    marginStart = u(24)
                    marginEnd = u(24)
                },
            )
            addView(
                phoneCaptionScroll,
                LinearLayout.LayoutParams(MATCH_PARENT, u(96)).apply {
                    topMargin = u(24)
                },
            )
            addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
            addView(
                buttonRow,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = u(44)
                },
            )
        }

        val iconOffset = (dp(44) - dp(20)) / 2
        collapseHitArea = FrameLayout(context).apply {
            val icon = CollapseArrowView(context)
            addView(icon, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            setOnClickListener {
                if (latestState.previewCallCard && latestState.callPhase == CallPhase.IDLE && !latestState.museCalling) {
                    MuseRoomsRuntime.dismissCallPreview()
                } else {
                    minimized = true
                    renderLatest()
                }
            }
        }

        phoneCard = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            background = WarmOverlayTheme.warmCardBg(uf(WarmOverlayTheme.CARD_CORNER_DESIGN), dp(1))
            elevation = dpf(WarmOverlayTheme.ELEVATION_DP)
            addView(cardColumn, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(
                collapseHitArea,
                FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply {
                    topMargin = (dp(16) - iconOffset).coerceAtLeast(0)
                    marginEnd = (dp(16) - iconOffset).coerceAtLeast(0)
                },
            )
        }
        installDragBehavior(phoneCard)

        // ==================== Collapsed In-Call Mini Card (340 x 64, unified corner 28) ====================
        val miniPad = dp(8)
        val miniAvatarDia = u(40)
        miniAvatarRing = AvatarStatusRingView(context, ringInsetPx = miniPad.toFloat())
        miniAvatarImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        val miniClipHost = FrameLayout(context).apply {
            outlineProvider = circularOutline
            clipToOutline = true
            addView(miniAvatarImage, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val miniWhiteBorder = dp(2)
        val miniAvatarWhite = FrameLayout(context).apply {
            background = circleBg(Color.WHITE)
            setPadding(miniWhiteBorder, miniWhiteBorder, miniWhiteBorder, miniWhiteBorder)
            addView(miniClipHost, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val miniAvatarBox = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            addView(miniAvatarRing, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(miniAvatarWhite, FrameLayout.LayoutParams(miniAvatarDia, miniAvatarDia, Gravity.CENTER))
        }

        miniLineView = TextView(context).apply {
            setTextColor(WarmOverlayTheme.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val miniHangupSize = u(34)
        miniHangupBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_hangup)
            setColorFilter(Color.WHITE)
            val pad = (miniHangupSize * 0.24f).roundToInt()
            setPadding(pad, pad, pad, pad)
            background = circleBg(WarmOverlayTheme.BTN_HANGUP_BG)
            setOnClickListener { MuseRoomsRuntime.hangupCall("overlay_button") }
        }
        miniCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(12), 0, dp(14), 0)
            background = WarmOverlayTheme.warmCardBg(uf(WarmOverlayTheme.CARD_CORNER_DESIGN), dp(1))
            elevation = dpf(WarmOverlayTheme.ELEVATION_DP)
            addView(miniAvatarBox, LinearLayout.LayoutParams(miniAvatarDia + miniPad * 2, miniAvatarDia + miniPad * 2))
            addView(
                miniLineView,
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginStart = dp(10)
                    marginEnd = dp(10)
                },
            )
            addView(miniHangupBtn, LinearLayout.LayoutParams(miniHangupSize, miniHangupSize))
            setOnClickListener {
                minimized = false
                renderLatest()
            }
        }

        // ==================== PTT Compact Card (width 340, corner 18, top-center) ====================
        pttDot = View(context).apply { background = pttDotBg }
        pttStatusView = TextView(context).apply {
            setTextColor(WarmOverlayTheme.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        pttWaveform = VoiceWaveformView(context)
        val pttBtnSize = dp(32)
        pttActionBtn = ImageView(context).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val pttTopRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(pttDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
            addView(pttStatusView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(10) })
            addView(pttWaveform, LinearLayout.LayoutParams(0, dp(22), 1f).apply { marginEnd = dp(10) })
            addView(pttActionBtn, LinearLayout.LayoutParams(pttBtnSize, pttBtnSize))
        }

        pttCaptionText = TextView(context).apply {
            setTextColor(WarmOverlayTheme.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setLineSpacing(0f, 1.42f)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                lineBreakStyle = LineBreakConfig.LINE_BREAK_STYLE_STRICT
                lineBreakWordStyle = LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
            }
        }
        pttCaptionScroll = TopFadeScrollView(context, fadeLengthPx = dp(14)).apply {
            visibility = View.GONE
            addView(pttCaptionText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        pttCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(14), dp(12))
            background = WarmOverlayTheme.warmCardBg(uf(WarmOverlayTheme.CARD_CORNER_DESIGN), dp(1))
            elevation = dpf(WarmOverlayTheme.ELEVATION_DP)
            addView(pttTopRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(pttCaptionScroll, LinearLayout.LayoutParams(MATCH_PARENT, dp(64)).apply { topMargin = dp(6) })
        }

        rootContainer = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            addView(phoneCard, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(miniCard, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(pttCard, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    fun start() {
        if (collectorJob != null) return
        collectorJob = scope.launch {
            combine(MuseRoomsRuntime.state, KeyBinding.overlayDock) { st, dock -> st to dock }
                .collectLatest { (st, dock) ->
                    render(st, dock)
                }
        }
    }

    fun stop() {
        collectorJob?.cancel()
        collectorJob = null
        WarmOverlayTheme.activeCallCardMode.value = WarmOverlayTheme.CallCardMode.NONE
        phoneAvatarRing.stopAnimations()
        miniAvatarRing.stopAnimations()
        pttWaveform.stop()
        stopAvatarVideo()
        detach()
        scope.cancel()
    }

    private fun renderLatest() {
        render(latestState, latestDock)
    }

    private fun isPhoneEligible(st: MuseRoomsUiState): Boolean =
        !st.pttRecording && (
            st.museCalling ||
                st.museConnecting ||
                (!st.pttMode && st.callPhase != CallPhase.IDLE) ||
                st.previewCallCard
            )

    private fun shouldShow(st: MuseRoomsUiState): Boolean =
        st.pttRecording || (st.pttMode && st.callPhase != CallPhase.IDLE) || isPhoneEligible(st)

    private fun render(st: MuseRoomsUiState, dock: OverlayDock) {
        latestState = st
        latestDock = dock

        if (st.callFailure != null && st.callPhase == CallPhase.IDLE && !st.museCalling && !st.previewCallCard) {
            val failure = st.callFailure
            MuseRoomsRuntime.closeCallFailure()
            Toast.makeText(context, failureMessage(failure), Toast.LENGTH_SHORT).show()
        }

        val phoneEligible = isPhoneEligible(st)
        if (phoneEligible && !wasPhoneEligible) {
            minimized = false
        }
        if (!phoneEligible) {
            minimized = false
        }
        wasPhoneEligible = phoneEligible

        val canMinimize = (!st.pttMode && st.callPhase != CallPhase.IDLE) || st.previewCallCard
        if (!canMinimize) {
            minimized = false
        }

        if (!shouldShow(st) || !Settings.canDrawOverlays(context)) {
            WarmOverlayTheme.activeCallCardMode.value = WarmOverlayTheme.CallCardMode.NONE
            phoneAvatarRing.stopAnimations()
            miniAvatarRing.stopAnimations()
            pttWaveform.stop()
            stopAvatarVideo()
            detach()
            return
        }

        still.follow(st.avatarAssets)
        val mode = when {
            !phoneEligible -> DisplayMode.PTT_BAR
            minimized -> DisplayMode.PHONE_MINI
            else -> DisplayMode.PHONE_EXPANDED
        }

        WarmOverlayTheme.activeCallCardMode.value = when (mode) {
            DisplayMode.PHONE_EXPANDED -> WarmOverlayTheme.CallCardMode.EXPANDED
            DisplayMode.PHONE_MINI -> WarmOverlayTheme.CallCardMode.MINI
            DisplayMode.PTT_BAR -> WarmOverlayTheme.CallCardMode.NONE
        }

        attachOrUpdate(mode, dock)

        when (mode) {
            DisplayMode.PHONE_EXPANDED -> {
                phoneCard.visibility = View.VISIBLE
                miniCard.visibility = View.GONE
                pttCard.visibility = View.GONE
                miniAvatarRing.stopAnimations()
                pttWaveform.stop()
                renderExpandedPhone(st, canMinimize)
            }
            DisplayMode.PHONE_MINI -> {
                phoneCard.visibility = View.GONE
                miniCard.visibility = View.VISIBLE
                pttCard.visibility = View.GONE
                phoneAvatarRing.stopAnimations()
                pttWaveform.stop()
                stopAvatarVideo()
                renderMiniPhone(st)
            }
            DisplayMode.PTT_BAR -> {
                phoneCard.visibility = View.GONE
                miniCard.visibility = View.GONE
                pttCard.visibility = View.VISIBLE
                phoneAvatarRing.stopAnimations()
                miniAvatarRing.stopAnimations()
                stopAvatarVideo()
                renderPttBar(st)
            }
        }
    }

    private fun renderExpandedPhone(st: MuseRoomsUiState, canMinimize: Boolean) {
        val name = st.museName.ifBlank { "Muse" }
        if (phoneNameView.text != name) phoneNameView.text = name

        collapseHitArea.visibility = if (canMinimize) View.VISIBLE else View.GONE

        updateStillAvatars()
        if (phoneAvatarVideo.isAvailable) {
            syncAvatarClip(st)
        }

        val ringMode = when {
            st.callPhase == CallPhase.SPEAKING -> AvatarStatusRingView.Mode.SPEAKING
            st.callPhase == CallPhase.LISTENING || st.museCalling -> AvatarStatusRingView.Mode.LISTENING
            else -> AvatarStatusRingView.Mode.IDLE
        }
        phoneAvatarRing.updateState(ringMode, st.micRms)

        val aiText = when {
            st.previewCallCard && st.callPhase == CallPhase.IDLE && !st.museCalling ->
                "我已经准备好了。\n\n刚才把待办安排推送到了左侧卡片，随时告诉我。"
            st.museCalling -> ""
            else -> st.transcriptText
        }
        updatePhoneCaptions(aiText)

        when {
            st.museCalling -> setRingActions()
            else -> {
                val interruptActive = st.callPhase == CallPhase.SPEAKING || st.previewCallCard
                setCallActions(
                    interruptActive = interruptActive,
                    isPreview = st.previewCallCard && st.callPhase == CallPhase.IDLE,
                )
            }
        }
    }

    private fun renderMiniPhone(st: MuseRoomsUiState) {
        updateStillAvatars()
        val ringMode = when (st.callPhase) {
            CallPhase.SPEAKING -> AvatarStatusRingView.Mode.SPEAKING
            CallPhase.LISTENING -> AvatarStatusRingView.Mode.LISTENING
            else -> AvatarStatusRingView.Mode.IDLE
        }
        miniAvatarRing.updateState(ringMode, st.micRms)

        val name = st.museName.ifBlank { "Muse" }
        val line = if (st.previewCallCard && st.callPhase == CallPhase.IDLE) {
            "随时告诉我"
        } else {
            latestAiCaptionLine(st.transcriptText).ifBlank { name }
        }
        if (miniLineView.text != line) miniLineView.text = line

        miniHangupBtn.setOnClickListener {
            if (st.previewCallCard && st.callPhase == CallPhase.IDLE) {
                MuseRoomsRuntime.dismissCallPreview()
            } else {
                MuseRoomsRuntime.hangupCall("overlay_button")
            }
        }
    }

    private fun renderPttBar(st: MuseRoomsUiState) {
        if (st.pttRecording) {
            updatePttDot(WarmOverlayTheme.RING_LISTENING)
            val sec = st.pttDurationMs / 1000.0
            pttStatusView.text = "%.1fs".format(sec)
            pttWaveform.update(st.micRms, WarmOverlayTheme.RING_LISTENING)
            setPttAction(key = "ptt_rec", bg = WarmOverlayTheme.BTN_INTERRUPT_BG, iconRes = R.drawable.ic_close, iconTint = WarmOverlayTheme.TEXT_PRIMARY) {
                MuseRoomsRuntime.cancelKeyHoldOnly()
            }
            hidePttCaptions()
            return
        }

        val name = st.museName.ifBlank { "Muse" }
        val isSpeaking = st.callPhase == CallPhase.SPEAKING
        val waveColor = if (isSpeaking) WarmOverlayTheme.RING_SPEAKING else WarmOverlayTheme.RING_LISTENING
        updatePttDot(waveColor)
        pttStatusView.text = name
        val rms = if (isSpeaking) 820 else st.micRms
        pttWaveform.update(rms, waveColor)
        setPttAction(key = "ptt_reply", bg = WarmOverlayTheme.BTN_HANGUP_BG, iconRes = R.drawable.ic_hangup, iconTint = Color.WHITE) {
            MuseRoomsRuntime.hangupCall("overlay_button")
        }
        updatePttCaptions(st.transcriptText)
    }

    private fun setRingActions() {
        val key = "ring"
        if (lastActionKey == key) return
        lastActionKey = key

        phoneLeftBtn.removeAllViews()
        phoneLeftBtn.background = circleBg(WarmOverlayTheme.BTN_HANGUP_BG)
        phoneLeftBtn.alpha = 1f
        phoneLeftBtn.addView(iconView(R.drawable.ic_hangup, Color.WHITE, dp(26)), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        phoneLeftBtn.setOnClickListener { MuseRoomsRuntime.declineMuseCall() }

        phoneRightBtn.removeAllViews()
        phoneRightBtn.background = circleBg(WarmOverlayTheme.BTN_ANSWER_BG)
        phoneRightBtn.alpha = 1f
        phoneRightBtn.addView(iconView(R.drawable.ic_answer, Color.WHITE, dp(26)), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        phoneRightBtn.setOnClickListener { MuseRoomsRuntime.answerMuseCall() }
    }

    private fun setCallActions(interruptActive: Boolean, isPreview: Boolean) {
        val key = "call_${interruptActive}_$isPreview"
        if (lastActionKey == key) return
        lastActionKey = key

        phoneLeftBtn.removeAllViews()
        phoneLeftBtn.background = circleBg(WarmOverlayTheme.BTN_INTERRUPT_BG)
        phoneLeftBtn.alpha = if (interruptActive) 1f else 0.55f
        phoneLeftBtn.addView(StopSquareView(context), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        phoneLeftBtn.setOnClickListener {
            if (interruptActive && !isPreview) MuseRoomsRuntime.bargeInCall()
        }

        phoneRightBtn.removeAllViews()
        phoneRightBtn.background = circleBg(WarmOverlayTheme.BTN_HANGUP_BG)
        phoneRightBtn.alpha = 1f
        phoneRightBtn.addView(iconView(R.drawable.ic_hangup, Color.WHITE, dp(26)), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        phoneRightBtn.setOnClickListener {
            if (isPreview) MuseRoomsRuntime.dismissCallPreview()
            else MuseRoomsRuntime.hangupCall("overlay_button")
        }
    }

    private fun iconView(res: Int, tint: Int, sizePx: Int): ImageView = ImageView(context).apply {
        setImageResource(res)
        setColorFilter(tint)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = ((u(62) - sizePx) / 2).coerceAtLeast(dp(12))
        setPadding(pad, pad, pad, pad)
    }

    private fun setPttAction(key: String, bg: Int, iconRes: Int, iconTint: Int, onClick: () -> Unit) {
        if (pttLastBtnKey == key) return
        pttLastBtnKey = key
        pttActionBtn.background = circleBg(bg)
        pttActionBtn.setImageResource(iconRes)
        pttActionBtn.setColorFilter(iconTint)
        pttActionBtn.setOnClickListener { onClick() }
    }

    private fun updatePhoneCaptions(raw: String) {
        val aiOnly = formatAiCaptions(raw, WarmOverlayTheme.TEXT_PRIMARY, WarmOverlayTheme.TEXT_SECONDARY)
        if (aiOnly.isBlank()) {
            phoneLastTranscript = ""
            if (phoneCaptionText.text.isNotEmpty()) {
                phoneCaptionText.text = ""
            }
            return
        }
        if (raw != phoneLastTranscript) {
            phoneLastTranscript = raw
            phoneCaptionText.text = aiOnly
            phoneCaptionScroll.post { phoneCaptionScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun hidePttCaptions() {
        pttLastTranscript = ""
        if (pttLastCaptionShown) {
            pttLastCaptionShown = false
            pttCaptionScroll.visibility = View.GONE
        }
        if (pttCaptionText.text.isNotEmpty()) {
            pttCaptionText.text = ""
        }
    }

    private fun updatePttCaptions(raw: String) {
        val aiOnly = formatAiCaptions(raw, WarmOverlayTheme.TEXT_PRIMARY, WarmOverlayTheme.TEXT_SECONDARY)
        if (aiOnly.isBlank()) {
            hidePttCaptions()
            return
        }
        if (!pttLastCaptionShown) {
            pttLastCaptionShown = true
            pttCaptionScroll.visibility = View.VISIBLE
        }
        if (raw != pttLastTranscript) {
            pttLastTranscript = raw
            pttCaptionText.text = aiOnly
            pttCaptionScroll.post { pttCaptionScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun updateStillAvatars() {
        val raw = still.bitmap
        if (raw == null) {
            if (sourceAvatar != null || phoneAvatarImage.drawable == null) {
                sourceAvatar = null
                circularAvatar = null
                phoneAvatarImage.setImageResource(R.drawable.ic_person)
                phoneAvatarImage.setColorFilter(WarmOverlayTheme.ICON_MUTED)
                phoneAvatarImage.background = circleBg(0xFFE7E1D5.toInt())
                val pad = u(56)
                phoneAvatarImage.setPadding(pad, pad, pad, pad)

                miniAvatarImage.setImageResource(R.drawable.ic_person)
                miniAvatarImage.setColorFilter(WarmOverlayTheme.ICON_MUTED)
                miniAvatarImage.background = circleBg(0xFFE7E1D5.toInt())
                miniAvatarImage.setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            return
        }
        if (raw !== sourceAvatar) {
            sourceAvatar = raw
            circularAvatar = WarmOverlayTheme.cropCircleBitmap(raw)
            phoneAvatarImage.clearColorFilter()
            phoneAvatarImage.background = null
            phoneAvatarImage.setPadding(0, 0, 0, 0)
            phoneAvatarImage.setImageBitmap(circularAvatar)

            miniAvatarImage.clearColorFilter()
            miniAvatarImage.background = null
            miniAvatarImage.setPadding(0, 0, 0, 0)
            miniAvatarImage.setImageBitmap(circularAvatar)
        }
    }

    private fun syncAvatarClip(st: MuseRoomsUiState) {
        val desired = selectAvatarClip(st.callPhase, st.avatarAssets)?.takeIf { it.isFile }
        val texture = phoneAvatarVideo.surfaceTexture
        if (desired == null) {
            stopAvatarVideo()
            return
        }
        if (texture == null) return
        if (avatarClipFile?.absolutePath == desired.absolutePath && avatarPlayer != null) return
        startAvatarVideo(desired, texture)
    }

    private fun selectAvatarClip(phase: CallPhase, assets: AvatarAssets): File? = when (phase) {
        CallPhase.CONNECTING, CallPhase.WAKING_VM -> assets.wakingClip ?: assets.idleClip
        CallPhase.THINKING -> assets.workingClip ?: assets.idleClip
        else -> assets.idleClip
    }

    private fun startAvatarVideo(file: File, texture: SurfaceTexture) {
        stopAvatarVideo()
        val mp = MediaPlayer()
        avatarPlayer = mp
        avatarClipFile = file
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            mp.setDataSource(file.absolutePath)
            val surface = Surface(texture)
            try {
                mp.setSurface(surface)
            } finally {
                surface.release()
            }
            mp.setVolume(0f, 0f)
            mp.isLooping = true
            mp.setOnVideoSizeChangedListener { p, w, h ->
                if (p === avatarPlayer && w > 0 && h > 0) {
                    avatarVideoW = w
                    avatarVideoH = h
                    applyVideoCrop()
                }
            }
            mp.setOnInfoListener { p, what, _ ->
                if (p === avatarPlayer && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    applyVideoCrop()
                    phoneAvatarVideo.alpha = 1f
                }
                false
            }
            mp.setOnPreparedListener { p ->
                if (p === avatarPlayer) {
                    Log.i(TAG, "Avatar clip playing: ${file.name} (${avatarVideoW}x$avatarVideoH)")
                    applyVideoCrop()
                    p.start()
                }
            }
            mp.setOnErrorListener { p, what, extra ->
                Log.w(TAG, "Avatar clip error ($what/$extra) on ${file.name}")
                if (p === avatarPlayer) stopAvatarVideo()
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            Log.w(TAG, "Avatar clip failed: ${e.message}")
            stopAvatarVideo()
        }
    }

    private fun stopAvatarVideo() {
        avatarClipFile = null
        avatarVideoW = 0
        avatarVideoH = 0
        phoneAvatarVideo.alpha = 0f
        val mp = avatarPlayer ?: return
        avatarPlayer = null
        runCatching { mp.release() }
    }

    private fun applyVideoCrop() {
        val vw = avatarVideoW
        val vh = avatarVideoH
        val viewW = phoneAvatarVideo.width.toFloat()
        val viewH = phoneAvatarVideo.height.toFloat()
        if (vw <= 0 || vh <= 0 || viewW <= 0f || viewH <= 0f) return
        val videoAspect = vw.toFloat() / vh.toFloat()
        val viewAspect = viewW / viewH
        val sx: Float
        val sy: Float
        if (videoAspect > viewAspect) {
            sx = videoAspect / viewAspect
            sy = 1f
        } else {
            sx = 1f
            sy = viewAspect / videoAspect
        }
        val m = Matrix()
        m.setScale(sx, sy, viewW / 2f, viewH / 2f)
        phoneAvatarVideo.setTransform(m)
    }

    private fun updatePttDot(color: Int) {
        if (pttLastDotColor != color) {
            pttLastDotColor = color
            pttDotBg.setColor(color)
        }
    }

    private fun failureMessage(failure: CallFailure): String = when (failure.why) {
        CallFailure.Why.CHAT_GONE -> "对话分支已被删除"
        CallFailure.Why.UNREACHABLE -> "无法连接到 Muse"
        CallFailure.Why.BROKEN_OFF -> "通话意外中断"
        CallFailure.Why.SERVER -> "服务异常"
    }

    private fun buildLayoutParams(mode: DisplayMode, dock: OverlayDock): WindowManager.LayoutParams {
        val metrics = context.resources.displayMetrics
        val topY = WarmOverlayTheme.topMargin(context)
        val cardW = u(WarmOverlayTheme.CARD_DESIGN_WIDTH).coerceAtMost(metrics.widthPixels - dp(32))
        val cardH: Int
        val gravity: Int
        val x: Int

        when (mode) {
            DisplayMode.PHONE_EXPANDED -> {
                cardH = u(720).coerceAtMost(metrics.heightPixels - topY - dp(8))
                when (dock) {
                    OverlayDock.LEFT -> {
                        gravity = Gravity.TOP or Gravity.START
                        x = dp(24)
                    }
                    OverlayDock.CENTER -> {
                        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        x = 0
                    }
                    OverlayDock.RIGHT -> {
                        gravity = Gravity.TOP or Gravity.END
                        x = dp(24)
                    }
                }
            }
            DisplayMode.PHONE_MINI -> {
                cardH = u(64)
                gravity = Gravity.TOP or Gravity.END
                x = dp(24)
            }
            DisplayMode.PTT_BAR -> {
                cardH = WRAP_CONTENT
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
            }
        }
        return WindowManager.LayoutParams(
            cardW,
            cardH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            this.gravity = gravity
            this.x = x
            this.y = topY
        }
    }

    private fun attachOrUpdate(mode: DisplayMode, dock: OverlayDock) {
        val wm = windowManager ?: return
        if (!attached) {
            val lp = buildLayoutParams(mode, dock).also { layoutParams = it }
            currentMode = mode
            currentDock = dock
            try {
                wm.addView(rootContainer, lp)
                attached = true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to attach call overlay: ${e.message}")
            }
            return
        }
        if (currentMode != mode || currentDock != dock) {
            val lp = buildLayoutParams(mode, dock).also { layoutParams = it }
            currentMode = mode
            currentDock = dock
            runCatching { wm.updateViewLayout(rootContainer, lp) }
        }
    }

    private fun detach() {
        phoneLastTranscript = ""
        pttLastTranscript = ""
        pttLastCaptionShown = false
        phoneCaptionText.text = ""
        pttCaptionText.text = ""
        pttCaptionScroll.visibility = View.GONE
        lastActionKey = ""
        pttLastBtnKey = ""
        if (!attached) return
        currentMode = null
        currentDock = null
        mainHandler.post {
            if (!attached) return@post
            try {
                windowManager?.removeViewImmediate(rootContainer)
            } catch (_: Exception) {
            } finally {
                attached = false
            }
        }
    }

    private fun installDragBehavior(handle: View) {
        var downX = 0f
        var downY = 0f
        var startLpX = 0
        var startLpY = 0
        handle.setOnTouchListener { _, event ->
            val lp = layoutParams ?: return@setOnTouchListener false
            val endAnchored = (lp.gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.END
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startLpX = lp.x
                    startLpY = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!attached) return@setOnTouchListener false
                    val dx = (event.rawX - downX).roundToInt()
                    lp.x = if (endAnchored) startLpX - dx else startLpX + dx
                    lp.y = startLpY + (event.rawY - downY).roundToInt()
                    runCatching { windowManager?.updateViewLayout(rootContainer, lp) }
                    true
                }
                else -> false
            }
        }
    }

    private fun circleBg(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private companion object {
        const val TAG = "MuseOverlay"
    }
}
