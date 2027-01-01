package io.github.muserooms.talk

import io.github.muserooms.muse.protocol.HttpStatusException
import io.github.muserooms.service.CallPhase
import io.github.muserooms.service.ErrorSeverity
import io.github.muserooms.service.MuseRoomsUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Why the last conversation did not open, or broke off: the screen says it, with what the owner can do ([CallFailures]). */
data class CallFailure(
    val why: Why,
    /** The side chat that is gone, for [Why.CHAT_GONE]. */
    val chat: String = "",
    /** What the server answered, for [Why.SERVER]. */
    val status: Int = 0,
) {
    enum class Why { CHAT_GONE, SERVER, UNREACHABLE, BROKEN_OFF }

    companion object {
        /** [opened]: Muse had answered already. [error]: what ended it, if anything was thrown. */
        internal fun of(opened: Boolean, error: Exception?): CallFailure = when {
            opened -> CallFailure(Why.BROKEN_OFF)
            error is HttpStatusException -> CallFailure(Why.SERVER, status = error.status)
            else -> CallFailure(Why.UNREACHABLE)
        }
    }
}

/** Puts a [CallFailure] on the screen, after a look whether the chat was deleted in Muse. */
internal class CallFailures(
    private val scope: CoroutineScope,
    private val _state: MutableStateFlow<MuseRoomsUiState>,
    private val inCall: () -> Boolean,
    private val ends: EndCallSender,
    /** Takes the deleted side chats off the list. */
    private val dropGoneChats: suspend () -> Unit,
) {
    /** The conversation of [request] is over because of [failure]. Muse's own call and a held phone call have their own cards. */
    fun failed(request: CallRequest, failure: CallFailure) {
        val st = _state.value
        if (request.greeting || request.answering || st.museCalling) return
        val chat = request.chats?.selected?.takeIf { request.threadId == null && request.destination != null }
        scope.launch {
            var shown = failure
            if (chat != null && failure.why != CallFailure.Why.BROKEN_OFF) {
                // Muse answers a call to a deleted chat with an error like any other, so ask.
                withTimeoutOrNull(LOOK_MS) { dropGoneChats() }
                val gone = _state.value.chats?.let { it.threads[chat] != request.destination } == true
                if (gone) shown = CallFailure(CallFailure.Why.CHAT_GONE, chat = chat)
            }
            // The owner may have started another one meanwhile.
            _state.update { if (inCall() || it.callPhase != CallPhase.IDLE || it.pairedOwnerKey != request.ownerKey) it else it.copy(callFailure = shown) }
        }
    }

    /** The owner has read it. With the link up, its warning is over too. */
    fun close() = _state.update { s ->
        val read = s.copy(callFailure = null)
        if (s.linkConnected && s.errorSeverity == ErrorSeverity.NETWORK_WARNING) ends.withoutError(read) else read
    }

    private companion object { const val LOOK_MS = 5_000L }
}
