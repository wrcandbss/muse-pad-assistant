package io.github.muserooms.talk

import io.github.muserooms.muse.protocol.GadgetStateStore
import io.github.muserooms.muse.protocol.HttpStatusException
import io.github.muserooms.muse.protocol.SavedPairing
import io.github.muserooms.muse.protocol.VoicePcmSink
import io.github.muserooms.muse.protocol.VoicePcmSource
import io.github.muserooms.service.AppTexts
import io.github.muserooms.service.CallPhase
import io.github.muserooms.service.MuseRoomsUiState
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Writes down what the conversation does to the device, in order. */
internal class FakeCallDevice(private val steps: MutableList<String>) : CallDevice {
    class Sink : VoicePcmSink {
        override val queueCapacityBytes = 0
        override val queuedBytes = 0
        override fun write(pcm: ByteArray) = pcm.size
        override fun flush() = 0
    }

    var onOpenSpeaker = {}
    var onOpenMic = {}

    override fun startSoundMs() = 340L
    override fun playStart() { steps += "start sound" }
    override fun playReady() { steps += "ready sound" }
    override fun playEnd() { steps += "end sound" }
    override fun wakeDisplayAndBringToFront() { steps += "wake screen" }
    override fun keepAwake(): () -> Unit { steps += "awake"; return { steps += "let sleep" } }
    override fun openSpeaker(): CallDevice.Speaker {
        steps += "open speaker"
        onOpenSpeaker()
        return CallDevice.Speaker(Sink()) { steps += "close speaker" }
    }
    override fun openMic(): CallDevice.Mic {
        steps += "open mic"
        onOpenMic()
        val source = object : VoicePcmSource {
            override val realtime = true
            override suspend fun nextFrame(): ByteArray? = null
        }
        return CallDevice.Mic(source) { steps += "close mic" }
    }
}

class ConversationTest {
    private val steps = mutableListOf<String>()
    private var now = 10_000L
    private val dir = Files.createTempDirectory("conversation").toFile()
    private val store = GadgetStateStore(dir)
    // Runs what is launched at once, up to its first wait.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val state = MutableStateFlow(MuseRoomsUiState())
    private val calls = ActiveCall { now }
    private val texts = AppTexts { null }
    private val room = FakeRoom()
    private var talk: suspend (CallRequest) -> Unit = {}
    private val conversation = Conversation(
        scope, state, calls, { store }, room, FakeCallDevice(steps),
        EndCallSender(scope, state, { store }, { null }, texts, {}),
        texts, resetVideo = {}, newTalk = { FakeTalk(it) }, elapsedMs = { now },
    )

    private val failures = mutableListOf<CallFailure>()

    private inner class FakeRoom : Conversation.Room {
        var refusals = 0
        var whileSilencing = {}
        override fun refused() { refusals++ }
        override fun retryLink() { steps += "retry link" }
        override fun silence() { steps += "silence"; whileSilencing() }
        override fun failed(request: CallRequest, failure: CallFailure) { failures += failure }
        override fun prepareNext(delayMs: Long) { steps += "next in $delayMs" }
    }

    private inner class FakeTalk(private val request: CallRequest) : Conversation.Talk {
        override suspend fun run(scope: CoroutineScope) { steps += "talk"; talk(request) }
        override fun close() { steps += "close" }
    }

    @Before fun ready() {
        store.saveNewPairing(SavedPairing("access", "refresh", "device", "user", "", "", "", 0, "none", "gadget-123abc"))
        state.value = MuseRoomsUiState(isPaired = true, hasSdkToken = true, linkConnected = true, hasMicPermission = true,
            pairedOwnerKey = store.loadPairing()!!.pairingId)
    }

    @After fun clean() {
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test fun aTalkThatEndsByItselfRunsItsStepsInOrder() {
        assertTrue(conversation.start())
        assertEquals(listOf("silence", "wake screen", "start sound", "awake", "talk", "close", "end sound", "next in 500", "let sleep"), steps)
        assertEquals(CallPhase.IDLE, state.value.callPhase)
        assertFalse(calls.active)
        // The next one waits a second.
        assertFalse(conversation.start())
        now += 1_000L
        assertTrue(conversation.start())
    }

    @Test fun hangingUpWhileItConnectsClosesItOnce() {
        val connected = CompletableDeferred<Unit>()
        talk = { connected.await() }
        assertTrue(conversation.start())
        assertEquals(CallPhase.CONNECTING, state.value.callPhase)
        steps.clear()

        conversation.hangUp()

        assertEquals(CallPhase.IDLE, state.value.callPhase)
        assertEquals(listOf("end sound", "close", "let sleep", "next in 700"), steps)
    }

    @Test fun movingToAnotherChatStaysOnTheScreenAndStartsAtOnce() {
        val connected = CompletableDeferred<Unit>()
        talk = { connected.await() }
        assertTrue(conversation.start())
        state.update { it.copy(callPhase = CallPhase.LISTENING, transcriptText = "words") }
        steps.clear()

        conversation.hangUp("chat_switch", chime = false, movingTo = "Cooking")

        assertEquals(CallPhase.CONNECTING, state.value.callPhase)
        assertEquals("Cooking", state.value.activeChatName)
        assertEquals("", state.value.transcriptText)
        assertEquals(listOf("close", "let sleep"), steps)
        assertFalse(calls.active)
        assertTrue(conversation.start())
        conversation.hangUp()
        assertEquals(CallPhase.IDLE, state.value.callPhase)
    }

    @Test fun hangingUpBeforeItIsShownStopsTheStart() {
        room.whileSilencing = { conversation.hangUp("owner_switched") }
        assertFalse(conversation.start())
        assertFalse("talk" in steps)
        assertEquals(CallPhase.IDLE, state.value.callPhase)
    }

    @Test fun anOldTalkThatEndsLateLeavesTheNewOneAlone() {
        val stuck = CompletableDeferred<Unit>()
        talk = { withContext(NonCancellable) { stuck.await() } }
        assertTrue(conversation.start())
        conversation.hangUp()
        now += 2_000L
        // Still closing: held back.
        assertFalse(conversation.start())
        now += 6_000L
        talk = { CompletableDeferred<Unit>().await() }
        assertTrue(conversation.start())
        val second = calls.gen
        steps.clear()

        stuck.complete(Unit)

        assertTrue(calls.isOn(second))
        assertEquals(CallPhase.CONNECTING, state.value.callPhase)
        assertEquals(listOf("close", "let sleep"), steps)
    }

    @Test fun aHangUpForAnOldCallDoesNothing() {
        talk = { CompletableDeferred<Unit>().await() }
        assertTrue(conversation.start())
        steps.clear()
        conversation.hangUp("quick_action", expectedCall = calls.gen - 1)
        assertTrue(calls.active)
        assertTrue(steps.isEmpty())
    }

    @Test fun aFailureIsShownAndStaysAfterTheEnd() {
        talk = { throw IOException("gone") }
        assertTrue(conversation.start())
        assertEquals(listOf(CallFailure(CallFailure.Why.UNREACHABLE)), failures)
        assertEquals("Call error: gone", state.value.errorMessage)
        assertEquals(CallPhase.IDLE, state.value.callPhase)
        assertTrue("end sound" in steps)
    }

    @Test fun anErrorOfTheServerIsToldWithItsNumber() {
        talk = { throw HttpStatusException(500, ByteArray(0)) }
        assertTrue(conversation.start())
        assertEquals(listOf(CallFailure(CallFailure.Why.SERVER, status = 500)), failures)
    }

    @Test fun oneThatNeverOpenedOrBrokeOffIsAFailureToo() {
        assertTrue(conversation.start())
        now += 1_000L
        talk = { state.update { it.copy(callPhase = CallPhase.LISTENING) }; throw IOException("lost") }
        assertTrue(conversation.start())
        assertEquals(listOf(CallFailure.Why.UNREACHABLE, CallFailure.Why.BROKEN_OFF), failures.map { it.why })
    }

    @Test fun oneThatEndsOrIsHungUpIsNoFailure() {
        talk = { state.update { it.copy(callPhase = CallPhase.LISTENING) } }
        assertTrue(conversation.start())
        now += 1_000L
        talk = { CompletableDeferred<Unit>().await() }
        assertTrue(conversation.start())
        conversation.hangUp()
        assertTrue(failures.isEmpty())
    }

    @Test fun theNextStartTakesTheFailureAway() {
        state.update { it.copy(callFailure = CallFailure(CallFailure.Why.UNREACHABLE)) }
        talk = { CompletableDeferred<Unit>().await() }
        assertTrue(conversation.start())
        assertNull(state.value.callFailure)
    }

    @Test fun withoutTheLinkItTriesAgainOnlyWithANetwork() {
        state.update { it.copy(linkConnected = false) }
        assertFalse(conversation.start())
        assertEquals(listOf("retry link"), steps)
        state.update { it.copy(networkUp = false) }
        assertFalse(conversation.start())
        assertEquals(listOf("retry link"), steps)
    }

    @Test fun aTapEndsMusesRingAndAnsweringKeepsIt() {
        state.update { it.copy(museCalling = true) }
        conversation.start(answering = true)
        assertTrue(state.value.museCalling)
        now += 1_000L
        conversation.start()
        assertFalse(state.value.museCalling)
    }
}
