package io.github.muserooms.ui.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ScrollView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Shared warm-ivory ("素笺浅米") frosted theme, unified top baseline, placement coordination,
 * fading scroll view, status ring, and audio waveform visuals for all global overlays.
 */
internal object WarmOverlayTheme {
    enum class CallCardMode { NONE, EXPANDED, MINI }

    val BG_CARD = 0xF4F3EFE6.toInt()
    val STROKE_CARD = 0x99FFFFFF.toInt()
    val TEXT_PRIMARY = 0xFF2C2824.toInt()
    val TEXT_SECONDARY = 0xFF8E867B.toInt()
    val ICON_MUTED = 0xFF7A7368.toInt()

    val RING_IDLE = 0xFFD6CCBA.toInt()
    val RING_SPEAKING = 0xFFD4A373.toInt()
    val RING_LISTENING = 0xFF7DA87B.toInt()

    val BTN_INTERRUPT_BG = 0xFFDED8CC.toInt()
    val BTN_HANGUP_BG = 0xFFDE4A42.toInt()
    val BTN_ANSWER_BG = 0xFF5D9967.toInt()

    const val ELEVATION_DP = 12f
    const val CARD_DESIGN_WIDTH = 340
    const val CARD_CORNER_DESIGN = 28

    /** Broadcasts whether the call overlay is hidden, expanded (`340x720`), or collapsed (`340x64`) so NoticeOverlay aligns dynamically. */
    val activeCallCardMode = MutableStateFlow(CallCardMode.NONE)

    fun statusBarHeight(context: Context): Int {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val h = if (id > 0) context.resources.getDimensionPixelSize(id) else 0
        return if (h > 0) h else dp(context, 24)
    }

    /** Unified top Y offset shared by expanded call card, collapsed mini card, notice card, and PTT bar. */
    fun topMargin(context: Context): Int = statusBarHeight(context) + dp(context, 10)

    /** Proportional scale keeping the `340x720` card aligned to [topMargin] without clipping the screen bottom. */
    fun designScale(context: Context): Float {
        val m = context.resources.displayMetrics
        val top = topMargin(context)
        val availH = (m.heightPixels - top - dp(context, 12)).coerceAtLeast(360)
        return minOf(m.density, availH / 720f, (m.widthPixels - dp(context, 24)) / 340f).coerceAtLeast(0.70f)
    }

    fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).roundToInt()

    fun dpf(context: Context, value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics)

    fun warmCardBg(cornerRadiusPx: Float, strokePx: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = cornerRadiusPx
        setColor(BG_CARD)
        setStroke(strokePx, STROKE_CARD)
    }

    fun cropCircleBitmap(src: Bitmap): Bitmap {
        val size = minOf(src.width, src.height).coerceAtLeast(1)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val radius = size / 2f
        canvas.drawCircle(radius, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val left = (src.width - size) / 2
        val top = (src.height - size) / 2
        canvas.drawBitmap(src, Rect(left, top, left + size, top + size), Rect(0, 0, size, size), paint)
        return out
    }
}

/**
 * ScrollView whose top edge fades out purely by attenuating the text alpha (zero solid mask view),
 * leaving the underlying semi-transparent warm-ivory card completely uniform with no pale bar.
 */
internal class TopFadeScrollView(context: Context, fadeLengthPx: Int) : ScrollView(context) {
    init {
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(fadeLengthPx)
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }

    override fun getBottomFadingEdgeStrength(): Float = 0f

    override fun getSolidColor(): Int = 0
}

/** Minimal dual inward-arrow collapse icon (`↘↖`) without any pill background. */
internal class CollapseArrowView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = WarmOverlayTheme.ICON_MUTED
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = WarmOverlayTheme.dpf(context, 1.8f)
    }
    private val iconPx = WarmOverlayTheme.dpf(context, 20f)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val half = iconPx * 0.42f
        val inner = iconPx * 0.11f
        val head = iconPx * 0.22f

        canvas.drawLine(cx + half, cy - half, cx + inner, cy - inner, paint)
        canvas.drawLine(cx + inner, cy - inner, cx + inner + head, cy - inner, paint)
        canvas.drawLine(cx + inner, cy - inner, cx + inner, cy - inner - head, paint)

        canvas.drawLine(cx - half, cy + half, cx - inner, cy + inner, paint)
        canvas.drawLine(cx - inner, cy + inner, cx - inner - head, cy + inner, paint)
        canvas.drawLine(cx - inner, cy + inner, cx - inner, cy + inner + head, paint)
    }
}

/** Rounded solid square stop icon (`■`, 18x18dp, 3dp radius) inside the interrupt button. */
internal class StopSquareView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = WarmOverlayTheme.TEXT_PRIMARY
        style = Paint.Style.FILL
    }
    private val sizePx = WarmOverlayTheme.dpf(context, 18f)
    private val radiusPx = WarmOverlayTheme.dpf(context, 3f)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = (width - sizePx) / 2f
        val top = (height - sizePx) / 2f
        canvas.drawRoundRect(left, top, left + sizePx, top + sizePx, radiusPx, radiusPx, paint)
    }
}

/** Animated vertical-bar audio waveform for the PTT card, driven smoothly by mic/voice RMS. */
internal class VoiceWaveformView(context: Context) : View(context) {
    private val barCount = 18
    private var barColor = WarmOverlayTheme.RING_LISTENING
    private var targetLevel = 0.08f
    private var smoothLevel = 0.08f
    private var animPhase = 0f

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = barColor
    }

    private val animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
        duration = 1_100L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { anim ->
            animPhase = anim.animatedValue as Float
            smoothLevel += (targetLevel - smoothLevel) * 0.24f
            invalidate()
        }
    }

    fun update(rms: Int, color: Int) {
        barColor = color
        barPaint.color = color
        targetLevel = (rms / 1400f).coerceIn(0.08f, 1.0f)
        if (!animator.isStarted) animator.start()
    }

    fun stop() {
        animator.cancel()
        smoothLevel = 0.08f
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val maxH = height * 0.88f
        val minH = maxOf(height * 0.18f, WarmOverlayTheme.dpf(context, 3f))
        val step = width.toFloat() / barCount
        val barW = (step * 0.46f).coerceIn(WarmOverlayTheme.dpf(context, 2f), WarmOverlayTheme.dpf(context, 3.2f))
        val corner = barW / 2f
        val cy = height / 2f

        for (i in 0 until barCount) {
            val normPos = (i + 0.5f) / barCount
            // Soft Hanning taper toward edges so ends naturally settle
            val window = sin(normPos * PI).toFloat().coerceIn(0.25f, 1f)
            val ripple = 0.5f + 0.5f * sin(animPhase * 2f + i * 0.72f)
            val energy = (0.14f + smoothLevel * 0.86f) * window
            val barH = (minH + (maxH - minH) * energy * (0.42f + 0.58f * ripple)).coerceIn(minH, maxH)
            val cx = (i + 0.5f) * step
            val left = cx - barW / 2f
            val top = cy - barH / 2f
            barPaint.alpha = (145 + (110 * energy)).roundToInt().coerceIn(135, 255)
            canvas.drawRoundRect(left, top, left + barW, top + barH, corner, corner, barPaint)
        }
    }
}

/**
 * Implicit status ring rendered behind the circular avatar without altering layout height:
 * - [Mode.IDLE]: calm `2dp` `#D6CCBA` hairline ring.
 * - [Mode.SPEAKING]: warm gold (`#D4A373`) soft 1.8 s sinusoidal breathing halo.
 * - [Mode.LISTENING]: sage green (`#7DA87B`) subtle RMS-interpolated ring + single soft ripple.
 */
internal class AvatarStatusRingView(
    context: Context,
    private val ringInsetPx: Float,
) : View(context) {
    enum class Mode { IDLE, SPEAKING, LISTENING }

    private var mode = Mode.IDLE
    private var targetRms = 0f
    private var smoothRms = 0f
    private var phase = 0f

    private val strokeWidthPx = WarmOverlayTheme.dpf(context, 2f)
    private fun dpPx(dp: Float): Float = WarmOverlayTheme.dpf(context, dp)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1_800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { anim ->
            phase = anim.animatedValue as Float
            if (mode == Mode.LISTENING) {
                smoothRms += (targetRms - smoothRms) * 0.22f
            } else {
                smoothRms *= 0.85f
            }
            invalidate()
        }
    }

    fun updateState(newMode: Mode, rms: Int = 0) {
        targetRms = (rms / 1400f).coerceIn(0f, 1f)
        if (mode != newMode) {
            mode = newMode
            if (mode == Mode.IDLE) {
                smoothRms = 0f
                animator.cancel()
            } else if (!animator.isStarted) {
                animator.start()
            }
            invalidate()
        } else if (mode == Mode.IDLE) {
            invalidate()
        }
    }

    fun stopAnimations() {
        animator.cancel()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val baseRadius = (minOf(width, height) / 2f - ringInsetPx).coerceAtLeast(1f)

        when (mode) {
            Mode.IDLE -> {
                ringPaint.color = WarmOverlayTheme.RING_IDLE
                ringPaint.strokeWidth = strokeWidthPx
                ringPaint.alpha = 255
                canvas.drawCircle(cx, cy, baseRadius, ringPaint)
            }
            Mode.SPEAKING -> {
                val wave = (0.5f - 0.5f * cos(phase * 2.0 * PI)).toFloat()
                // Clamp outer halo strictly inside ringInsetPx so small avatar containers never clip to a rectangle
                val maxAllowedGlow = (ringInsetPx * 0.48f).coerceIn(strokeWidthPx, dpPx(6f))
                val glowStroke = (strokeWidthPx * (1.6f + 1.1f * wave)).coerceAtMost(maxAllowedGlow)
                val availRadiusMargin = (ringInsetPx - glowStroke / 2f - strokeWidthPx * 0.5f).coerceAtLeast(0.5f)
                val glowOffset = (availRadiusMargin * (0.28f + 0.52f * wave)).coerceAtMost(availRadiusMargin)
                glowPaint.color = WarmOverlayTheme.RING_SPEAKING
                glowPaint.strokeWidth = glowStroke
                glowPaint.alpha = ((0.14f + 0.24f * wave) * 255).roundToInt()
                canvas.drawCircle(cx, cy, baseRadius + glowOffset, glowPaint)

                ringPaint.color = WarmOverlayTheme.RING_SPEAKING
                ringPaint.strokeWidth = strokeWidthPx * 1.25f
                ringPaint.alpha = ((0.78f + 0.22f * wave) * 255).roundToInt()
                canvas.drawCircle(cx, cy, baseRadius, ringPaint)
            }
            Mode.LISTENING -> {
                val level = smoothRms.coerceIn(0f, 1f)
                val pulse = 0.08f + level * 0.92f
                val rippleStroke = (strokeWidthPx * (1.1f + level * 1.0f)).coerceAtMost(ringInsetPx * 0.45f)
                val maxExpand = (ringInsetPx - rippleStroke / 2f - strokeWidthPx * 0.5f).coerceAtLeast(1f)

                if (pulse > 0.1f) {
                    val rippleRadius = baseRadius + maxExpand * pulse * 0.85f
                    glowPaint.color = WarmOverlayTheme.RING_LISTENING
                    glowPaint.strokeWidth = rippleStroke
                    glowPaint.alpha = ((0.30f * (1f - pulse * 0.55f)) * 255).roundToInt().coerceIn(0, 100)
                    canvas.drawCircle(cx, cy, rippleRadius, glowPaint)
                }

                ringPaint.color = WarmOverlayTheme.RING_LISTENING
                ringPaint.strokeWidth = strokeWidthPx * (1.1f + level * 0.4f)
                ringPaint.alpha = 235
                canvas.drawCircle(cx, cy, baseRadius + (level * strokeWidthPx * 0.8f).coerceAtMost(maxExpand * 0.4f), ringPaint)
            }
        }
    }
}
