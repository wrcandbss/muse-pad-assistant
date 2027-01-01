package io.github.muserooms.talk

import android.content.Context
import android.media.AudioManager
import io.github.muserooms.muse.audio.AndroidSoundPlayer
import io.github.muserooms.muse.audio.SoundPlayer
import io.github.muserooms.muse.protocol.CommandFailure
import java.io.Closeable
import java.util.concurrent.atomic.AtomicLong

/** The sounds Muse plays in the room (`sound.play`): not over a conversation, her own voice, or the owner's recording. */
internal class MuseSound(
    private val inCall: () -> Boolean,
    private val voice: RecordedVoice,
    private val context: () -> Context?,
) {
    private val lock = Any()
    private val interruptions = AtomicLong()
    private var current: SoundPlayer? = null
    /** Makes the player of a sound; a closed one is not used again. */
    var newPlayer: () -> SoundPlayer = ::AndroidSoundPlayer

    private fun obtain(): SoundPlayer = synchronized(lock) {
        val current = current
        if (current != null && current.state != SoundPlayer.State.CLOSED) {
            current
        } else {
            newPlayer().also { this.current = it }
        }
    }

    val player: SoundPlayer = object : SoundPlayer {
        override val interruptions get() = this@MuseSound.interruptions.get()
        override val state: SoundPlayer.State
            get() {
                if (inCall() || voice.playing) return SoundPlayer.State.BUSY
                if (muted()) return SoundPlayer.State.MUTED
                return synchronized(lock) {
                    current?.state?.takeIf { it != SoundPlayer.State.CLOSED } ?: SoundPlayer.State.IDLE
                }
            }

        override suspend fun play(mp3: ByteArray, limitMs: Int, beforeStart: () -> Unit): Int =
            obtain().play(mp3, limitMs) {
                if (inCall()) throw CommandFailure("interrupted", "Call started")
                if (voice.playing) throw CommandFailure("busy", "Muse's voice is playing")
                if (muted()) throw CommandFailure("muted", "Sound is muted")
                beforeStart()
            }
    }

    fun muted(): Boolean {
        val audio = context()?.getSystemService(AudioManager::class.java) ?: return false
        return audio.isStreamMute(AudioManager.STREAM_MUSIC) || audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
    }

    /** Stops what plays, and what is still on its way. */
    fun close() {
        val closing = synchronized(lock) {
            interruptions.incrementAndGet()
            current.also { current = null }
        }
        try {
            (closing as? Closeable)?.close()
        } catch (_: Exception) {
        }
    }
}
