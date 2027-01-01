package io.github.muserooms.input

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.MuseRoomsService

/**
 * Global hardware key interceptor using Android's AccessibilityService.
 * Distinguishes short press (toggle live voice call) from long press (push-to-talk: hold to record,
 * release to send and hear Muse's reply) across all apps.
 */
class KeyInterceptorService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var keyDownActive = false
    private var longPressTriggered = false

    private val longPressRunnable = Runnable {
        if (!keyDownActive) return@Runnable
        longPressTriggered = true
        Log.i(TAG, "Hardware key long-press -> PTT recording")
        MuseRoomsRuntime.promoteKeyHoldToPtt()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        KeyBinding.load(this)
        MuseRoomsService.start(this)
        Log.i(TAG, "KeyInterceptorService connected (bound=${KeyBinding.triggerLabel(this)})")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        cancelPendingHold()
    }

    override fun onDestroy() {
        cancelPendingHold()
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_UNKNOWN && event.scanCode <= 0) return false

        if (KeyBinding.isCapturing) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                KeyBinding.isCapturing = false
                val trigger = KeyBinding.setFromEvent(this, event)
                mainHandler.post { KeyBinding.onCaptured?.invoke(trigger) }
            }
            return true
        }

        if (!KeyBinding.matchesEvent(this, event)) return false

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0 && !keyDownActive) {
                    keyDownActive = true
                    longPressTriggered = false
                    MuseRoomsRuntime.beginKeyHold()
                    mainHandler.postDelayed(longPressRunnable, LONG_PRESS_MS)
                }
                return true
            }
            KeyEvent.ACTION_UP -> {
                if (!keyDownActive) return true
                keyDownActive = false
                mainHandler.removeCallbacks(longPressRunnable)
                if (longPressTriggered) {
                    longPressTriggered = false
                    Log.i(TAG, "Hardware key released -> submit PTT recording")
                    MuseRoomsRuntime.finishPttHold()
                } else {
                    Log.i(TAG, "Hardware key short press")
                    MuseRoomsRuntime.cancelKeyHoldAndShortPress()
                }
                return true
            }
        }
        return true
    }

    private fun cancelPendingHold() {
        mainHandler.removeCallbacks(longPressRunnable)
        if (keyDownActive) {
            keyDownActive = false
            longPressTriggered = false
            MuseRoomsRuntime.cancelKeyHoldOnly()
        }
    }

    private companion object {
        const val TAG = "MuseRoomsKey"
        const val LONG_PRESS_MS = 320L
    }
}
