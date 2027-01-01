package io.github.muserooms.talk

import android.os.SystemClock
import android.util.Log
import io.github.muserooms.R
import io.github.muserooms.muse.protocol.GadgetStateStore
import io.github.muserooms.muse.protocol.SavedPairing
import io.github.muserooms.service.AppTexts
import io.github.muserooms.service.CallDiagnostics
import io.github.muserooms.service.CallPhase
import io.github.muserooms.service.ErrorSeverity
import io.github.muserooms.service.MuseRoomsUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One conversation as it was asked for. What is chosen on the screen while it connects applies to the next one. */
internal class CallRequest(
    val gen: Long,
    val pairing: SavedPairing,
    val store: GadgetStateStore,
    /** The chat an admin command named; null for the one that is chosen in the app ([chats]). */
    val threadId: String?,
    val chats: ChatTargets?,
    val greeting: Boolean,
    val answering: Boolean,
    val startedAt: Long,
    /** Non-null when started as a walkie-talkie push-to-talk turn with buffered PCM frames. */
    val pttFrames: List<ByteArray>? = null,
) {
    val ownerKey: String get() = pairing.pairingId
    /** The chat it runs in; null for the main one. */
    val destination: String? = threadId ?: chats?.threadId
}

/**
 * A conversation with Muse from its start to its end: whether it may start, what the screen, the microphone and the
 * sounds do when it starts, ends or fails, and hanging up. What goes on in between is [Talk].
 */
internal class Conversation(
    private val scope: CoroutineScope,
    private val _state: MutableStateFlow<MuseRoomsUiState>,
    private val calls: ActiveCall,
    private val store: () -> GadgetStateStore?,
    private val room: Room,
    private val device: CallDevice,
    private val ends: EndCallSender,
    private val texts: AppTexts,
    private val resetVideo: () -> Unit,
    private val newTalk: (CallRequest) -> Talk,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
) {
    /** What the conversation needs of the app around it. */
    interface Room {
        /** The screen shows that no conversation can start. */
        fun refused()
        /** Tries the control link again at once. */
        fun retryLink()
        /** Stops Muse's recorded voice and any sound it plays. */
        fun silence()
        /** The conversation of [request] is over because of [failure], not because somebody ended it. */
        fun failed(request: CallRequest, failure: CallFailure)
        /** Gets ready for the next conversation, [delayMs] after this one. */
        fun prepareNext(delayMs: Long)
    }

    /** The conversation itself, from the connection to the last word. */
    interface Talk {
        /** Returns when it is over. What it launches in [scope] ends with it. */
        suspend fun run(scope: CoroutineScope)
        /** Closes the connection and the speaker. */
        fun close()
    }

    /**
     * Starts a conversation. With [greeting] Muse speaks first: the owner answered Muse's call
     * with the button while its message played. With [answering] it is the call that listens for
     * the answer to Muse's call, under the ring card. [inPhoneCall]: the owner's phone call is held for it ([CallAside]).
     */
    fun start(
        threadId: String? = null,
        greeting: Boolean = false,
        answering: Boolean = false,
        pttFrames: List<ByteArray>? = null,
    ): Boolean {
        if (threadId != null && threadId.isBlank()) return false
        if (refuses()) return false
        val st = store() ?: return false
        val pairing = readyPairing(st) ?: return false

        // Capture once, before any connection work. Changes while dialing apply to the next call.
        val state = _state.value
        if (state.pairedOwnerKey != pairing.pairingId) return false
        val chats = state.chats
        if (threadId == null && chats == null) {
            _state.update { it.copy(errorMessage = texts.get(R.string.error_cannot_load_chats, "Cannot start call because chat destinations could not be loaded")) }
            return false
        }
        val callGen = calls.begin(pairing.pairingId) { pttFrames != null || elapsedMs() >= _state.value.postHangupGuardUntilElapsedMs }
        if (callGen == 0L) return false
        // A tap opens the owner's own conversation, so the ring ends. The call listening for the
        // answer keeps it too.
        if (!answering && _state.value.museCalling) _state.update { it.copy(museCalling = false) }
        // Muse's recorded voice gives way to the conversation.
        room.silence()

        if (!calls.isOn(callGen)) return false
        CallDiagnostics.record("call", if (pttFrames != null) "ptt" else "manual")
        val request = CallRequest(callGen, pairing, st, threadId, chats, greeting, answering, startedAt = elapsedMs(), pttFrames = pttFrames)
        device.wakeDisplayAndBringToFront()
        if (pttFrames == null) device.playStart()
        showConnecting(request)

        val launchedJob = scope.launch { converse(this, request) }
        calls.attach(callGen, launchedJob)
        return true
    }

    /** Whether something keeps the owner from talking to Muse now, besides the setup. */
    private fun refuses(): Boolean {
        if (_state.value.suspendedVmId != null) return true
        // Muse cannot be reached (grey mark): no conversation until the link is back. Try at once.
        if (_state.value.linkBlocksTalk) {
            Log.i(TAG, "Call refused: Muse is not connected")
            room.refused()
            if (_state.value.networkUp) room.retryLink()
            return true
        }
        return elapsedMs() < _state.value.postHangupGuardUntilElapsedMs
    }

    /** The pairing, or null when the pairing or the microphone is missing; the screen then says so. */
    private fun readyPairing(st: GadgetStateStore): SavedPairing? {
        val pairing = st.loadPairing()
        if (pairing == null) {
            _state.update { it.copy(setupOverrideStep = if (it.hasSdkToken) 2 else 1) }
            return null
        }
        if (!_state.value.hasMicPermission) {
            _state.update {
                it.copy(
                    errorSeverity = ErrorSeverity.NETWORK_WARNING,
                    errorMessage = texts.get(R.string.error_mic_permission, "Microphone permission is not granted"),
                )
            }
            return null
        }
        return pairing
    }

    private fun showConnecting(request: CallRequest) = _state.update { s ->
        if (calls.isOn(request.gen)) {
            s.copy(
                callPhase = CallPhase.CONNECTING,
                museCallTalk = request.greeting,
                museConnecting = false,
                pttMode = request.pttFrames != null,
                pttRecording = false,
                activeChatName = if (request.threadId != null) texts.get(R.string.chat_temporary, "Temporary") else requireNotNull(request.chats).selected,
                hangupSeconds = 0,
                transcriptText = "",
                liveVideoActive = false,
                videoTransport = "",
                errorSeverity = ErrorSeverity.NONE,
                errorMessage = "",
                callFailure = null,
            )
        } else s
    }

    private suspend fun converse(scope: CoroutineScope, request: CallRequest) {
        val callGen = request.gen
        val release = device.keepAwake()
        val talk = newTalk(request)
        var failure: CallFailure? = null
        try {
            talk.run(scope)
            if (!opened()) failure = CallFailure.of(opened = false, error = null)
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            failure = CallFailure.of(opened(), e)
            CallDiagnostics.record("call", "timeout")
            if (calls.isOn(callGen)) _state.update {
                if (ends.showsWarning(it)) it else it.copy(
                    errorSeverity = ErrorSeverity.NETWORK_WARNING,
                    errorMessage = texts.get(R.string.error_call_timeout, "Call processing timed out"),
                )
            }
        } catch (_: CancellationException) {
        } catch (e: Exception) {
            failure = CallFailure.of(opened(), e)
            CallDiagnostics.record("call", "failed")
            Log.w(TAG, "Call failed: ${e.javaClass.simpleName}: ${e.message}")
            if (calls.isOn(callGen)) {
                _state.update {
                    if (ends.showsWarning(it)) it else it.copy(
                        errorSeverity = ErrorSeverity.NETWORK_WARNING,
                        errorMessage = texts.format(R.string.error_call_failed, "Call error: %1\$s", e.message ?: texts.get(R.string.error_disconnected_short, "disconnected")),
                    )
                }
            }
        } finally {
            val endedAsActiveCall = calls.finish(callGen)
            talk.close()
            if (endedAsActiveCall) {
                resetCallState(elapsedMs() + ActiveCall.POST_HANGUP_GUARD_MS)
                device.playEnd()
                room.prepareNext(500L)
                failure?.let { room.failed(request, it) }
            }
            release()
        }
    }

    /** Muse has answered in the conversation that is on. */
    private fun opened() = _state.value.callPhase.let { it != CallPhase.CONNECTING && it != CallPhase.WAKING_VM }

    fun bargeIn() {
        val call = calls.session ?: return
        scope.launch {
            try {
                call.bargeIn()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    /** [movingTo]: the chat a next conversation opens in right away; the screen shows it connecting. */
    fun hangUp(reason: String = "user_hangup", expectedCall: Long? = null, chime: Boolean = true, movingTo: String? = null) {
        val guardUntil = elapsedMs() + ActiveCall.POST_HANGUP_GUARD_MS
        val stopped = calls.stop(expectedCall) { _state.value.callPhase != CallPhase.IDLE } ?: return

        resetCallState(if (movingTo == null) guardUntil else 0L, movingTo)
        if (stopped.wasActive && chime) device.playEnd()

        // Leave the transport and playback owner alive until end-call completes.
        stopped.session?.requestHangup(reason) ?: stopped.job?.cancel()
        if (stopped.wasActive && movingTo == null) room.prepareNext(700L)
    }

    private fun resetCallState(guardUntil: Long, movingTo: String? = null) {
        resetVideo()
        _state.update {
            it.copy(
                callPhase = if (movingTo == null) CallPhase.IDLE else CallPhase.CONNECTING,
                activeChatName = movingTo ?: it.activeChatName,
                transcriptText = "",
                quickPending = false,
                pttMode = false,
                hangupSeconds = 0,
                micRms = 0,
                liveVideoActive = false,
                videoTransport = "",
                postHangupGuardUntilElapsedMs = guardUntil,
            ).let { s -> if (s.errorMessage.isEmpty()) ends.withoutError(s) else s }
        }
    }

    private companion object { const val TAG = "MuseRooms" }
}
