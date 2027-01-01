package io.github.muserooms.ui.mark

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import io.github.muserooms.R
import io.github.muserooms.ui.MUSE_BLUE

/** The light end of the working sweep on the mark. */
internal const val MARK_GLOW = 0xFF9BE3FF.toInt()
internal const val MARK_GREY = 0xFF8E949C.toInt()
internal const val MARK_GREY_GLOW = 0xFFF2F4F7.toInt()

/** Band centre (x, in the 44 px box) where it has not yet touched the mark and where it has left it. */
private const val SWEEP_FROM = -60f
private const val SWEEP_TO = 104f
/** Frames per sweep: enough for every display frame of the slower sweep (2.6 s at 60 Hz). */
private const val SWEEP_FRAMES = 156

/** Draws Muse's mark: in one colour, struck through, filled up to a level, or with a band of light crossing it. */
internal class MarkArt(private val context: Context) {
    /** The mark's own shape (ic_wave, whatever art the build carries) as a 44 px mask. */
    private val mask: Bitmap by lazy {
        Bitmap.createBitmap(44, 44, Bitmap.Config.ARGB_8888).also { m ->
            context.getDrawable(R.drawable.ic_wave)!!.mutate().apply {
                setTint(Color.WHITE)
                setBounds(0, 0, 44, 44)
                draw(Canvas(m))
            }
        }
    }
    private val haloOffset = IntArray(2)
    private val halo: Bitmap by lazy {
        val blur = Paint().apply { maskFilter = BlurMaskFilter(4f, BlurMaskFilter.Blur.NORMAL) }
        mask.extractAlpha(blur, haloOffset)
    }
    private val filled by lazy { Bitmap.createBitmap(44, 44, Bitmap.Config.ARGB_8888) }
    private val levelFrame by lazy { frame() }

    /**
     * The sweep drawn once into [SWEEP_FRAMES] frames per colour: the animation only picks a
     * frame. Drawing each frame afresh made new shaders and paints 60 times a second, and the
     * garbage collector's pauses showed as stutter on this 1 GB device.
     */
    private val sweeps = HashMap<Int, Array<Bitmap>>()

    /** The mark in one colour, 56 px with room around it; the soft [shadow] lets it read on light rooms. */
    fun plain(color: Int, shadow: Boolean): Bitmap = frame().also {
        draw(it, shadow, LinearGradient(0f, 0f, 0f, 44f, color, color, Shader.TileMode.CLAMP))
    }

    /** A muted mark: a diagonal stroke across it, cut clear of the mark so it reads. */
    fun struck(color: Int): Bitmap = plain(color, true).also { out ->
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 9f
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        c.drawLine(12f, 10f, 46f, 46f, p)
        p.xfermode = null
        p.strokeWidth = 4.5f
        p.color = color
        p.setShadowLayer(3f, 0f, 1f, 0x73000000)
        c.drawLine(12f, 10f, 46f, 46f, p)
    }

    /** The light colour fills the mark from the bottom up to [level], its edge rippling a little with the time [ms]. Always the same picture, drawn anew. */
    fun level(level: Float, ms: Long): Bitmap {
        val wave = (0.04 * kotlin.math.sin(ms / 1000.0 * 8.0)).toFloat()
        val edge = 5f
        // At silence the edge sits just below the mark, so it shows plain blue.
        val top = (54f * (1f - (level + if (level > 0.05f) wave else 0f)) - edge).coerceIn(-edge, 44f + edge)
        draw(levelFrame, true, LinearGradient(0f, top - edge, 0f, top + edge, MUSE_BLUE, MARK_GLOW, Shader.TileMode.CLAMP))
        return levelFrame
    }

    fun sweep(base: Int, glow: Int): Array<Bitmap> = sweeps.getOrPut(base) {
        Array(SWEEP_FRAMES) { i -> frame().also { drawSweep(it, i / SWEEP_FRAMES.toFloat(), base, glow) } }
    }

    private fun frame(): Bitmap = Bitmap.createBitmap(56, 56, Bitmap.Config.ARGB_8888)

    /** Draws the mark's shape filled by [fill] (in its 44 px box) into a 56 px frame. */
    private fun draw(out: Bitmap, shadow: Boolean, fill: Shader) {
        out.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(out)
        if (shadow) {
            // The halo first: reading it sets its offset.
            val under = halo
            canvas.drawBitmap(under, 6f + haloOffset[0], 7f + haloOffset[1], Paint().apply { color = 0x73000000 })
        }
        filled.eraseColor(Color.TRANSPARENT)
        val fc = Canvas(filled)
        fc.drawBitmap(mask, 0f, 0f, null)
        fc.drawRect(0f, 0f, 44f, 44f, Paint().apply {
            shader = fill
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        })
        canvas.drawBitmap(filled, 6f, 6f, null)
    }

    /** One frame of the sweep: a light band crosses the mark left to right, [t] from 0 to 1. */
    private fun drawSweep(out: Bitmap, t: Float, base: Int, glow: Int) {
        // The band is diagonal and 28 px wide: it starts wholly before the mark's top-left corner and
        // ends wholly past its bottom-right one, so the loop's last and first frames are the plain
        // mark and the restart does not show.
        val cx = SWEEP_FROM + t * (SWEEP_TO - SWEEP_FROM)
        draw(out, true, LinearGradient(cx - 14f, 6f, cx + 14f, 38f,
            intArrayOf(base, glow, base), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP))
    }
}
