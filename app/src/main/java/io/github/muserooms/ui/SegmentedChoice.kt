package io.github.muserooms.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import io.github.muserooms.ui.overlay.WarmOverlayTheme
import kotlin.math.roundToInt

/** Sharp native-dp segmented control styled in the warm-ivory ("素笺浅米") palette. */
internal class SegmentedChoice(context: Context, names: List<String>, onPick: (Int) -> Unit) : LinearLayout(context) {
    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).roundToInt()

    private fun dpf(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.resources.displayMetrics)

    private var chosen = -1
    private val inset = dp(3)
    private val pillHeight = dp(38)
    private val segments = names.mapIndexed { index, name ->
        TextView(context).apply {
            text = name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(WarmOverlayTheme.TEXT_SECONDARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            minWidth = dp(58)
            setPadding(dp(16), 0, dp(16), 0)
            setOnClickListener { onPick(index) }
        }
    }

    init {
        orientation = HORIZONTAL
        background = pill(TRACK_BG, pillHeight / 2f).apply { setStroke(dp(1), TRACK_STROKE) }
        setPadding(inset, inset, inset, inset)
        segments.forEach { addView(it, LayoutParams(WRAP_CONTENT, pillHeight - 2 * inset)) }
    }

    fun choose(index: Int) {
        if (index == chosen) return
        chosen = index
        segments.forEachIndexed { i, segment ->
            val on = i == index
            segment.isSelected = on
            segment.setTextColor(if (on) WarmOverlayTheme.TEXT_PRIMARY else WarmOverlayTheme.TEXT_SECONDARY)
            segment.background = if (on) pill(Color.WHITE, (pillHeight / 2f - inset)) else null
            segment.elevation = if (on) dpf(2f) else 0f
        }
    }

    private fun pill(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

    companion object {
        private const val TRACK_BG = 0xFFE6DFD2.toInt()
        private const val TRACK_STROKE = 0x222C2824
    }
}
