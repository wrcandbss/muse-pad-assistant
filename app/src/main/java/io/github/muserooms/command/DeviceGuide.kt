package io.github.muserooms.command

import io.github.muserooms.BuildConfig
import io.github.muserooms.muse.protocol.DeviceDescription
import io.github.muserooms.muse.protocol.MuseApi

/** What Muse is told about this device when it connects. */
internal object DeviceGuide {
    /** [firstMessage]: what a new side chat begins with, in the language of the screen. */
    fun description(nodeId: String, firstMessage: String): DeviceDescription =
        DeviceDescription(
            nodeId = nodeId,
            displayName = "MuseRooms",
            version = MuseApi.APP_VERSION,
            modelId = "muserooms-android",
            modelName = "Android Tablet",
            guide = guide(firstMessage),
        )

    private fun guide(firstMsg: String): String = """# MuseRooms Android

An Android voice assistant running MuseRooms v${BuildConfig.VERSION_NAME} with a floating voice overlay, a mic, and a speaker.

- Hands-free and push-to-talk voice conversations with live captions.
- MuseRooms can start realtime voice and video calls in side chats. Only the `chat.*` commands here move its calls: a side chat you make or choose any other way changes nothing on MuseRooms. Never speak IDs.
- When asked to use a side chat for calls, check `chat.list` for local names. For an existing name use `chat.switch`. To go back to main, run it with Main. Use `chat.current` to tell the active call from the next one.
- For a new side chat, ask for a missing local name. Asked only to create, create it, then ask whether to switch; on yes use `chat.switch`. Explain that creation sends "$firstMsg" to the new chat and ask permission. If declined, stop. Only after explicit consent call `chat.create` with confirmed=true and select=true for a requested switch (select=false for creation only).
- E.g. "Switch to the side chat Living Room": select Living Room; if missing, create it as above. Report success only from the result. Never retry a failed creation automatically.
- If the result says reopens=true, the call reopens in the chosen chat at once: say nothing, the overlay shows it. If false, it is used from the next call. The selection persists. History is not copied.
- `muserooms.health`: `sdk_version`, uptime, and memory usage.
- `display.card`: show or update a floating text card (up to 200 chars; empty text closes it) on top of the tablet screen.
- `sound.play`: play an MP3 on this VM (up to 512 KiB, 30 s). `sound.speak`: the same for your TTS voice, to speak to the owner outside a call.
- `audio.set_volume` (media) and `display.set_brightness` (system) take an integer percent, 0-100.
- If a command says settings opened for a permission, explain the access and ask the user to allow it and return to MuseRooms. If it says a request is waiting, wait. Do not repeat the command or claim success. The device retries once on return and displays the result locally."""
}
