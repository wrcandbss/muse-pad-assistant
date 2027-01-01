package io.github.muserooms.ui.status

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import io.github.muserooms.ui.overlay.WarmOverlayTheme

/** Bottom status pill styled in native dp/sp for crisp readability on the warm-ivory settings screen. */
internal class ResultBanner(private val context: Context) {
    val layer = FrameLayout(context)
    private var shown: TextView? = null

    private fun dp(v: Int): Int = WarmOverlayTheme.dp(context, v)
    private fun dpf(v: Float): Float = WarmOverlayTheme.dpf(context, v)

    fun show(message: String) {
        shown?.let { layer.removeView(it) }
        val banner = TextView(context).apply {
            text = message
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(20f)
                setColor(0xE82C2824.toInt())
            }
            elevation = dpf(6f)
            setPadding(dp(20), dp(10), dp(20), dp(10))
            maxWidth = context.resources.displayMetrics.widthPixels - dp(64)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        shown = banner
        val layout = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(24)
        }
        layer.addView(banner, layout)
        banner.postDelayed({
            if (shown === banner) {
                layer.removeView(banner)
                shown = null
            }
        }, 4_500L)
    }
}
