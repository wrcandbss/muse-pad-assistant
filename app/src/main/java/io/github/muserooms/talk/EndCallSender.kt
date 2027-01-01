package io.github.muserooms.talk

import android.os.SystemClock
import android.util.Log
import io.github.muserooms.R
import io.github.muserooms.command.matchesPairing
import io.github.muserooms.link.OwnedControlSession
import io.github.muserooms.muse.protocol.EndCallResult
import io.github.muserooms.muse.protocol.GadgetStateStore
import io.github.muserooms.muse.protocol.sendEndCall
import io.github.muserooms.service.AppTexts
import io.github.muserooms.service.ErrorSeverity
import io.github.muserooms.service.MuseRoomsUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Sends the end of a conversation again while Muse has not confirmed it ([PendingEndCalls]). The wake word is paused
 * for as long, and the screen says so.
 */
internal class EndCallSender(
    private val scope: CoroutineScope,
    private val _state: MutableStateFlow<MuseRoomsUiState>,
    private val store: () -> GadgetStateStore?,
    /** The control link that is open now. */
    private val controlLink: () -> OwnedControlSession?,
    private val texts: AppTexts,
    private val reconnect: () -> Unit,
) {
    private val pendingEndCalls = PendingEndCalls(
        currentOwner = { store()?.let { it.loadPairing()?.pairingId.orEmpty() } },
    )
    // Text as shown, so the warning is still recognized after a device locale change.
    @Volatile
    private var endWarningText: String = ""
    private val endCallFlushMutex = Mutex()

    val paused get() = pendingEndCalls.paused

    fun retainOwner(owner: String) = pendingEndCalls.retainOwner(owner)

    fun clear() = pendingEndCalls.clear()

    fun hasPending(owner: String) = pendingEndCalls.hasPending(owner)

    fun snapshot(ownerKey: String, vmId: String) = pendingEndCalls.snapshot(ownerKey, vmId)

    fun showsWarning(s: MuseRoomsUiState) =
        s.errorMessage.isNotEmpty() && s.errorMessage == endWarningText

    /** No error, or the warning that the wake word is paused, for as long as it is. */
    fun withoutError(s: MuseRoomsUiState) =
        if (pendingEndCalls.paused && endWarningText.isNotEmpty()) s.copy(errorSeverity = ErrorSeverity.NETWORK_WARNING, errorMessage = endWarningText)
        else s.copy(errorSeverity = ErrorSeverity.NONE, errorMessage = "")

    private fun clearWarning(s: MuseRoomsUiState) =
        if (showsWarning(s)) s.copy(errorSeverity = ErrorSeverity.NONE, errorMessage = "") else s

    fun enqueue(
        ownerKey: String,
        vmId: String,
        callId: String,
        bodyBytes: ByteArray,
        autoFlush: Boolean = true,
    ) {
        if (!pendingEndCalls.enqueue(ownerKey, vmId, callId, bodyBytes)) return
        Log.w(TAG, "Waiting for end-call acknowledgement")
        val warning = texts.get(R.string.error_end_call_pending, "Could not confirm call end; wake-word listening is paused")
        endWarningText = warning
        _state.update { s ->
            if (s.pairedOwnerKey != ownerKey) s else s.copy(
                errorSeverity = ErrorSeverity.NETWORK_WARNING,
                errorMessage = warning,
            )
        }
        if (autoFlush) scope.launch { keepSending(ownerKey) }
    }

    private suspend fun keepSending(ownerKey: String) {
        flush(ownerKey)
        // Keep trying on its own: the failed call often took the control link down with
        // it, and the end is only sent over a ready link. Reconnect once if it stays down.
        var restarted = false
        var waitMs = 4_000L
        val until = SystemClock.elapsedRealtime() + PENDING_END_CALL_TTL_MS
        while (SystemClock.elapsedRealtime() < until) {
            val pending = pendingEndCalls.hasPending(ownerKey)
            if (!pending) break
            delay(waitMs)
            val link = controlLink()
            if (!restarted && (link == null || link.ownerKey != ownerKey || !link.session.isReadyAndOpen)) {
                restarted = true
                Log.i(TAG, "Reconnecting to send the pending call end")
                reconnect()
            } else {
                flush(ownerKey)
            }
            waitMs = (waitMs * 2).coerceAtMost(30_000L)
        }
        // Given up without an answer: the wake word is heard again.
        if (!pendingEndCalls.paused) {
            _state.update { if (it.pairedOwnerKey == ownerKey) clearWarning(it) else it }
        }
    }

    suspend fun flush(ownerKey: String) = endCallFlushMutex.withLock {
        if (ownerKey.isEmpty()) return@withLock
        val link = controlLink() ?: return@withLock
        if (link.ownerKey != ownerKey) return@withLock
        val session = link.session
        for (item in pendingEndCalls.snapshot(ownerKey, session.vmId)) {
            if (store()?.matchesPairing(ownerKey) == false) break
            if (controlLink() !== link || !session.isReadyAndOpen) break
            val result = try {
                session.sendEndCall(item.bodyBytes, timeoutMs = 5_000L)
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "End-call retry timed out")
                EndCallResult.UNCONFIRMED
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Log.w(TAG, "End-call retry failed")
                EndCallResult.UNCONFIRMED
            }
            if (pendingEndCalls.complete(item, result)) {
                _state.update {
                    if (it.pairedOwnerKey == ownerKey && !pendingEndCalls.paused) clearWarning(it) else it
                }
            }
        }
    }

    private companion object {
        const val TAG = "MuseRooms"
        const val PENDING_END_CALL_TTL_MS = 10 * 60_000L
    }
}
