package io.github.muserooms.talk

import android.content.Context
import io.github.muserooms.muse.audio.SoundPlayer
import io.github.muserooms.muse.protocol.CommandFailure
import io.github.muserooms.muse.protocol.LinkSession
import io.github.muserooms.muse.protocol.NoiseHeader
import io.github.muserooms.service.MuseRoomsUiState
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Muse's voice outside a conversation (`sound.speak`, the message of `muserooms.call`). */
internal class MuseSpeech(
    private val _state: MutableStateFlow<MuseRoomsUiState>,
    private val sound: MuseSound,
    private val voice: RecordedVoice,
    private val context: () -> Context?,
    private val inCall: () -> Boolean,
    private val fetch: suspend (LinkSession, String, File) -> ByteArray = { session, file, dir ->
        downloadVmBytes(session, file, SPEAK_MAX_BYTES, dir)
    },
) {
    /** Plays the MP3 [path] on Muse's VM, with Muse talking in the room meanwhile. */
    suspend fun speak(session: LinkSession, path: String, onlyIf: (() -> Boolean)? = null): JSONObject {
        val file = path.trim().trimStart('/')
        if (file.isEmpty() || file.toByteArray().size > 255 || ".." in file.split('/') || file.any { it.code < 32 || it == '\\' }) {
            throw CommandFailure("bad_params", "Give the MP3's path on this VM, e.g. workspace/hello.mp3")
        }
        if (inCall()) throw CommandFailure("busy", "A conversation is open, so no voice can play. Write the message in the chat of that conversation: the owner sees it there at once. Or wait until it ends")
        if (voice.playing || sound.player.state == SoundPlayer.State.BUSY) {
            throw CommandFailure("busy", "Wait until the current sound or conversation ends")
        }
        if (sound.muted()) throw CommandFailure("muted", "Sound is muted on the device")
        val ctx = context() ?: throw CommandFailure("unavailable", "The device is not ready yet. Try again shortly.")
        val bytes = withTimeoutOrNull(45_000L) { fetch(session, file, ctx.filesDir) }
            ?: throw CommandFailure("download_failed", "The MP3 download timed out")
        // Muse's call answered or declined, or a conversation opened, while it downloaded: no message.
        if (onlyIf != null && (!onlyIf() || inCall())) return JSONObject().put("queued", false)
        if (inCall()) throw CommandFailure("interrupted", "A conversation started")
        _state.update { it.copy(museSpeaking = true) }
        val duration = try {
            voice.play(bytes, SPEAK_MAX_MS) { voiceEnded() }
        } catch (e: CancellationException) {
            voiceEnded()
            throw e
        } catch (_: Exception) {
            voiceEnded()
            throw CommandFailure("not_mp3", "Give an MP3 that plays (11 kHz or more)")
        }
        return JSONObject().put("queued", true).put("bytes", bytes.size)
            .put("duration_ms", minOf(duration, SPEAK_MAX_MS)).put("truncated", duration > SPEAK_MAX_MS)
    }

    /** The voice ended or was stopped: Muse stops talking. */
    private fun voiceEnded() {
        _state.update { it.copy(museSpeaking = false) }
    }

    fun stop() {
        if (!voice.playing && !_state.value.museSpeaking) return
        voice.stop()
        voiceEnded()
    }

    private companion object {
        const val SPEAK_MAX_BYTES = 512 * 1024
        const val SPEAK_MAX_MS = 30_000
    }
}

private suspend fun downloadVmBytes(session: LinkSession, path: String, maxBytes: Int, dir: File): ByteArray =
    withContext(Dispatchers.IO) {
        val out = ByteArrayOutputStream()
        val encoded = buildString {
            for (b in path.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xFF
                val ch = c.toChar()
                if (ch.isLetterOrDigit() && c < 0x80 || ch in "-._~/") append(ch) else append("%%%02X".format(c))
            }
        }
        var written = 0L
        var total = -1L
        val chunkSize = 64 * 1024
        val contentRange = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
        while (total < 0 || written < total) {
            val start = written
            val end = start + chunkSize - 1
            val more = session.streamHttp(
                method = "GET",
                path = "/fs/raw/$encoded",
                headers = listOf(NoiseHeader("Range", "bytes=$start-$end")),
                maxBufferBytes = chunkSize * 2,
            ) { status, stream ->
                when {
                    status == 404 -> throw CommandFailure("not_found", "Check the file path on this VM")
                    status == 416 && total == written -> return@streamHttp false
                    status != 200 && status != 206 -> throw CommandFailure("download_failed", "Download failed with HTTP $status")
                }
                if (status == 206) {
                    val range = stream.responseHeaders.firstOrNull { it.key.equals("Content-Range", true) }?.value
                    val m = range?.let { contentRange.matchEntire(it.trim()) }
                        ?: throw CommandFailure("download_failed", "The VM sent an unexpected range")
                    if (m.groupValues[1].toLong() != start) throw CommandFailure("changed", "The file changed while downloading")
                    val size = m.groupValues[3].toLong()
                    if (total >= 0 && size != total) throw CommandFailure("changed", "The file changed while downloading")
                    if (total < 0 && dir.usableSpace < size + 8L * 1024 * 1024) throw CommandFailure("no_space", "The device is low on storage")
                    total = size
                } else if (start != 0L) {
                    throw CommandFailure("download_failed", "The VM does not support partial downloads")
                }
                if (total > maxBytes) throw CommandFailure("too_large", "The file is larger than ${maxBytes / 1024} KiB")
                var got = 0
                while (true) {
                    val chunk = stream.readChunk() ?: break
                    got += chunk.size
                    if (written + chunk.size > maxBytes) throw CommandFailure("too_large", "The file is too large")
                    out.write(chunk)
                    written += chunk.size
                }
                if (status == 200) total = written
                got > 0
            }
            if (!more) break
        }
        if (written == 0L) throw CommandFailure("empty", "The file is empty")
        if (total >= 0 && written != total) throw CommandFailure("download_failed", "The download ended early; try again")
        out.toByteArray()
    }
