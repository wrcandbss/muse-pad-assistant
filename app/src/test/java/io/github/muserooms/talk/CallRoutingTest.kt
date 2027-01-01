package io.github.muserooms.talk

import android.content.Intent
import io.github.muserooms.muse.protocol.VoicePcmSource
import io.github.muserooms.service.AdminCommandReceiver
import io.github.muserooms.service.CallDiagnostics
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.MuseRoomsUiState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CallRoutingTest {
    @Test fun threadIsScopedToOneAdminCallAndAnInvalidExtraCannotDialTheMainChat() {
        fun intent(hasThread: Boolean, value: String?) = object : Intent() {
            override fun hasExtra(name: String?) = name == "thread_id" && hasThread
            override fun getStringExtra(name: String?) = value.takeIf { name == "thread_id" }
        }
        val starts = mutableListOf<String?>()
        fun dial(thread: String?) = starts.add(thread)

        assertTrue(AdminCommandReceiver.startCall(intent(true, "side-A"), ::dial))
        assertFalse(AdminCommandReceiver.startCall(intent(true, null), ::dial))
        assertFalse(AdminCommandReceiver.startCall(intent(true, "  "), ::dial))
        assertTrue(AdminCommandReceiver.startCall(intent(false, null), ::dial))
        assertTrue(AdminCommandReceiver.startCall(intent(true, "side-B"), ::dial))
        assertEquals(listOf("side-A", null, "side-B"), starts)
    }

    @Test fun callInputMutesInitialWindowAndStopsCleanlyWhenInactive() = runBlocking {
        var now = 1_000L
        var active = true
        val pcm = byteArrayOf(10, 20, 30, 40)
        val source = object : VoicePcmSource {
            override val realtime = true
            override val inputLatencyMs = 42L
            override suspend fun nextFrame(): ByteArray = pcm
        }
        val input = CallInput(source, { active }, initialMuteUntilElapsedMs = 1_300L) { now }
        assertTrue(input.realtime)
        assertEquals(42L, input.inputLatencyMs)
        assertNull(input.wakePreRollBytes)
        assertNull(input.backlogBytes())

        // During the chime mute window, frames are read and zeroed out.
        assertArrayEquals(ByteArray(pcm.size), input.nextFrame())
        now = 1_300L
        assertArrayEquals(pcm, input.nextFrame())

        input.muteUntil(1_500L)
        assertArrayEquals(ByteArray(pcm.size), input.nextFrame())
        now = 1_500L
        assertArrayEquals(pcm, input.nextFrame())

        active = false
        assertNull(input.nextFrame())
    }

    @Test fun commandDiagnosticsExcludeArbitraryNamesAndValues() {
        assertNull(CallDiagnostics.message("private.name", "received"))
        assertEquals("chat.create other", CallDiagnostics.message("chat.create", "private detail"))
        assertEquals("chat.switch invalid_params", CallDiagnostics.message("chat.switch", "invalid_params"))
        assertEquals("audio.set_volume started", CallDiagnostics.message("audio.set_volume", "started"))
    }

    @Test fun cleanupIsBoundToBothOwnerAndVmAndPreservesTheOriginalThreadBody() {
        val runtime = MuseRoomsRuntime
        val body = """{"call_id":"example","thread_id":"side-A"}""".encodeToByteArray()
        runtime.attachStoreForTest(null, initialState = MuseRoomsUiState(pairedOwnerKey = "owner"))
        try {
            runtime.enqueuePendingEndCall("owner", "one", "example", body, autoFlush = false)
            assertTrue(runtime.pendingEndCallsFor("owner", "two").isEmpty())
            assertTrue(runtime.pendingEndCallsFor("other", "one").isEmpty())
            assertArrayEquals(body, runtime.pendingEndCallsFor("owner", "one").single().bodyBytes)
            assertTrue(runtime.state.value.errorMessage.isNotBlank())
            runtime.enqueuePendingEndCall("new-owner", "one", "new", byteArrayOf(), autoFlush = false)
            assertTrue(runtime.pendingEndCallsFor("owner", "one").isEmpty())
        } finally {
            runtime.attachStoreForTest(null, initialState = MuseRoomsUiState())
        }
    }
}
