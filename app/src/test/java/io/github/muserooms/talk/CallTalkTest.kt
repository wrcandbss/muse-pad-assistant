package io.github.muserooms.talk

import io.github.muserooms.link.LinkCoordinator
import io.github.muserooms.muse.protocol.GadgetStateStore
import io.github.muserooms.muse.protocol.LinkSession
import io.github.muserooms.muse.protocol.RealtimeCall
import io.github.muserooms.muse.protocol.SavedPairing
import io.github.muserooms.muse.protocol.VoicePcmSink
import io.github.muserooms.muse.protocol.VoicePcmSource
import io.github.muserooms.service.AppTexts
import io.github.muserooms.service.CallPhase
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.MuseRoomsUiState
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class CallTalkTest {
    private val steps = mutableListOf<String>()
    private val dir = Files.createTempDirectory("call-talk").toFile()
    private val store = GadgetStateStore(dir)
    private val pairing = SavedPairing("access", "refresh", "device", "user", "", "", "", 0, "none", "gadget-123abc", pairingId = "owner")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val state = MutableStateFlow(MuseRoomsUiState(callPhase = CallPhase.CONNECTING, videoCallEnabled = true))
    private val calls = ActiveCall { 0L }
    private val device = FakeCallDevice(steps)
    private val links = LinkCoordinator(scope, { store }, { true }, { calls.active }, { true }, { MuseRoomsRuntime.buildDeviceDescription(it) })
    private val stopSignal = CompletableDeferred<Unit>()
    private val setups = mutableListOf<CallSetup>()
    private val call = FakeCall()
    private var openSession: suspend () -> Pair<LinkSession, CompletableDeferred<Unit>>? = { session() to stopSignal }
    private val gen = calls.begin("owner") { true }

    private inner class FakeCall : RealtimeCall {
        override val admissionSent = true
        override suspend fun run(source: VoicePcmSource, sink: VoicePcmSink, realtimeInput: Boolean): String {
            assertSame(this, calls.session)
            steps += "call"
            return "remote_end"
        }
        override suspend fun bargeIn() = Unit
        override fun requestHangup(reason: String) = Unit
    }

    private fun session() = links.callSession(LinkCoordinator.CachedVmTarget("owner", "vm", "", "localhost", 0L), "gadget-123abc", store)

    private fun talk(greeting: Boolean = false) = CallTalk(
        CallRequest(gen, pairing, store, null, ChatTargets(), greeting, answering = false, startedAt = 0L),
        scope, state, calls, links, { null },
        EndCallSender(scope, state, { store }, { null }, AppTexts { null }, {}),
        device,
        object : CallTalk.Words {
            override fun changeChat(said: String) = false
            override fun answerMuse(yes: Boolean?, callGen: Long) = Unit
            override fun hangUp(reason: String) = Unit
        },
        newSessions = { FreshSessions { _, _ -> steps += "connect"; openSession() } },
        newCall = { setups += it; call }, resetVideo = {}, elapsedMs = { 0L },
    )

    @After fun clean() {
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test fun itOpensTheSpeakerAndMicThenConnectsThenTalks() = runBlocking {
        val talk = talk()
        talk.run(this)
        assertEquals(listOf("open speaker", "open mic", "connect", "call"), steps)
        assertTrue(setups.single().video)
        assertFalse(stopSignal.isCompleted)
        talk.close()
        assertTrue(stopSignal.isCompleted)
        assertTrue("close mic" in steps)
        assertEquals("close speaker", steps.last())
    }

    @Test fun museSpeaksFirstByVoiceOnly() = runBlocking {
        talk(greeting = true).run(this)
        assertFalse(setups.single().video)
        assertTrue(setups.single().greeting)
    }

    @Test fun hungUpBeforeTheSpeakerIsOpenBothAreClosedAtOnce() = runBlocking {
        device.onOpenMic = { calls.stop(gen) { true } }
        talk().run(this)
        assertEquals(listOf("open speaker", "open mic", "close mic", "close speaker"), steps)
    }

    @Test fun hungUpWhileItConnectsNoCallIsMade() = runBlocking {
        openSession = { calls.stop(gen) { true }; session() to stopSignal }
        val talk = talk()
        talk.run(this)
        assertTrue(setups.isEmpty())
        talk.close()
        assertTrue(stopSignal.isCompleted)
        assertEquals(listOf("open speaker", "open mic", "connect", "close mic", "close speaker"), steps)
    }

    @Test fun withoutAConnectionItEndsQuietly() = runBlocking {
        openSession = { null }
        val talk = talk()
        talk.run(this)
        assertTrue(setups.isEmpty())
        assertNull(calls.session)
        talk.close()
        assertEquals(listOf("open speaker", "open mic", "connect", "close mic", "close speaker"), steps)
    }
}
