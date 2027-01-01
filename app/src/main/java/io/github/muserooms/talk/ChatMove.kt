package io.github.muserooms.talk

import io.github.muserooms.link.LinkCoordinator
import io.github.muserooms.service.CallPhase
import io.github.muserooms.service.MuseRoomsUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The owner asked in a conversation for another chat: that conversation closes and a new one opens in the chosen chat,
 * with the conversation still on the screen in between. It never opens one by itself: a conversation the owner ended
 * stays ended.
 */
internal class ChatMove(
    private val scope: CoroutineScope,
    private val state: StateFlow<MuseRoomsUiState>,
    private val room: Room,
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    /** What the move needs of the conversations. */
    interface Room {
        /** The number of the conversation that is on, or 0. */
        val current: Long
        /** The last one has closed. */
        val free: Boolean
        /** Makes the next connection ready while this one is still on. */
        fun prepare()
        /** Closes [call]; the screen goes on to show a conversation that connects, in [chat]. */
        fun leave(call: Long, chat: String)
        fun start(): Boolean
        /** The next one does not start: the screen goes back. */
        fun giveUp()
    }

    /** Whether choosing [chat] now moves the conversation there. A talk in a held phone call and Muse's own call stay. */
    fun moves(chat: String): Boolean = state.value.let {
        room.current != 0L && it.callPhase != CallPhase.IDLE && !it.museCalling && it.activeChatName != chat
    }

    /** Moves the conversation that is on to [chat], which is chosen already. At once, also when Muse is speaking: the screen shows the move. */
    fun follow(chat: String) {
        val call = room.current
        if (call == 0L) return
        scope.launch {
            room.prepare()
            wait(REPLY_MS)
            if (room.current != call) return@launch
            room.leave(call, chat)
            var waited = 0L
            while (!room.free && waited < CLOSE_MS) { wait(LOOK_MS); waited += LOOK_MS }
            // Hung up meanwhile, or another conversation is on.
            if (room.current != 0L || state.value.callPhase != CallPhase.CONNECTING) return@launch
            if (!room.start()) room.giveUp()
        }
    }

    private companion object {
        const val LOOK_MS = 50L
        /** The result of the command is on its way to Muse. */
        const val REPLY_MS = 200L
        const val CLOSE_MS = 9_000L
    }
}

/** The conversations of the device, for [ChatMove]. */
internal class ChatMoveRoom(
    private val calls: ActiveCall,
    private val links: LinkCoordinator,
    private val conversation: Conversation,
) : ChatMove.Room {
    override val current get() = calls.gen
    override val free get() = !calls.closingHolds()
    override fun prepare() = links.ensurePrewarmedVoiceLink(duringCall = true)
    override fun leave(call: Long, chat: String) = conversation.hangUp(REASON, expectedCall = call, chime = false, movingTo = chat)
    override fun start() = conversation.start()
    override fun giveUp() = conversation.hangUp(REASON, chime = false)

    private companion object {
        const val REASON = "chat_switch"
    }
}
