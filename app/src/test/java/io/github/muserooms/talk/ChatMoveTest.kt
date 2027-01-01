package io.github.muserooms.talk

import io.github.muserooms.service.CallPhase
import io.github.muserooms.service.MuseRoomsUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMoveTest {
    private val steps = mutableListOf<String>()
    private val state = MutableStateFlow(MuseRoomsUiState(callPhase = CallPhase.LISTENING, activeChatName = "Main"))
    private var starts = true
    private val room = object : ChatMove.Room {
        override var current = 7L
        override var free = true
        override fun prepare() { steps += "prepare" }
        override fun leave(call: Long, chat: String) { steps += "leave $call for $chat"; current = 0L; phase(CallPhase.CONNECTING) }
        override fun start(): Boolean { steps += "start"; return starts }
        override fun giveUp() { steps += "give up" }
    }
    private val moved = listOf("prepare", "leave 7 for Cooking", "start")

    private var now = 0L
    /** What happens while the move waits, by the time it does. */
    private val later = sortedMapOf<Long, () -> Unit>()
    private val move = ChatMove(CoroutineScope(Dispatchers.Unconfined), state, room) { ms ->
        now += ms
        while (later.isNotEmpty() && later.firstKey() <= now) later.remove(later.firstKey())!!()
    }

    private fun at(ms: Long, what: () -> Unit) { later[ms] = what }
    private fun phase(to: CallPhase) { state.value = state.value.copy(callPhase = to) }

    @Test fun itMovesAtOnceWhenMuseIsSilent() {
        move.follow("Cooking")
        assertEquals(moved, steps)
        assertTrue("moved at $now", now <= 300)
    }

    @Test fun itDoesNotWaitForWhatMuseIsSaying() {
        phase(CallPhase.SPEAKING)
        move.follow("Cooking")
        assertEquals(moved, steps)
        assertTrue("moved at $now", now <= 300)
    }

    @Test fun aConversationTheOwnerEndedStaysEnded() {
        at(100) { room.current = 0L; phase(CallPhase.IDLE) }
        move.follow("Cooking")
        assertEquals(listOf("prepare"), steps)
    }

    @Test fun hungUpBetweenTheTwoItStaysEnded() {
        room.free = false
        at(500) { phase(CallPhase.IDLE); room.free = true }
        move.follow("Cooking")
        assertEquals(moved.dropLast(1), steps)
    }

    @Test fun aNewerConversationIsLeftAlone() {
        room.free = false
        at(500) { room.current = 8L; room.free = true }
        move.follow("Cooking")
        assertEquals(moved.dropLast(1), steps)
    }

    @Test fun whenTheNextOneCannotStartTheScreenGoesBack() {
        starts = false
        move.follow("Cooking")
        assertEquals(moved + "give up", steps)
    }

    @Test fun theScreenNamesOnlyASideChat() {
        assertEquals("", state.value.sideChatName)
        val side = state.value.copy(activeChatName = "Cooking")
        assertEquals("Cooking", side.sideChatName)
        assertEquals("", side.copy(museCalling = true).sideChatName)
    }

    @Test fun onlyTheOwnersOwnConversationMovesAndOnlyToAnotherChat() {
        val talk = state.value
        assertTrue(move.moves("Cooking"))
        assertFalse(move.moves("Main"))
        state.value = talk.copy(museCalling = true)
        assertFalse(move.moves("Cooking"))
        state.value = MuseRoomsUiState()
        assertFalse(move.moves("Cooking"))
        state.value = talk
        room.current = 0L
        assertFalse(move.moves("Cooking"))
    }
}
