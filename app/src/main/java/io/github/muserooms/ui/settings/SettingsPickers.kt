package io.github.muserooms.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.provider.Settings
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import io.github.muserooms.R
import io.github.muserooms.muse.protocol.CommandFailure
import io.github.muserooms.service.ScreenControls
import io.github.muserooms.talk.ChatAction
import io.github.muserooms.talk.ChatTargets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Dialog pickers opened from Settings (chat destination & new side chat creation). */
internal class SettingsPickers(private val activity: Activity, private val scope: CoroutineScope, private val app: ScreenControls) {
    private var open: AlertDialog? = null
    val isShowing get() = open?.isShowing == true

    fun dismiss() {
        open?.dismiss()
    }

    private fun AlertDialog.Builder.showPicker() {
        open = show().apply {
            getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(0xFF5F8E65.toInt())
            getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(0xFF7A7368.toInt())
            getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(0xFF2C2824.toInt())
            setOnDismissListener { if (open === it) open = null }
        }
    }

    /** Chats deleted in Muse go off the list; the row in the settings follows by itself, the open list is made again. */
    fun dropGoneChats(list: AlertDialog? = null, listed: ChatTargets? = null) {
        scope.launch {
            app.talk.dropGoneChats()
            if (list == null || open !== list || app.state.value.chats == listed) return@launch
            list.dismiss()
            showChat()
        }
    }

    fun showChat() {
        val state = app.state.value
        val chats = state.chats ?: return
        val keys = listOf(ChatTargets.MAIN) + chats.threads.keys
        val mainLabel = activity.getString(R.string.chat_main)
        val labels = (listOf(mainLabel) + chats.threads.keys.map {
            if (it == mainLabel) "$it (${activity.getString(R.string.chat_side_label)})" else it
        }).toTypedArray()
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
            .setTitle(activity.getString(R.string.dialog_chat_picker_title))
            .setSingleChoiceItems(labels, keys.indexOf(chats.selected)) { dialog, index ->
                dialog.dismiss()
                applyChat(state.pairedOwnerKey, keys[index])
            }
            .setNeutralButton(activity.getString(R.string.dialog_chat_new_button)) { _, _ -> showNewChat(state.pairedOwnerKey) }
            .setNegativeButton(activity.getString(R.string.dialog_cancel), null)
            .showPicker()
        dropGoneChats(open, chats)
    }

    private fun showNewChat(owner: String) {
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.dialog_new_chat_hint)
            setSingleLine()
        }
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
            .setTitle(activity.getString(R.string.dialog_new_chat_title))
            .setMessage(activity.getString(R.string.dialog_new_chat_message, activity.getString(R.string.chat_first_message)))
            .setView(FrameLayout(activity).apply {
                setPadding(24, 8, 24, 0)
                addView(input, MATCH_PARENT, WRAP_CONTENT)
            })
            .setPositiveButton(activity.getString(R.string.dialog_new_chat_confirm)) { _, _ -> applyChat(owner, input.text.toString(), ChatAction.CREATE_AND_SELECT) }
            .setNegativeButton(activity.getString(R.string.dialog_cancel), null)
            .showPicker()
    }

    private fun applyChat(owner: String, name: String, action: ChatAction = ChatAction.SELECT) {
        scope.launch {
            try {
                app.talk.changeChat(owner, name, action)
            } catch (e: CommandFailure) {
                Toast.makeText(activity, e.message, Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** [text] on a button that opens a list. */
internal fun Context.dropdown(text: String): String = getString(R.string.dropdown_label, text)
