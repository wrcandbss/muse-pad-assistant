package io.github.muserooms.link

import io.github.muserooms.muse.protocol.GadgetService
import io.github.muserooms.muse.protocol.GadgetStateStore
import io.github.muserooms.muse.protocol.LinkOutcome
import io.github.muserooms.muse.protocol.LinkSession
import io.github.muserooms.muse.protocol.ServiceEvent
import io.github.muserooms.muse.protocol.WaitReason
import io.github.muserooms.service.AppTexts
import io.github.muserooms.service.ErrorSeverity
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.MuseRoomsUiState
import io.github.muserooms.service.ServiceEventsTest
import io.github.muserooms.talk.EndCallSender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the link does with the service's events, and what it asks of the rest of the app. How they show is in [ServiceEventsTest]. */
class MuseLinkTest {
    private class Room : MuseLink.Room {
        val calls = mutableListOf<String>()
        override val inCall = false
        override val started = false
        override fun newService(store: GadgetStateStore, onEvent: (ServiceEvent) -> Unit): GadgetService = error("not started")
        override fun closeSoundPlayer() { calls += "sound" }
        override fun clearWifiWarning() { calls += "wifi" }
        override fun serviceWaits(reason: WaitReason) { calls += "waits $reason" }
        override fun mainChatNames() = emptySet<String>()
        override fun savedPinned(ownerKey: String) = ""
        override fun connected(session: LinkSession, ownerKey: String) { calls += "connected" }
        override fun unpaired(hangupReason: String, message: String) { calls += "unpaired $hangupReason" }
    }

    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { GadgetStateStore(temp.root) }
    private val state = MutableStateFlow(MuseRoomsUiState(isPaired = true, pairedOwnerKey = "owner", linkConnected = true))
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val texts = AppTexts { null }
    private val room = Room()
    private val links = LinkCoordinator(scope, { store }, { true }, { false }, { false }, MuseRoomsRuntime::buildDeviceDescription)
    private val endCalls = EndCallSender(scope, state, { store }, { null }, texts, {})
    private val link = MuseLink(scope, state, Any(), { store }, { temp.root }, links, endCalls, texts, room)

    @Before fun paired() { store.saveNewPairing(testPairing("owner")) }

    @Test fun theChosenVmIsRememberedWithItsOwner() {
        assertNull(link.lastVm)
        link.onServiceEvent(ServiceEvent.VmChosen("vm", suspended = false))
        assertEquals("owner" to "vm", link.lastVm)
        assertEquals(listOf("wifi"), room.calls)
    }

    @Test fun aWaitIsPassedOn() {
        link.onServiceEvent(ServiceEvent.Waiting(2_000, WaitReason.RETRY))
        assertEquals(listOf("waits RETRY"), room.calls)
    }

    @Test fun aClosedLinkStopsItsSoundAndSaysReconnecting() {
        link.onServiceEvent(ServiceEvent.Disconnected("vm", LinkOutcome.CLOSED))
        assertEquals(listOf("sound"), room.calls)
        assertFalse(state.value.linkConnected)
        assertTrue(state.value.linkStatusText.contains("reconnecting"))
    }

    @Test fun aLinkTheAppStoppedLeavesTheScreenAlone() {
        val before = state.value
        link.onServiceEvent(ServiceEvent.Disconnected("vm", LinkOutcome.STOPPED))
        assertEquals(before, state.value)
    }

    @Test fun theEndOfThePairingSaysWhy() {
        link.onServiceEvent(ServiceEvent.TokenRefused(interruptedRotation = false))
        link.onServiceEvent(ServiceEvent.Disconnected("vm", LinkOutcome.UNPAIRED))
        // Still paired on this device: nothing to do.
        link.onServiceEvent(ServiceEvent.Unpaired)
        store.unpair()
        link.onServiceEvent(ServiceEvent.Unpaired)
        assertEquals(listOf("unpaired refresh_rejected", "sound", "unpaired remote_unpair", "unpaired remote_unpair"), room.calls)
    }

    @Test fun aSessionThatClosedBeforeItRegisteredIsNotKept() {
        link.onRegistered("owner", "user", "vm", "token", "localhost", closedSession(), "Muse")
        assertNull(link.control)
        assertFalse(link.isLive())
        assertEquals(emptyList<String>(), room.calls)
    }

    @Test fun reconnectingClearsTheErrorAndSaysSo() {
        state.value = state.value.copy(errorSeverity = ErrorSeverity.NETWORK_WARNING, errorMessage = "Wi-Fi is disconnected")
        link.reconnectNow()
        assertEquals("", state.value.errorMessage)
        assertFalse(state.value.linkConnected)
        assertTrue(state.value.linkStatusText.contains("reconnecting"))
    }

    /** [Room.newService] fails the test if it is asked. */
    @Test fun beforeTheAppStartedThereIsNoService() {
        link.ensureService()
        link.connectNewOwner("owner")
        assertFalse(link.waiting)
        link.stopService()
    }
}
