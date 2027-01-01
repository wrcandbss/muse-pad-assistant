package io.github.muserooms.ui.setup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.muserooms.R
import io.github.muserooms.link.PairingControls
import io.github.muserooms.service.MuseRoomsUiState
import io.github.muserooms.ui.StillPicture
import io.github.muserooms.ui.overlay.WarmOverlayTheme
import kotlinx.coroutines.flow.StateFlow

/** What the setup needs of the screen it covers. */
internal interface SetupHost {
    val pinIsSet: Boolean
    fun touched()
    fun enterToken()
    fun setNewPin(onSet: () -> Unit)
}

/**
 * Setup in four screens: SDK token, pairing, passcode, and done.
 * Rendered natively at device dp/sp in the warm-ivory ("素笺浅米") card theme.
 */
internal class SetupScreen(
    private val context: Context,
    private val still: StillPicture,
    private val host: SetupHost,
    private val state: StateFlow<MuseRoomsUiState>,
    private val pairing: PairingControls,
) {
    private val progress = SetupProgress(context, pairing)

    private fun dp(v: Int): Int = WarmOverlayTheme.dp(context, v)
    private fun dpf(v: Float): Float = WarmOverlayTheme.dpf(context, v)

    private val bar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val closeButton = ImageView(context).apply {
        setImageResource(R.drawable.ic_close)
        setColorFilter(WarmOverlayTheme.ICON_MUTED)
        setPadding(dp(9), dp(9), dp(9), dp(9))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xFFE6DFD2.toInt())
            setStroke(dp(1), 0x80FFFFFF.toInt())
        }
        contentDescription = context.getString(R.string.cd_back_to_standby)
        setOnClickListener {
            if (progress.forUpdate) progress.finish() else pairing.openSetupStep(null)
        }
    }

    private val header = text(13f, WarmOverlayTheme.TEXT_SECONDARY, medium = true)
    private val title = text(24f, WarmOverlayTheme.TEXT_PRIMARY, medium = true)
    private val status = text(15f, 0xFF4F4942.toInt())
    private val helpTitle = text(13f, WarmOverlayTheme.ICON_MUTED, medium = true)
    private val help = text(14f, WarmOverlayTheme.TEXT_SECONDARY)

    private val secondaryButton = buttonView(primary = false)
    private val primaryButton = buttonView(primary = true)

    private var lastRawBitmap: Bitmap? = null
    private var circularAvatar: Bitmap? = null

    private val avatarImage = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
        }
        clipToOutline = true
    }
    private val avatarFrame = FrameLayout(context).apply {
        visibility = View.GONE
        val whiteBorder = dp(4)
        val innerWhite = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            setPadding(whiteBorder, whiteBorder, whiteBorder, whiteBorder)
            addView(avatarImage, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
            setStroke(dp(2), WarmOverlayTheme.RING_IDLE)
        }
        setPadding(dp(4), dp(4), dp(4), dp(4))
        addView(innerWhite, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    val view: FrameLayout = FrameLayout(context).apply {
        visibility = View.GONE
        setBackgroundColor(0xFFEAE4D8.toInt())
        isClickable = true
    }

    init {
        repeat(SETUP_STEPS) { i ->
            bar.addView(View(context), LinearLayout.LayoutParams(dp(56), dp(6)).apply {
                if (i > 0) marginStart = dp(8)
            })
        }

        val topRow = FrameLayout(context).apply {
            addView(bar, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL))
            addView(closeButton, FrameLayout.LayoutParams(dp(38), dp(38), Gravity.END or Gravity.CENTER_VERTICAL))
        }

        val helpBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(16f)
                setColor(0xFFEFEAE0.toInt())
            }
            addView(helpTitle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(help, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        }

        val leftCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
            addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
            addView(helpBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(18) })
        }

        val middleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(leftCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(avatarFrame, LinearLayout.LayoutParams(dp(148), dp(148)).apply { marginStart = dp(28) })
        }

        val bodyScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(middleRow, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(secondaryButton, LinearLayout.LayoutParams(WRAP_CONTENT, dp(44)).apply { marginEnd = dp(12) })
            addView(primaryButton, LinearLayout.LayoutParams(WRAP_CONTENT, dp(44)))
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), dp(28), dp(32), dp(28))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(28f)
                setColor(0xFFF7F4EC.toInt())
                setStroke(dp(1), Color.WHITE)
            }
            elevation = dpf(8f)
            addView(topRow, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
            addView(bodyScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(18)
                bottomMargin = dp(18)
            })
            addView(actionsRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        val cardMaxW = dp(760).coerceAtMost(context.resources.displayMetrics.widthPixels - dp(48))
        val cardMaxH = dp(480).coerceAtMost(context.resources.displayMetrics.heightPixels - dp(48))
        view.addView(card, FrameLayout.LayoutParams(cardMaxW, cardMaxH, Gravity.CENTER))
    }

    fun offerNew(st: MuseRoomsUiState) = progress.offerNew(st)

    fun render(st: MuseRoomsUiState) {
        val step = st.effectiveSetupStep
        closeButton.visibility = if (st.hasSdkToken && st.isPaired) View.VISIBLE else View.GONE
        if (step > SETUP_STEPS) still.follow(st.avatarAssets)
        renderAvatar(still.bitmap?.takeIf { step > SETUP_STEPS })
        for (i in 0 until bar.childCount) {
            bar.getChildAt(i).background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(3f)
                setColor(if (i < step) WarmOverlayTheme.BTN_ANSWER_BG else 0xFFDDD6C7.toInt())
            }
        }
        header.text = when {
            step > SETUP_STEPS -> context.getString(R.string.setup_done_header)
            progress.forUpdate -> context.getString(R.string.setup_new_header)
            else -> context.getString(R.string.setup_step_of, step, SETUP_STEPS)
        }
        when (step) {
            1 -> renderToken(st)
            2 -> renderPairing(st)
            3 -> renderPin()
            else -> renderDone(st)
        }
    }

    private fun renderAvatar(picture: Bitmap?) {
        if (picture == null) {
            avatarFrame.visibility = View.GONE
            return
        }
        if (picture !== lastRawBitmap) {
            lastRawBitmap = picture
            circularAvatar = WarmOverlayTheme.cropCircleBitmap(picture)
            avatarImage.setImageBitmap(circularAvatar)
        }
        avatarFrame.visibility = View.VISIBLE
    }

    private fun renderToken(st: MuseRoomsUiState) {
        title.text = context.getString(R.string.setup_token_title)
        if (st.hasSdkToken) {
            status.text = context.getString(R.string.setup_token_done, st.sdkTokenMasked)
            primary(R.string.setup_next) { pairing.openSetupStep(2) }
            secondary(R.string.setup_token_again) { host.enterToken() }
        } else {
            status.text = context.getString(R.string.setup_token_lead)
            primary(R.string.setup_token_enter) { host.enterToken() }
            noSecondary()
        }
        helpTitle.text = context.getString(R.string.setup_token_help_title)
        help.text = context.getString(R.string.setup_token_help)
    }

    private fun renderPairing(st: MuseRoomsUiState) {
        title.text = context.getString(R.string.setup_pair_title)
        if (st.pairingWindowOpen) {
            status.text = context.getString(R.string.setup_pair_open, st.pairingRemainingSec / 60, st.pairingRemainingSec % 60) +
                st.pairingStatusText.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()
            primary(R.string.setup_pair_stop, filled = false) { pairing.stop() }
        } else {
            status.text = st.pairingStatusText.ifEmpty {
                context.getText(if (st.needsPairingRepair) R.string.setup_pair_repair else R.string.setup_pair_lead)
            }
            primary(R.string.setup_pair_start) { pairing.start(force = st.isPaired) }
        }
        secondary(R.string.setup_back) {
            pairing.stop()
            pairing.openSetupStep(1)
        }
        helpTitle.text = context.getString(R.string.setup_pair_help_title)
        help.text = context.getString(R.string.setup_pair_help, st.bleName)
    }

    private fun renderPin() {
        title.text = context.getString(R.string.setup_pin_title)
        if (host.pinIsSet) {
            status.text = context.getString(R.string.setup_pin_done)
            primary(R.string.setup_next) { pairing.openSetupStep(4) }
            secondary(R.string.setup_pin_again) { host.setNewPin { render(state.value) } }
        } else {
            status.text = context.getString(R.string.setup_pin_lead)
            primary(R.string.setup_pin_set) { host.setNewPin { pairing.openSetupStep(4) } }
            secondary(R.string.setup_later) { pairing.openSetupStep(4) }
        }
        helpTitle.text = context.getString(R.string.setup_pin_help_title)
        help.text = context.getString(R.string.setup_pin_help)
    }

    private fun renderDone(st: MuseRoomsUiState) {
        title.text = if (progress.forUpdate) context.getString(R.string.setup_done_update_title)
            else context.getString(R.string.setup_done_title, st.museName)
        status.text = context.getString(R.string.setup_done_lead)
        primary(R.string.setup_done_start) { progress.finish() }
        noSecondary()
        helpTitle.text = context.getString(R.string.setup_done_help_title)
        help.text = context.getText(R.string.setup_done_help)
    }

    private fun primary(text: Int, filled: Boolean = true, action: () -> Unit) = primaryButton.apply {
        this.text = context.getString(text)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(22f)
            if (filled) {
                setColor(WarmOverlayTheme.BTN_ANSWER_BG)
            } else {
                setColor(0xFFEFEAE0.toInt())
                setStroke(dp(1), 0x33C45249)
            }
        }
        setTextColor(if (filled) Color.WHITE else 0xFFC45249.toInt())
        setOnClickListener { host.touched(); action() }
    }

    private fun secondary(text: Int, action: () -> Unit) = secondaryButton.apply {
        visibility = View.VISIBLE
        this.text = context.getString(text)
        setOnClickListener { host.touched(); action() }
    }

    private fun noSecondary() {
        secondaryButton.visibility = View.GONE
    }

    private fun buttonView(primary: Boolean) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        includeFontPadding = false
        setPadding(dp(22), 0, dp(22), 0)
        if (!primary) {
            setTextColor(WarmOverlayTheme.TEXT_PRIMARY)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(22f)
                setColor(0xFFE8E1D4.toInt())
                setStroke(dp(1), 0x1F2C2824)
            }
        }
    }

    private fun text(sp: Float, color: Int, medium: Boolean = false) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.START or Gravity.TOP
        setLineSpacing(0f, 1.4f)
    }
}
