package io.github.muserooms.talk

import android.os.SystemClock
import io.github.muserooms.muse.protocol.VoicePcmSource
import kotlinx.coroutines.CancellationException

/**
 * Feeds on-demand microphone frames to a call, muting the initial chime window so the start and
 * ready earcons are not sent to Muse as speech.
 */
internal class CallInput(
    private val source: VoicePcmSource,
    private val active: () -> Boolean,
    initialMuteUntilElapsedMs: Long = 0L,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
) : VoicePcmSource {
    @Volatile
    private var muteUntilElapsedMs: Long = initialMuteUntilElapsedMs

    override val realtime: Boolean get() = source.realtime
    override val inputLatencyMs: Long get() = source.inputLatencyMs
    override val wakePreRollBytes: Int? get() = null

    override fun backlogBytes(): Int? = source.backlogBytes()

    fun muteUntil(elapsedMs: Long) {
        if (elapsedMs > muteUntilElapsedMs) {
            muteUntilElapsedMs = elapsedMs
        }
    }

    override suspend fun nextFrame(): ByteArray? {
        while (active()) {
            val pcm = try {
                source.nextFrame()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!active()) return null
                throw e
            } ?: return null
            return if (elapsedMs() < muteUntilElapsedMs) ByteArray(pcm.size) else pcm
        }
        return null
    }
}
