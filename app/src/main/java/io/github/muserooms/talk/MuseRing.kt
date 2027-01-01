package io.github.muserooms.talk

import android.os.SystemClock
import android.util.Log
import io.github.muserooms.muse.protocol.CommandFailure
import io.github.muserooms.service.CallPhase
import io.github.muserooms.service.MuseRoomsUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Muse calls the owner (`muserooms.call`): it rings, hears the answer, and a yes becomes the conversation. */
internal class MuseRing(
    private val scope: CoroutineScope,
    private val _state: MutableStateFlow<MuseRoomsUiState>,
    private val calls: ActiveCall,
    private val room: Room,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
) {
    /** What the ring needs of the app. */
    interface Room {
        /** Opens a conversation: Muse speaks first ([greeting]), or it hears the answer to the ring ([answering]). */
        fun startTalk(greeting: Boolean = false, answering: Boolean = false): Boolean
        fun hangUp(reason: String, expectedCall: Long? = null, chime: Boolean = true)
        /** Stops Muse's recorded voice. */
        fun stopVoice()
    }

    /** How Muse's call was answered: accepted, declined, unclear, phone (the owner's phone needs them), no_answer or cancelled; null while it rings. */
    private val museAnswer = java.util.concurrent.atomic.AtomicReference<String?>()

    /** Takes [answer] when there is none yet: a press on the button and the end of the time can come together, and only the first counts. */
    private fun settle(answer: String): Boolean = museAnswer.compareAndSet(null, answer)

    /** The call whose answer said neither yes nor no; 0 when none did. */
    @Volatile private var museUnclearGen = 0L

    /**
     * `muserooms.call`: the ring card and Muse's recorded message ([speak], which looks at its condition again before
     * it plays), then the microphone opens for
     * the answer, under the ring card, for [MUSE_ANSWER_WAIT_MS] once it listens. On a clear yes
     * ("いいよ") that same call goes on as the conversation: one session, so Muse answers once. A no or silence
     * ends it ([CallCoordinator], [answered]). Words that say neither are not guessed at: the screen asks
     * for a yes or a no, and the microphone opens again, up to [MUSE_ASK_AGAIN] times. The answer
     * button opens the conversation at once.
     */
    suspend fun call(topic: String, speak: suspend (onlyIf: () -> Boolean) -> Unit): JSONObject {
        refuseWhenBusy()
        museAnswer.set(null)
        museUnclearGen = 0L
        _state.update { it.copy(museCalling = true, museUnclear = false, museCallTopic = topic) }
        var answeringGen = 0L
        var askedAgain = 0
        /** Until when the microphone may still open again after an unclear answer; 0 for the first time. */
        var reopenUntil = 0L
        try {
            speak { _state.value.museCalling && museAnswer.get() == null }
            var wait = AnswerWait(MUSE_ANSWER_WAIT_MS)
            while (museAnswer.get() == null && _state.value.museCalling) {
                if (MuseVoice.playing || _state.value.museSpeaking) { delay(150L); continue }
                if (answeringGen == 0L) {
                    // The message is over: the microphone opens for the answer, the ring card still up.
                    // "Hey Muse" during the message opened it already.
                    if (!calls.active && !room.startTalk(answering = true)) {
                        // The call with the unclear answer may still be closing.
                        if (elapsedMs() < reopenUntil) { delay(150L); continue }
                        settle("no_answer")
                        break
                    }
                    answeringGen = calls.gen
                }
                if (museUnclearGen == answeringGen) {
                    if (askedAgain == MUSE_ASK_AGAIN) { settle("unclear"); break }
                    askedAgain++
                    answeringGen = 0L
                    wait = AnswerWait(MUSE_ANSWER_WAIT_MS)
                    reopenUntil = elapsedMs() + ActiveCall.CLOSED_BY_MS
                    continue
                }
                if (!calls.isOn(answeringGen)) { settle("no_answer"); break }
                // The answer time below rules while it waits, not the call's silence timer.
                calls.silenceTimer?.speech()
                // The time to answer runs from when the microphone listens, not while it connects.
                val heard = _state.value
                if (wait.over(elapsedMs(), heard.callPhase == CallPhase.LISTENING, heard.micRms, heard.callPhase == CallPhase.THINKING)) {
                    // Unless the owner answered in this very moment.
                    if (settle("no_answer")) room.hangUp("no_answer", expectedCall = answeringGen)
                    break
                }
                delay(150L)
            }
        } finally {
            if (settle("cancelled")) {
                // Cancelled or failed: nothing may keep ringing or listening.
                if (answeringGen != 0L && calls.isOn(answeringGen)) room.hangUp("muse_call_cancelled", expectedCall = answeringGen)
                room.stopVoice()
            }
            _state.update { it.copy(museCalling = false, museUnclear = false) }
        }
        return result()
    }

    private fun refuseWhenBusy() {
        fun busy(why: String): Nothing = throw CommandFailure("busy", "The device cannot call now: $why. Try later, or pin a note with display.card.")
        val st = _state.value
        if (calls.active) busy("a conversation is on")
        if (st.museCalling) busy("it is already calling")
        if (st.resting && !st.restListens) busy("the owner has set the device to rest")
    }

    private fun result(): JSONObject {
        fun ended(answer: String, note: String) = JSONObject().put("answer", answer).put("note", note)
        return when (museAnswer.get()) {
            "accepted" -> ended("accepted", "They said yes and the conversation is on: go on to your point. " +
                "They have heard your call, so do not ask again.")
            "declined" -> ended("declined", "The owner cannot talk now.")
            "unclear" -> ended("unclear", "They said something, but not whether it is a yes or a no, so the conversation did not start. " +
                "Take it as neither: write to them in the chat, or try later.")
            "phone" -> ended("no_answer", "The owner's phone rang or is in a call, so your call ended. Try later, or pin a note with display.card.")
            else -> ended("no_answer", "No answer. Try later, or pin a note with display.card.")
        }
    }

    /** The owner's first words to Muse's call: a yes goes on as the conversation in this call, a no ends it, and null (neither) has [call] ask again. */
    fun answered(yes: Boolean?, callGen: Long) {
        if (!_state.value.museCalling || museAnswer.get() != null || museUnclearGen == callGen) return
        if (yes == null) {
            Log.i(TAG, "Muse's call: the answer was not clear")
            _state.update { it.copy(museUnclear = true) }
            museUnclearGen = callGen
            // Muse heard the words as talk: this call closes before it replies to them.
            room.hangUp("muse_call_unclear", expectedCall = callGen, chime = false)
            return
        }
        if (!settle(if (yes) "accepted" else "declined")) return
        Log.i(TAG, "Muse's call: ${if (yes) "accepted" else "declined"} by voice")
        // The conversation opens on the right at once, as one answered by the button.
        _state.update { it.copy(museCalling = false, museCallTalk = yes) }
        if (!yes) room.hangUp("muse_call_declined")
    }

    /** The answer button on Muse's call: a conversation where Muse speaks first. */
    fun accept() {
        if (!_state.value.museCalling || !settle("accepted")) return
        _state.update { it.copy(museCalling = false) }
        openConversation()
    }

    /** The decline button on Muse's call. */
    fun decline() {
        if (!_state.value.museCalling || !settle("declined")) return
        _state.update { it.copy(museCalling = false) }
        if (calls.active) room.hangUp("muse_call_declined") else room.stopVoice()
    }

    /**
     * The answer button: a conversation where Muse speaks first. A call already listening for the
     * answer has heard nothing yet, so it closes first; Muse answers in one session only.
     */
    private fun openConversation() {
        // The card stays while the conversation connects. A call listening for the answer has heard
        // nothing yet: it gives way to one where Muse speaks first.
        _state.update { it.copy(museConnecting = true) }
        if (calls.active) room.hangUp("muse_call_answered")
        room.stopVoice()
        scope.launch {
            try {
                val until = elapsedMs() + ActiveCall.CLOSED_BY_MS
                while (elapsedMs() < until) {
                    if (room.startTalk(greeting = true)) return@launch
                    // The owner began a conversation of their own meanwhile.
                    if (calls.active) return@launch
                    delay(150L)
                }
                Log.i(TAG, "Muse's call: the conversation could not open")
            } finally {
                _state.update { it.copy(museConnecting = false) }
            }
        }
    }

    private companion object {
        const val TAG = "MuseRooms"
        /** How long the microphone listens for the answer to Muse's call. */
        const val MUSE_ANSWER_WAIT_MS = 15_000L
        /** How often an unclear answer is asked for again: the room's own talk must not keep the microphone open. */
        const val MUSE_ASK_AGAIN = 2
    }
}
