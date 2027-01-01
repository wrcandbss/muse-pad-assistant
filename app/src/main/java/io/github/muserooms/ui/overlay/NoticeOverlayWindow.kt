package io.github.muserooms.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.text.LineBreakConfig
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.muserooms.R
import io.github.muserooms.input.KeyBinding
import io.github.muserooms.input.OverlayDock
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.MuseRoomsUiState
import io.github.muserooms.ui.StillPicture
import io.github.muserooms.ui.call.keepPunctuationWithWord
import io.github.muserooms.ui.overlay.WarmOverlayTheme.CallCardMode
import kotlin.math.abs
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
 * Floating text notice card (`TYPE_APPLICATION_OVERLAY`) for `display.card`, sharing the unified
 * warm-ivory material, circular mini avatar, and [WarmOverlayTheme.topMargin] baseline:
 * - Idle / PTT active: aligned top-right (`x = 24dp`, `y = topMargin`).
 * - Collapsed mini call card (`340×64`): stacked `12dp` directly beneath the mini card.
 * - Expanded call card (`340×720`): aligned on the same top baseline, placed `14dp` to the left
 *   of the expanded card (or `14dp` to the right if the expanded card is docked Left).
 * Supports horizontal swipe-to-dismiss cleanly while keeping adaptive `wrap_content` sizing.
 */
@SuppressLint("ClickableViewAccessibility")
internal class NoticeOverlayWindow(private val context: Context) {
    private data class Placement(
        val gravity: Int,
        val x: Int,
        val y: Int,
        val maxCardWidth: Int,
    )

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

    private var latestState = MuseRoomsUiState()
    private var latestDock = KeyBinding.overlayDock(context)
    private var latestCallMode = CallCardMode.NONE
    private var attached = false
    private var dismissing = false
    private var layoutParams: WindowManager.LayoutParams? = null
    private var currentText = ""
    private var lastPlacement: Placement? = null

    private val swipeHost: SwipeHost
    private val cardView: LinearLayout
    private val avatarImage: ImageView
    private val bodyScroll: ScrollView
    private val bodyText: TextView

    init {
        val circularOutline = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        val avatarDia = dp(38)
        val whiteBorder = dp(2)
        val outerRingPad = dp(2)
        avatarImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        val clipHost = FrameLayout(context).apply {
            outlineProvider = circularOutline
            clipToOutline = true
            addView(avatarImage, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val whiteFrame = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            setPadding(whiteBorder, whiteBorder, whiteBorder, whiteBorder)
            addView(clipHost, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val avatarBox = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), WarmOverlayTheme.RING_IDLE)
            }
            setPadding(outerRingPad, outerRingPad, outerRingPad, outerRingPad)
            addView(whiteFrame, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        bodyText = TextView(context).apply {
            setTextColor(WarmOverlayTheme.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setLineSpacing(0f, 1.38f)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                lineBreakStyle = LineBreakConfig.LINE_BREAK_STYLE_STRICT
                lineBreakWordStyle = LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
            }
        }
        bodyScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(bodyText, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }

        cardView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumWidth = dp(200)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = WarmOverlayTheme.warmCardBg(uf(WarmOverlayTheme.CARD_CORNER_DESIGN), dp(1))
            elevation = dpf(WarmOverlayTheme.ELEVATION_DP)
            addView(avatarBox, LinearLayout.LayoutParams(avatarDia, avatarDia).apply { marginEnd = dp(12) })
            addView(bodyScroll, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }

        swipeHost = SwipeHost(context, cardView) {
            dismissWithFadeOut()
        }.apply {
            clipChildren = false
            clipToPadding = false
            addView(cardView, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
    }

    fun start() {
        if (collectorJob != null) return
        collectorJob = scope.launch {
            combine(
                MuseRoomsRuntime.state,
                KeyBinding.overlayDock,
                WarmOverlayTheme.activeCallCardMode,
            ) { st, dock, callMode -> Triple(st, dock, callMode) }
                .collectLatest { (st, dock, callMode) ->
                    render(st, dock, callMode)
                }
        }
    }

    fun stop() {
        collectorJob?.cancel()
        collectorJob = null
        detach()
        scope.cancel()
    }

    private fun renderLatest() {
        render(latestState, latestDock, latestCallMode)
    }

    private fun render(st: MuseRoomsUiState, dock: OverlayDock, callMode: CallCardMode) {
        latestState = st
        latestDock = dock
        latestCallMode = callMode

        val raw = st.pinnedNotice.trim()
        if (raw.isEmpty() || !Settings.canDrawOverlays(context)) {
            currentText = ""
            dismissing = false
            detach()
            return
        }

        still.follow(st.avatarAssets)
        updateAvatar()

        val placement = computePlacement(dock, callMode)
        val avatarUsedW = dp(38) + dp(12) + dp(32)
        val maxBodyW = (placement.maxCardWidth - avatarUsedW).coerceAtLeast(dp(110))
        if (bodyText.maxWidth != maxBodyW) {
            bodyText.maxWidth = maxBodyW
        }

        val normalized = raw.replace(Regex("\\s*\\n{2,}\\s*"), "\n")
        if (normalized != currentText) {
            currentText = normalized
            dismissing = false
            swipeHost.reset()
            bodyText.text = keepPunctuationWithWord(normalized)
            val maxH = dp(180)
            bodyScroll.layoutParams = (bodyScroll.layoutParams as LinearLayout.LayoutParams).apply { height = WRAP_CONTENT }
            bodyScroll.post {
                if (bodyScroll.height > maxH) {
                    bodyScroll.layoutParams = (bodyScroll.layoutParams as LinearLayout.LayoutParams).apply { height = maxH }
                }
            }
        }
        attachOrUpdate(placement)
    }

    private fun computePlacement(dock: OverlayDock, callMode: CallCardMode): Placement {
        val screenW = context.resources.displayMetrics.widthPixels
        val topY = WarmOverlayTheme.topMargin(context)
        val expandedW = u(WarmOverlayTheme.CARD_DESIGN_WIDTH)
        val capMax = dp(340)

        return when (callMode) {
            CallCardMode.NONE -> Placement(
                gravity = Gravity.TOP or Gravity.END,
                x = dp(24),
                y = topY,
                maxCardWidth = minOf(capMax, screenW - dp(48)),
            )
            CallCardMode.MINI -> Placement(
                gravity = Gravity.TOP or Gravity.END,
                x = dp(24),
                y = topY + u(64) + dp(12),
                maxCardWidth = minOf(capMax, expandedW),
            )
            CallCardMode.EXPANDED -> when (dock) {
                OverlayDock.RIGHT -> {
                    val x = dp(24) + expandedW + dp(14)
                    Placement(
                        gravity = Gravity.TOP or Gravity.END,
                        x = x,
                        y = topY,
                        maxCardWidth = minOf(capMax, (screenW - x - dp(16)).coerceAtLeast(dp(200))),
                    )
                }
                OverlayDock.CENTER -> {
                    val leftSpace = (screenW - expandedW) / 2
                    val x = screenW - leftSpace + dp(14)
                    Placement(
                        gravity = Gravity.TOP or Gravity.END,
                        x = x,
                        y = topY,
                        maxCardWidth = minOf(capMax, (leftSpace - dp(30)).coerceAtLeast(dp(200))),
                    )
                }
                OverlayDock.LEFT -> {
                    val x = dp(24) + expandedW + dp(14)
                    Placement(
                        gravity = Gravity.TOP or Gravity.START,
                        x = x,
                        y = topY,
                        maxCardWidth = minOf(capMax, (screenW - x - dp(16)).coerceAtLeast(dp(200))),
                    )
                }
            }
        }
    }

    private fun updateAvatar() {
        val raw = still.bitmap
        if (raw == null) {
            if (sourceAvatar != null || avatarImage.drawable == null) {
                sourceAvatar = null
                circularAvatar = null
                avatarImage.setImageResource(R.drawable.ic_person)
                avatarImage.setColorFilter(WarmOverlayTheme.ICON_MUTED)
                avatarImage.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFFE7E1D5.toInt())
                }
                avatarImage.setPadding(dp(7), dp(7), dp(7), dp(7))
            }
            return
        }
        if (raw !== sourceAvatar) {
            sourceAvatar = raw
            circularAvatar = WarmOverlayTheme.cropCircleBitmap(raw)
            avatarImage.clearColorFilter()
            avatarImage.background = null
            avatarImage.setPadding(0, 0, 0, 0)
            avatarImage.setImageBitmap(circularAvatar)
        }
    }

    private fun dismissWithFadeOut() {
        if (dismissing) return
        dismissing = true
        currentText = ""
        MuseRoomsRuntime.dismissPinnedNotice()
    }

    private fun attachOrUpdate(placement: Placement) {
        val wm = windowManager ?: return
        if (!attached) {
            val lp = WindowManager.LayoutParams(
                WRAP_CONTENT,
                WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = placement.gravity
                x = placement.x
                y = placement.y
            }.also { layoutParams = it }
            lastPlacement = placement
            swipeHost.reset()
            try {
                wm.addView(swipeHost, lp)
                attached = true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to attach notice overlay: ${e.message}")
            }
        } else if (lastPlacement != placement && layoutParams != null) {
            val lp = layoutParams!!
            lp.gravity = placement.gravity
            lp.x = placement.x
            lp.y = placement.y
            lastPlacement = placement
            runCatching { wm.updateViewLayout(swipeHost, lp) }
        }
    }

    private fun detach() {
        lastPlacement = null
        if (!attached) return
        mainHandler.post {
            if (!attached) return@post
            try {
                windowManager?.removeViewImmediate(swipeHost)
            } catch (_: Exception) {
            } finally {
                attached = false
            }
        }
    }

    /** Handles horizontal swipe-to-dismiss cleanly while preserving vertical scrolling inside [cardView]. */
    private class SwipeHost(
        context: Context,
        private val target: View,
        private val onDismissed: () -> Unit,
    ) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var swiping = false
        private var dismissedOut = false

        fun reset() {
            dismissedOut = false
            swiping = false
            target.animate().cancel()
            target.translationX = 0f
            target.alpha = 1f
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (dismissedOut) return true
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    target.animate().cancel()
                    downX = ev.rawX
                    downY = ev.rawY
                    swiping = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.15f) {
                        swiping = true
                        return true
                    }
                }
            }
            return false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (dismissedOut) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    target.animate().cancel()
                    downX = event.rawX
                    downY = event.rawY
                    swiping = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!swiping && abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                        swiping = true
                    }
                    if (swiping) {
                        target.translationX = dx
                        val w = width.coerceAtLeast(1).toFloat()
                        target.alpha = (1f - abs(dx) / (w * 0.85f)).coerceIn(0.15f, 1f)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = target.translationX
                    val w = width.coerceAtLeast(1).toFloat()
                    if (abs(dx) >= w * 0.28f) {
                        dismissedOut = true
                        val dir = if (dx >= 0f) w else -w
                        target.animate()
                            .translationX(dir)
                            .alpha(0f)
                            .setDuration(150L)
                            .setInterpolator(AccelerateInterpolator())
                            .withEndAction { onDismissed() }
                            .start()
                    } else {
                        target.animate()
                            .translationX(0f)
                            .alpha(1f)
                            .setDuration(180L)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                    swiping = false
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    private companion object {
        const val TAG = "MuseNoticeOverlay"
    }
}
