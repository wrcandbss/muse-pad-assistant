package io.github.muserooms.talk

import io.github.muserooms.muse.protocol.CommandFailure
import io.github.muserooms.service.MuseRoomsUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class MuseRingTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val state = MutableStateFlow(MuseRoomsUiState())
    private val calls = ActiveCall { 0L }
    private val hangUps = mutableListOf<String>()
    private val starts = mutableListOf<String>()
    /** What the owner says or presses a moment after the microphone opened. */
    private var onListening = {}
    /** On the test's own thread, so an answer is taken in whole before the ring looks again. */
    private lateinit var owner: CoroutineScope
    private val room = object : MuseRing.Room {
        override fun startTalk(greeting: Boolean, answering: Boolean): Boolean {
            starts += if (greeting) "greeting" else "answering"
            calls.begin("owner") { true }
            owner.launch { delay(20L); onListening() }
            return true
        }
        override fun hangUp(reason: String, expectedCall: Long?, chime: Boolean) {
            if (calls.stop(expectedCall) { false } != null) hangUps += reason
        }
        override fun stopVoice() = Unit
    }
    private val ring = MuseRing(scope, state, calls, room) { 0L }

    @After fun clean() = scope.cancel()

    private fun ringAndAnswer(speak: suspend (() -> Boolean) -> Unit = {}) = runBlocking { owner = this; ring.call("topic", speak).getString("answer") }

    @Test fun aYesGoesOnInTheSameCall() {
        onListening = { ring.answered(true, calls.gen) }
        assertEquals("accepted", ringAndAnswer())
        assertTrue(calls.active)
        assertTrue(state.value.museCallTalk)
        assertTrue(hangUps.isEmpty())
        assertFalse(state.value.museCalling)
    }

    @Test fun aNoEndsIt() {
        onListening = { ring.answered(false, calls.gen) }
        assertEquals("declined", ringAndAnswer())
        assertEquals(listOf("muse_call_declined"), hangUps)
    }

    @Test fun anUnclearAnswerIsAskedForTwiceMore() {
        onListening = { ring.answered(null, calls.gen) }
        assertEquals("unclear", ringAndAnswer())
        assertEquals(3, starts.size)
        assertEquals(List(3) { "muse_call_unclear" }, hangUps)
    }

    @Test fun theButtonClosesTheListeningCallAndMuseSpeaksFirst() {
        onListening = { if (starts.last() == "answering") ring.accept() }
        assertEquals("accepted", ringAndAnswer())
        assertEquals(listOf("answering", "greeting"), starts)
        assertEquals(listOf("muse_call_answered"), hangUps)
        assertFalse(state.value.museConnecting)
    }

    @Test fun hangingUpWhileItWaitsIsNoAnswer() = runBlocking {
        owner = this
        val answer = async { ring.call("topic") {}.getString("answer") }
        // It has opened the microphone and waits.
        while (!calls.active) yield()
        calls.stop(null) { true }
        assertEquals("no_answer", answer.await())
        assertTrue(hangUps.isEmpty())
    }

    @Test fun itDoesNotRingIntoAConversation() {
        calls.begin("owner") { true }
        try {
            ringAndAnswer()
            fail("rang")
        } catch (e: CommandFailure) {
            assertFalse(state.value.museCalling)
        }
    }
}
