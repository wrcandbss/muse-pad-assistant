package io.github.muserooms.talk

import android.util.Log
import io.github.muserooms.audio.VoiceCheck
import io.github.muserooms.audio.VoiceLift
import io.github.muserooms.muse.protocol.VoicePcmSink
import io.github.muserooms.service.CallDiagnostics
import java.util.Locale
import kotlin.math.pow

/** Muse's voice in a conversation, turned up to the music's loudness ([VoiceLift]) before it is played. */
internal class LoudVoice(private val out: VoicePcmSink) : VoicePcmSink by out {
    private val lift = VoiceLift(learned)

    private val check = VoiceCheck()

    override fun write(pcm: ByteArray): Int {
        check.feed(pcm, out.queuedBytes)
        return out.write(lift.feed(pcm, 0f))
    }

    /** The conversation is over. */
    fun ended() {
        // Kept with the call events: the log drops lines soon.
        check.report()?.let { CallDiagnostics.note("muse voice arrived: $it") }
        val speech = lift.speechDb ?: return
        learned = lift.liftDb
        // Loudness only, never a word: to tell whether the voice is as loud as it should be.
        Log.i(TAG, String.format(Locale.ROOT, "Muse's voice: %.1f dB, up by %.1f dB, peaks held %.0f%%",
            speech, lift.liftDb, lift.heldShare * 100))
    }

    companion object {
        private const val TAG = "MuseRoomsVolume"
        /** What the last conversation found, for the next one to start with, and for Muse's recorded voice. */
        @Volatile private var learned = VoiceLift.START_DB

        /** The volume of a player on the voice stream for Muse's recorded voice; it cannot go over 1. */
        fun clipVolume(): Float = if (VoiceOutput.apart) share(learned) else 1f

        /** [db] as a player's volume. */
        fun share(db: Float): Float = 10f.pow(db / 20f).coerceIn(0f, 1f)
    }
}
