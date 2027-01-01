package io.github.muserooms.command

import android.content.Context
import io.github.muserooms.R
import io.github.muserooms.muse.protocol.CommandFailure
import io.github.muserooms.service.AppStrings
import org.json.JSONObject

// Only the resumed activity can open Settings. Only the main thread changes the pending command.
internal class CommandPermissions {
    companion object {
        const val REQUIRED = "permission_required"
        const val PENDING = "permission_pending"
        private const val MAX_WAIT_MS = 120_000L

        fun missingAccess() = CommandFailure(REQUIRED, "MuseRooms lacks the Android permission for this. Ask the owner to allow it on the device.")
        fun pendingError() = CommandFailure(PENDING, "A permission request is already waiting for the user. Wait for them to allow it and return to MuseRooms. Do not repeat the command.")
    }

    class Pending(val name: String, val percent: Int?, val ownerKey: String, val started: Long) {
        val brightness get() = name == "display.set_brightness"
        fun expired(now: Long) = now - started >= MAX_WAIT_MS

        fun retry(
            now: Long,
            context: Context? = null,
            execute: (String, JSONObject, String) -> JSONObject,
        ): String {
            if (expired(now)) return AppStrings.get(context, R.string.perm_expired, "Canceled because the time limit expired")
            val params = JSONObject()
            if (brightness) params.put("percent", percent)
            val payload = try {
                execute(name, params, ownerKey)
            } catch (e: CommandFailure) {
                return when (e.code) {
                    REQUIRED -> AppStrings.get(context, R.string.perm_denied, "Canceled because permission was not granted")
                    "unpaired" -> AppStrings.get(context, R.string.perm_unpaired, "Canceled because pairing changed")
                    else -> AppStrings.get(context, R.string.perm_failed, "Could not complete the action. Please try again")
                }
            } catch (_: RuntimeException) {
                return AppStrings.get(context, R.string.perm_failed, "Could not complete the action. Please try again")
            }
            return when (name) {
                "display.set_brightness" -> AppStrings.format(context, R.string.perm_brightness_set, "Screen brightness set to %1\$d%%", percent ?: 0)
                else -> error("Unexpected command: $name")
            }
        }
    }

    var openSettings: ((Pending) -> Boolean)? = null
    @Volatile private var pending: Pending? = null

    fun isPending(name: String, ownerKey: String, now: Long): Boolean =
        pending?.let { it.ownerKey == ownerKey && it.name == name && !it.expired(now) } == true

    fun request(name: String, params: JSONObject, ownerKey: String, now: Long): CommandFailure {
        if (pending?.let { it.ownerKey == ownerKey && !it.expired(now) } == true) return pendingError()
        val percent = if (name == "display.set_brightness") params.getInt("percent") else null
        val command = Pending(name, percent, ownerKey, now)
        val access = if (command.brightness) "Modify system settings" else "Notification access"
        val open = openSettings ?: return CommandFailure("unavailable", "Open MuseRooms on the device and ask again. $access is required.")
        if (!open(command)) return CommandFailure("unavailable", "Could not open Android Settings. $access is required for MuseRooms.")
        pending = command
        return CommandFailure(
            REQUIRED,
            "$access settings opened. Ask the user to allow MuseRooms and return within two minutes. The device will retry once. Do not repeat the command.",
        )
    }

    fun takeOnReturn(): Pending? = pending.also { pending = null }
}
