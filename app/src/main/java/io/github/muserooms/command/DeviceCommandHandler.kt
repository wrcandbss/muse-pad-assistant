package io.github.muserooms.command

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import io.github.muserooms.BuildConfig
import io.github.muserooms.muse.protocol.CommandFailure
import io.github.muserooms.muse.protocol.GadgetStateStore
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.MuseRoomsUiState
import io.github.muserooms.talk.sanitizeDisplayText
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/** Whether the saved pairing is still [owner]'s: a command from an earlier owner must not run. */
internal fun GadgetStateStore.matchesPairing(owner: String): Boolean = loadPairing()?.pairingId == owner

internal class DeviceCommandHandler(
    private val _state: MutableStateFlow<MuseRoomsUiState>,
    private val store: () -> GadgetStateStore?,
    private val appContext: () -> Context?,
    private val closeSoundPlayer: () -> Unit,
    private val savePinned: (ownerKey: String, text: String) -> Unit = { _, _ -> },
) {
    internal fun executeDeviceCommand(
        name: String,
        params: JSONObject,
        ownerKey: String? = null,
        /** A quick action the device runs itself: not Muse's copy of it, so never skipped as one. */
        quick: Boolean = false,
    ): JSONObject {
        return when (name) {
            "audio.set_volume", "display.set_brightness" -> {
                val value = (params.opt("percent") as? Number)?.toDouble()
                if (value == null || value !in 0.0..100.0 || value % 1.0 != 0.0) {
                    throw CommandFailure("invalid_params", "percent must be an integer from 0 to 100")
                }
                if (ownerKey == null || store()?.matchesPairing(ownerKey) != true) {
                    throw CommandFailure("unpaired", "This Muse is not paired with the device")
                }
                val ctx = appContext() ?: throw CommandFailure("unavailable", "The device is not ready yet. Try again shortly.")
                val payload = JSONObject()
                if (name == "audio.set_volume") {
                    val audio = ctx.getSystemService(AudioManager::class.java)
                        ?: throw CommandFailure("unavailable", "The device's audio service is not ready. Try again shortly.")
                    if (audio.isVolumeFixed) throw CommandFailure("unsupported", "volume is fixed")
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val target = MuseRoomsRuntime.levelForPercent(value.toInt(), max)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                    val actual = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    if (actual == 0) closeSoundPlayer()
                    payload.put("percent", (actual * 100.0 / max).roundToInt())
                        .put("level", actual).put("max_level", max)
                } else {
                    if (!Settings.System.canWrite(ctx)) {
                        throw CommandPermissions.missingAccess()
                    }
                    val resolver = ctx.contentResolver
                    val level = MuseRoomsRuntime.levelForPercent(value.toInt(), 255).coerceAtLeast(1)
                    if (!Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, level) ||
                        !Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    ) throw CommandFailure("failed", "could not set manual brightness")
                    payload.put("percent", value.toInt()).put("level", level)
                }
                payload
            }
            "muserooms.health" -> {
                val rt = Runtime.getRuntime()
                val s = _state.value
                JSONObject()
                    .put("sdk_version", BuildConfig.MUSE_GADGET_SDK_VERSION)
                    .put("uptime_seconds", SystemClock.elapsedRealtime() / 1000L)
                    .put("jvm_used_mb", (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024))
                    .put("wake_listening_active", false)
                    .put("hardware_mic_muted", false)
            }
            "display.card" -> {
                val st = store()
                if (ownerKey != null && st != null && !st.matchesPairing(ownerKey)) {
                    throw CommandFailure("unpaired", "This Muse is not paired with the device")
                }
                val text = sanitizeDisplayText(params.optString("text", "")).trim().take(200)
                var accepted = true
                _state.update { prev ->
                    val ownerValid = ownerKey == null ||
                        ((st == null || st.matchesPairing(ownerKey)) &&
                            (prev.pairedOwnerKey == ownerKey || (st == null && prev.pairedOwnerKey.isEmpty())))
                    if (!ownerValid) {
                        accepted = false
                        prev
                    } else {
                        prev.copy(pinnedNotice = text)
                    }
                }
                if (accepted) savePinned(_state.value.pairedOwnerKey, text)
                if (!accepted) {
                    throw CommandFailure("unpaired", "This Muse is not paired with the device")
                } else {
                    JSONObject().put("pinned", text)
                }
            }
            else -> throw CommandFailure("unsupported", "unknown command: $name")
        }
    }
}
