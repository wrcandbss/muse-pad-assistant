package io.github.muserooms.ui.settings

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.muserooms.ui.SegmentedChoice
import io.github.muserooms.ui.overlay.WarmOverlayTheme
import kotlin.math.roundToInt

/**
 * Sharp, native dp/sp split-pane Settings layout styled in warm ivory ("素笺浅米"):
 * - Left navigation rail with crisp vector icons & solid high-contrast text (zero bitmap scaling/alpha blur).
 * - Right card panel hosting setting rows cleanly separated by hairlines.
 */
internal class SettingsPane(private val context: Context, private val onTouch: () -> Unit) {
    private data class TabEntry(val container: LinearLayout, val icon: ImageView, val title: TextView)

    private fun dp(v: Int): Int = WarmOverlayTheme.dp(context, v)
    private fun dpf(v: Float): Float = WarmOverlayTheme.dpf(context, v)

    val rail = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(24f)
            setColor(CARD_SURFACE)
            setStroke(dp(1), Color.WHITE)
        }
        elevation = dpf(3f)
        setPadding(dp(24), dp(8), dp(24), dp(12))
    }

    private val pages = mutableListOf<LinearLayout>()
    private val tabs = mutableListOf<TabEntry>()
    private var body = LinearLayout(context)

    fun select(index: Int) {
        tabs.forEachIndexed { i, entry ->
            val on = i == index
            entry.container.background = if (on) GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(16f)
                setColor(CARD_SURFACE)
                setStroke(dp(1), Color.WHITE)
            } else null
            entry.container.elevation = if (on) dpf(2f) else 0f
            val fgColor = if (on) WarmOverlayTheme.TEXT_PRIMARY else WarmOverlayTheme.ICON_MUTED
            entry.icon.setColorFilter(fgColor)
            entry.title.setTextColor(fgColor)
            entry.title.typeface = if (on) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
        }
        scroll.removeAllViews()
        scroll.addView(pages[index], FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        scroll.scrollTo(0, 0)
    }

    /** Adds one crisp navigation tab on the left rail and returns its index. */
    fun section(title: String, iconRes: Int): Int {
        val index = pages.size
        body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        pages += body

        val iconView = ImageView(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setColorFilter(WarmOverlayTheme.ICON_MUTED)
        }
        val titleView = TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(WarmOverlayTheme.ICON_MUTED)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val tab = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(14), 0)
            addView(iconView, LinearLayout.LayoutParams(dp(20), dp(20)))
            addView(titleView, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = dp(12) })
            setOnClickListener { onTouch(); select(index) }
        }
        tabs += TabEntry(tab, iconView, titleView)
        rail.addView(tab, LinearLayout.LayoutParams(MATCH_PARENT, dp(50)).apply { if (index > 0) topMargin = dp(6) })
        return index
    }

    fun row(title: String): LinearLayout {
        val isFirst = body.childCount == 0
        val line = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(68)
            setPadding(0, dp(14), 0, dp(14))
            if (!isFirst) {
                background = LayerDrawable(arrayOf(ColorDrawable(0x142C2824))).apply {
                    setLayerHeight(0, dp(1).coerceAtLeast(1))
                }
            }
        }
        val label = TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(WarmOverlayTheme.TEXT_PRIMARY)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            includeFontPadding = false
        }
        line.addView(label, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        body.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return line
    }

    private companion object {
        const val CARD_SURFACE = 0xFFF7F4EC.toInt()
    }
}

internal fun LinearLayout.status(): TextView {
    val title = getChildAt(0) as TextView
    removeViewAt(0)
    val texts = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
    }
    texts.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    val state = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(WarmOverlayTheme.TEXT_SECONDARY)
        gravity = Gravity.START
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    val gap = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 4f, context.resources.displayMetrics).roundToInt()
    texts.addView(state, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
    addView(texts, 0, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    return state
}

internal fun LinearLayout.option(name: String, primary: Boolean = false, action: () -> Unit): TextView {
    val dm = context.resources.displayMetrics
    fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), dm).roundToInt()
    fun dpf(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, dm)

    val button = TextView(context).apply {
        text = name
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(if (primary) Color.WHITE else WarmOverlayTheme.TEXT_PRIMARY)
        setPadding(dp(16), 0, dp(16), 0)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(19f)
            setColor(if (primary) WarmOverlayTheme.BTN_ANSWER_BG else 0xFFE8E1D4.toInt())
            if (!primary) setStroke(dp(1), 0x1F2C2824)
        }
        setOnClickListener { action() }
    }
    addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, dp(38)).apply { marginStart = dp(10) })
    return button
}

internal fun LinearLayout.picker(action: () -> Unit): TextView {
    val dm = context.resources.displayMetrics
    val maxW = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 280f, dm).roundToInt()
    return option("", action = action).apply {
        maxWidth = maxW
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
}

internal fun LinearLayout.choice(names: List<String>, pick: (Int) -> Unit): SegmentedChoice {
    val margin = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 10f, context.resources.displayMetrics).roundToInt()
    return SegmentedChoice(context, names, pick).also {
        addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = margin })
    }
}
