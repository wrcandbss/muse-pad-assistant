package io.github.muserooms.ui.settings

import android.app.Activity
import io.github.muserooms.R
import io.github.muserooms.service.MuseRoomsUiState
import io.github.muserooms.service.OwnerPin

/** Whether the person at the screen is the owner: asks on [pad] for the [pin] when nothing else tells. [onPinSet]: a new one was saved. */
internal class OwnerGate(
    private val activity: Activity, private val pin: OwnerPin, private val pad: PinPad,
    private val state: () -> MuseRoomsUiState, private val onPinSet: () -> Unit,
) {
    /** True while the settings the owner opened are on screen. */
    var unlocked = false

    /**
     * Runs [action] when the person at the screen is taken to be the owner: the settings are open
     * already, the device set for the phone switch is connected, or the PIN is entered. With no PIN
     * set it runs at once (the settings then ask for one). Returns true when [action] ran now.
     */
    fun withOwner(question: Any? = null, onCancel: () -> Unit = {}, action: () -> Unit): Boolean {
        if (trusted()) {
            action()
            return true
        }
        pad.show(activity.getString(R.string.dialog_pin_title), activity.getString(R.string.dialog_pin_lead), question, onCancel) { entered ->
            when (val res = pin.check(entered)) {
                OwnerPin.Result.Ok -> { action(); null }
                OwnerPin.Result.Wrong -> activity.getString(R.string.dialog_pin_wrong)
                is OwnerPin.Result.Wait -> {
                    val seconds = ((res.ms + 999) / 1000).toInt()
                    activity.resources.getQuantityString(R.plurals.dialog_pin_wait, seconds, seconds)
                }
            }
        }
        return false
    }

    /** Asks for a new PIN twice and saves it. */
    fun setNewPin(onSet: () -> Unit = {}) {
        pad.show(activity.getString(R.string.dialog_pin_new_title), activity.getString(R.string.dialog_pin_new_lead)) { first ->
            if (!OwnerPin.isValid(first)) return@show activity.getString(R.string.dialog_pin_length)
            pad.show(activity.getString(R.string.dialog_pin_new_title), activity.getString(R.string.dialog_pin_again_lead)) { second ->
                if (second != first) return@show activity.getString(R.string.dialog_pin_mismatch)
                pin.set(first)
                onPinSet()
                onSet()
                null
            }
            null
        }
    }

    /** Whether "yes" needs no PIN now: as [withOwner] lets it through without the pad. */
    fun trusted(): Boolean = ownerTrusted(unlocked, state()) { pin.isSet }
}

/** The settings are open, or there is no PIN to ask for. */
internal fun ownerTrusted(unlocked: Boolean, st: MuseRoomsUiState, pinSet: () -> Boolean): Boolean =
    unlocked || !pinSet()
