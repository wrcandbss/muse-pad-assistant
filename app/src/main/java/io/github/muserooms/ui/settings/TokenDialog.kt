package io.github.muserooms.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import io.github.muserooms.R
import io.github.muserooms.link.PairingControls
import io.github.muserooms.muse.protocol.GadgetStateStore

/** Asks for the SDK token and saves it; one that is refused can be entered again. */
internal class TokenDialog(private val activity: Activity, private val pairing: PairingControls) {
    private var open: AlertDialog? = null

    /** The screen goes: a dialog cannot stay without it. */
    fun dismiss() {
        open?.dismiss()
        open = null
    }

    fun show() {
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val counterText = TextView(activity).apply {
            text = activity.getString(R.string.dialog_token_counter_initial)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF94A3B8.toInt())
        }
        val input = tokenInput(counterText)
        container.addView(counterText)
        container.addView(input)

        open = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
            .setTitle(activity.getString(R.string.dialog_token_title))
            .setView(container)
            .setPositiveButton(activity.getString(R.string.dialog_save)) { _, _ ->
                val res = pairing.setToken(input.text.toString())
                if (res.isFailure) showError(res.exceptionOrNull())
            }
            .setNegativeButton(activity.getString(R.string.dialog_cancel), null)
            .show()
    }

    private fun tokenInput(counterText: TextView) = EditText(activity).apply {
        hint = "mgst_..."
        setText("mgst_")
        setSelection(text.length)
        typeface = Typeface.MONOSPACE
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        // Hidden like a password, and kept out of the keyboard's learning.
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setSingleLine(true)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val str = s?.toString()?.trim() ?: ""
                val ok = GadgetStateStore.isValidSdkToken(str)
                counterText.text = activity.getString(
                    if (ok) R.string.dialog_token_counter_valid else R.string.dialog_token_counter_progress,
                    str.length,
                )
                counterText.setTextColor(if (ok) 0xFF34D399.toInt() else 0xFF94A3B8.toInt())
            }
        })
    }

    private fun showError(failure: Throwable?) {
        val errMsg = when (val ex = failure) {
            is IllegalArgumentException, null -> activity.getString(R.string.dialog_token_error_fallback)
            else -> ex.message ?: activity.getString(R.string.dialog_token_error_fallback)
        }
        open = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
            .setTitle(activity.getString(R.string.dialog_token_error_title))
            .setMessage(errMsg)
            .setPositiveButton(activity.getString(R.string.dialog_retry_input)) { _, _ -> show() }
            .setNegativeButton(activity.getString(R.string.dialog_cancel), null)
            .show()
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()
}
