package io.github.muserooms.ui.settings

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.muserooms.R
import io.github.muserooms.ui.overlay.WarmOverlayTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen warm-ivory PIN keypad overlay styled to match [SettingsScreen] and [CallOverlayWindow].
 */
internal class PinPad(
    private val activity: Activity,
    private val root: FrameLayout,
    private val scope: CoroutineScope,
    private val onTouch: () -> Unit,
    private val onClosed: () -> Unit,
) {
    private fun dp(v: Int): Int = WarmOverlayTheme.dp(activity, v)
    private fun dpf(v: Float): Float = WarmOverlayTheme.dpf(activity, v)

    private var overlay: View? = null
    val isOpen get() = overlay != null
    fun view(): View? = overlay
    var question: Any? = null
        private set
    private var onCancelled: () -> Unit = {}

    fun close(view: View? = overlay, entered: Boolean = false) {
        view ?: return
        root.removeView(view)
        if (overlay === view) {
            overlay = null
            question = null
            val cancel = onCancelled
            onCancelled = {}
            if (!entered) cancel()
        }
        scope.launch { delay(800); if (overlay == null) onClosed() }
    }

    inline fun <reified T : Any> drop(now: T?) {
        if (question is T && question !== now) close()
    }

    fun show(title: String, lead: String, question: Any? = null, onCancel: () -> Unit = {}, onPin: (String) -> String?) {
        close()
        val pin = StringBuilder()
        val scrim = FrameLayout(activity).apply {
            setBackgroundColor(0x882C2824.toInt())
            isClickable = true
        }

        val left = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        fun leftText(value: String, sp: Float, color: Int, medium: Boolean = false, topDp: Int = 0) =
            TextView(activity).apply {
                text = value
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
                setTextColor(color)
                if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setLineSpacing(0f, 1.3f)
            }.also { left.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(topDp) }) }

        leftText(title, 22f, WarmOverlayTheme.TEXT_PRIMARY, medium = true)
        leftText(lead, 14f, WarmOverlayTheme.TEXT_SECONDARY, topDp = 8)
        val dots = leftText("", 22f, WarmOverlayTheme.TEXT_PRIMARY, medium = true, topDp = 24).apply { letterSpacing = 0.35f }
        val message = leftText("", 13f, 0xFFC45249.toInt(), topDp = 10)
        fun showDots() {
            dots.text = if (pin.isEmpty()) "–" else "●".repeat(pin.length)
        }
        showDots()

        val keys = GridLayout(activity).apply { columnCount = 3 }
        val keySize = dp(62)
        fun addKey(text: String, filled: Boolean = false, onTap: () -> Unit) {
            keys.addView(key(text, filled, onTap), GridLayout.LayoutParams().apply {
                width = keySize
                height = keySize
                setMargins(dp(8), dp(6), dp(8), dp(6))
            })
        }
        fun digit(d: Char) {
            if (pin.length < 8) pin.append(d)
            message.text = ""
            showDots()
        }
        ('1'..'9').forEach { d -> addKey(d.toString()) { digit(d) } }
        addKey("⌫") {
            if (pin.isNotEmpty()) pin.setLength(pin.length - 1)
            showDots()
        }
        addKey("0") { digit('0') }
        addKey("OK", filled = true) {
            val entered = pin.toString()
            pin.setLength(0)
            showDots()
            val answer = onPin(entered)
            if (answer == null) close(scrim, entered = true) else message.text = answer
        }

        val columns = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(left, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(24) })
            addView(keys, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }

        val closeBtn = ImageView(activity).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(WarmOverlayTheme.ICON_MUTED)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFE6DFD2.toInt())
            }
            contentDescription = activity.getString(R.string.dialog_cancel)
            setOnClickListener { close(scrim) }
        }

        val card = FrameLayout(activity).apply {
            setPadding(dp(32), dp(28), dp(32), dp(28))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(28f)
                setColor(0xFFF7F4EC.toInt())
                setStroke(dp(1), Color.WHITE)
            }
            elevation = dpf(14f)
            addView(columns, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
            addView(closeBtn, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.TOP or Gravity.END))
        }

        val cardW = dp(680).coerceAtMost(activity.resources.displayMetrics.widthPixels - dp(40))
        scrim.addView(card, FrameLayout.LayoutParams(cardW, WRAP_CONTENT, Gravity.CENTER))
        root.addView(scrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        this.overlay = scrim
        this.question = question
        onCancelled = onCancel
    }

    private fun key(text: String, filled: Boolean, onTap: () -> Unit): TextView = TextView(activity).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (filled) 17f else 21f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(if (filled) Color.WHITE else WarmOverlayTheme.TEXT_PRIMARY)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (filled) {
                setColor(WarmOverlayTheme.BTN_ANSWER_BG)
            } else {
                setColor(0xFFEFEAE0.toInt())
                setStroke(dp(1), 0x1A2C2824)
            }
        }
        setOnClickListener { onTouch(); onTap() }
    }
}
