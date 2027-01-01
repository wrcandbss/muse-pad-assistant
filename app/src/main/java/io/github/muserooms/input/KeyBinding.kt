package io.github.muserooms.input

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class OverlayDock(val prefValue: String, val label: String) {
    LEFT("left", "左"),
    CENTER("center", "中"),
    RIGHT("right", "右");

    companion object {
        fun fromPref(value: String?): OverlayDock = entries.firstOrNull { it.prefValue == value } ?: CENTER
    }
}

/** Represents the bound global hardware trigger by Android keyCode, Linux scanCode fallback, or unbound. */
internal data class KeyTrigger(
    val keyCode: Int = KeyEvent.KEYCODE_F11,
    val scanCode: Int = 0,
) {
    val isBound: Boolean get() = keyCode != KeyEvent.KEYCODE_UNKNOWN || scanCode > 0

    fun matches(event: KeyEvent): Boolean {
        if (!isBound) return false
        if (keyCode != KeyEvent.KEYCODE_UNKNOWN) return event.keyCode == keyCode
        return event.scanCode == scanCode
    }

    fun label(): String = when {
        keyCode != KeyEvent.KEYCODE_UNKNOWN -> {
            val raw = KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")
            "$raw (#$keyCode)"
        }
        scanCode > 0 -> "ScanCode #$scanCode"
        else -> "未绑定（仅触控调试触发）"
    }

    companion object {
        val DEFAULT = KeyTrigger(keyCode = KeyEvent.KEYCODE_F11, scanCode = 0)
        val NONE = KeyTrigger(keyCode = KeyEvent.KEYCODE_UNKNOWN, scanCode = 0)
    }
}

/** Configuration and live status for global physical key shortcuts, overlay dock, and system permissions. */
internal object KeyBinding {
    private const val PREFS = "key_binding"
    private const val KEY_CODE = "keycode"
    private const val SCAN_CODE = "scancode"
    private const val KEY_DOCK = "overlay_dock"
    const val DEFAULT_KEY_CODE = KeyEvent.KEYCODE_F11

    private val _trigger = MutableStateFlow(KeyTrigger.DEFAULT)
    val trigger: StateFlow<KeyTrigger> = _trigger.asStateFlow()

    private val _overlayDock = MutableStateFlow(OverlayDock.CENTER)
    val overlayDock: StateFlow<OverlayDock> = _overlayDock.asStateFlow()

    @Volatile var isCapturing = false
    @Volatile var onCaptured: ((KeyTrigger) -> Unit)? = null

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val keyCode = prefs.getInt(KEY_CODE, DEFAULT_KEY_CODE)
        val scanCode = prefs.getInt(SCAN_CODE, 0)
        _trigger.value = KeyTrigger(keyCode, scanCode)
        _overlayDock.value = OverlayDock.fromPref(prefs.getString(KEY_DOCK, OverlayDock.CENTER.prefValue))
    }

    fun setFromEvent(context: Context, event: KeyEvent): KeyTrigger {
        val t = if (event.keyCode != KeyEvent.KEYCODE_UNKNOWN) {
            KeyTrigger(keyCode = event.keyCode, scanCode = 0)
        } else {
            KeyTrigger(keyCode = KeyEvent.KEYCODE_UNKNOWN, scanCode = event.scanCode)
        }
        saveTrigger(context, t)
        return t
    }

    fun clearTrigger(context: Context) = saveTrigger(context, KeyTrigger.NONE)

    fun resetDefault(context: Context) = saveTrigger(context, KeyTrigger.DEFAULT)

    private fun saveTrigger(context: Context, t: KeyTrigger) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_CODE, t.keyCode)
            .putInt(SCAN_CODE, t.scanCode)
            .apply()
        _trigger.value = t
    }

    fun currentTrigger(context: Context): KeyTrigger {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = KeyTrigger(prefs.getInt(KEY_CODE, DEFAULT_KEY_CODE), prefs.getInt(SCAN_CODE, 0))
        if (_trigger.value != stored) _trigger.value = stored
        return stored
    }

    fun matchesEvent(context: Context, event: KeyEvent): Boolean = currentTrigger(context).matches(event)

    fun triggerLabel(context: Context): String = currentTrigger(context).label()

    fun setOverlayDock(context: Context, dock: OverlayDock) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_DOCK, dock.prefValue).apply()
        _overlayDock.value = dock
    }

    fun overlayDock(context: Context): OverlayDock {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = OverlayDock.fromPref(prefs.getString(KEY_DOCK, OverlayDock.CENTER.prefValue))
        if (_overlayDock.value != stored) _overlayDock.value = stored
        return stored
    }

    fun componentName(context: Context): String =
        ComponentName(context, KeyInterceptorService::class.java).flattenToString()

    fun isAccessibilityEnabled(context: Context): Boolean {
        val am = context.getSystemService(AccessibilityManager::class.java)
        val targetId = componentName(context)
        val enabledByAm = am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?.any { it.id == targetId || it.resolveInfo?.serviceInfo?.name == KeyInterceptorService::class.java.name } == true
        if (enabledByAm) return true
        val setting = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return setting.split(':').any { it == targetId || it.endsWith("/${KeyInterceptorService::class.java.name}") }
    }

    fun isOverlayAllowed(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun hasMicPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun isBatteryIgnored(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
}
