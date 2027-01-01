package io.github.muserooms.service

import android.content.Context
import android.provider.Settings
import io.github.muserooms.input.KeyBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Uses Magisk `su` (when granted) to enable Accessibility, Overlay, Mic, and battery exemption cleanly. */
internal object RootHelper {
    data class GrantResult(val ok: Boolean, val detail: String)

    fun isRootAvailable(): Boolean = try {
        val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor() == 0 && out.contains("uid=0")
    } catch (_: Exception) {
        false
    }

    suspend fun grantAllPermissions(context: Context): GrantResult = withContext(Dispatchers.IO) {
        val pkg = context.packageName
        val serviceId = KeyBinding.componentName(context)
        val currentAcc = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val mergedAcc = (currentAcc.split(':').filter { it.isNotBlank() && it != serviceId } + serviceId).joinToString(":")
        val script = """
            appops set $pkg SYSTEM_ALERT_WINDOW allow
            pm grant $pkg android.permission.RECORD_AUDIO
            dumpsys deviceidle whitelist +$pkg
            settings put secure enabled_accessibility_services '$mergedAcc'
            settings put secure accessibility_enabled 1
        """.trimIndent()
        try {
            val p = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            val code = p.waitFor()
            if (code == 0) GrantResult(true, "Root authorization succeeded")
            else GrantResult(false, "su exited with $code: ${out.take(120)}")
        } catch (e: Exception) {
            GrantResult(false, e.message ?: "su not available")
        }
    }
}
