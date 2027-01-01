package io.github.muserooms.link

import io.github.muserooms.FakePrefs
import io.github.muserooms.muse.protocol.GadgetService
import io.github.muserooms.muse.protocol.GadgetStateStore
import io.github.muserooms.muse.protocol.LinkSession
import io.github.muserooms.muse.protocol.ServiceEvent
import io.github.muserooms.muse.protocol.WaitReason
import io.github.muserooms.service.AppTexts
import io.github.muserooms.service.ErrorSeverity
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.MuseRoomsUiState
import io.github.muserooms.talk.ActiveCall
import io.github.muserooms.talk.ChatTargets
import io.github.muserooms.talk.EndCallSender
import java.io.File
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** One owner after another on the same device: what goes, what stays, and what the setup shows. */
class PairingTest {
    /** Made up; the first letters tell whose account it is. */
    private val token = "mgst_" + "a".repeat(42) + "A"
    private val anotherToken = "mgst_" + "b".repeat(42) + "A"

    @get:Rule val temp = TemporaryFolder()
    private val room by lazy { File(temp.root, "room") }
    private val storeDir by lazy { File(temp.root, "store") }
    private val store by lazy { GadgetStateStore(storeDir, ownerData = listOf(room)) }
    private val steps = mutableListOf<String>()
    private val state = MutableStateFlow(MuseRoomsUiState())
    private val texts = AppTexts { null }
    private val calls = ActiveCall { 0L }

    /** What is launched does not run: the service would look for a network. */
    private val scope = CoroutineScope(SupervisorJob() + object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
    })

    private val linkRoom = object : MuseLink.Room {
        override val inCall = false
        override val started = true
        override fun newService(store: GadgetStateStore, onEvent: (ServiceEvent) -> Unit): GadgetService {
            steps += "connect"
            return GadgetService(store, MuseRoomsRuntime.buildDeviceDescription(""), commands = { emptyList() }, onEvent = onEvent)
        }
        override fun closeSoundPlayer() = Unit
        override fun clearWifiWarning() = Unit
        override fun serviceWaits(reason: WaitReason) = Unit
        override fun mainChatNames() = emptySet<String>()
        override fun savedPinned(ownerKey: String) = ""
        override fun connected(session: LinkSession, ownerKey: String) = Unit
        override fun unpaired(hangupReason: String, message: String) = Unit
    }
    private val links = LinkCoordinator(scope, { store }, { true }, { false }, { false }, MuseRoomsRuntime::buildDeviceDescription)
    private val endCalls = EndCallSender(scope, state, { store }, { null }, texts, {})
    private val link = MuseLink(scope, state, Any(), { store }, { storeDir }, links, endCalls, texts, linkRoom)
    private val avatars = AvatarRounds(scope, state, Any(), { store }, { storeDir }, { true }, link)
    private val saved = SavedOwner(state, { store }, { storeDir }, texts, { true }, { link.isLive(it) }, { emptySet() })
    private val radio = object : PairingWindow.Radio {
        override val ready = true
        override fun newServer(events: PairingWindow.Events) = object : PairingWindow.Server {
            override fun start(timeoutSec: Int, force: Boolean) = "MuseGadgetABC123"
            override fun stop() { steps += "pairing off" }
        }
    }
    private val pairing = Pairing(scope, state, { store }, { storeDir }, calls, link, links, endCalls, avatars, saved, texts,
        object : Pairing.Room {
            override fun closeSoundPlayer() { steps += "sound off" }
            override fun hangUp(reason: String) { steps += "end talk: $reason" }
        }, radio)

    /** Hanako's device, in the middle of a conversation, with things of hers on it and on the screen. */
    @Before fun hanakosDevice() {
        store.saveSdkToken(token)
        store.saveNewPairing(testPairing("hanako").copy(sdkTokenHint = GadgetStateStore.sdkTokenHint(token)))
        room.mkdirs()
        File(room, "scene.json").writeText("{}")
        ChatTargets("Cooking", mapOf("Cooking" to UUID.randomUUID().toString()), "vm-1").save(storeDir, "hanako")
        saved.show()
        state.value = state.value.copy(transcriptText = "What Hanako said", museName = "Jolly", suspendedVmId = "vm-1")
        calls.begin("hanako") { true }
        assertEquals("Cooking", state.value.chats?.selected)
        steps.clear()
    }

    private fun assertNothingOfHanako() {
        val s = state.value
        assertEquals("", s.transcriptText)
        assertEquals("", s.pinnedNotice)
        assertEquals(ChatTargets(), s.chats)
        assertEquals("Muse", s.museName)
        assertFalse(s.linkConnected)
        assertFalse(room.exists())
    }

    @Test fun aTokenOfAnotherOwnerReplacesThePairing() {
        assertTrue(pairing.setToken(anotherToken).isSuccess)
        assertNull(store.loadPairing())
        assertEquals(anotherToken, store.loadSdkToken())
        assertNothingOfHanako()
        assertFalse(state.value.isPaired)
        assertEquals("the setup asks to pair", 2, state.value.setupOverrideStep)
        assertTrue(state.value.pairingStatusText.contains("token changed"))
        assertTrue("end talk: sdk_token_changed" in steps)
        assertTrue("sound off" in steps)
    }

    @Test fun aTokenOfTheSameOwnerChangesNothing() {
        assertTrue(pairing.setToken(" $token\n").isSuccess)
        assertEquals("hanako", store.loadPairing()?.pairingId)
        assertEquals("What Hanako said", state.value.transcriptText)
        assertEquals("Cooking", state.value.chats?.selected)
        assertTrue(room.exists())
        assertEquals(emptyList<String>(), steps)
        assertNull(state.value.setupOverrideStep)
    }

    @Test fun aMistypedTokenKeepsThePairingAndTheOldToken() {
        assertTrue(pairing.setToken("mgst_short").isFailure)
        assertEquals("hanako", store.loadPairing()?.pairingId)
        assertEquals(token, store.loadSdkToken())
        assertEquals(emptyList<String>(), steps)
    }

    @Test fun theNextOwnerGetsNothingOfTheLastOne() {
        endCalls.enqueue("hanako", "vm-1", "call", byteArrayOf(1), autoFlush = false)
        links.cacheVmTarget("hanako", "vm-1", "token", "localhost")
        store.saveNewPairing(testPairing("taro"))
        pairing.committed()
        assertEquals("taro", state.value.pairedOwnerKey)
        assertTrue(state.value.isPaired)
        assertNothingOfHanako()
        assertNull(state.value.suspendedVmId)
        assertTrue("end talk: owner_switched" in steps)
        assertFalse(endCalls.hasPending("hanako"))
        assertNull(links.cachedVmTarget)
        assertEquals("connects to Taro's Muse at once", "connect", steps.last())
    }

    @Test fun pairingTheSameOwnerAgainDoesNotEndTheirConversation() {
        pairing.committed()
        assertFalse(steps.any { it.startsWith("end talk") })
        assertEquals("What Hanako said", state.value.transcriptText)
    }

    @Test fun theSetupGoesOnOnlyForThePairingThatIsThere() {
        state.value = state.value.copy(setupOverrideStep = 2, pairingWindowOpen = true)
        pairing.paired("someone-before")
        assertEquals(2, state.value.setupOverrideStep)
        pairing.paired("hanako")
        assertEquals(3, state.value.setupOverrideStep)
        assertFalse(state.value.pairingWindowOpen)
    }

    @Test fun withoutAPairingTheDeviceGoesBackToTheSetup() {
        pairing.window.open(600, force = true)
        store.unpair()
        pairing.unpaired("remote_unpair", "Unpaired from Muse")
        assertNothingOfHanako()
        assertEquals("", state.value.pairedOwnerKey)
        assertEquals(ErrorSeverity.AUTH_REQUIRED, state.value.errorSeverity)
        assertEquals("Unpaired from Muse", state.value.errorMessage)
        assertEquals(2, state.value.setupOverrideStep)
        assertFalse(state.value.pairingWindowOpen)
        assertEquals(listOf("pairing off", "sound off", "end talk: remote_unpair"), steps)
    }

    @Test fun withoutATokenTheSetupBeginsWithIt() {
        store.clearSdkToken()
        store.unpair()
        pairing.unpaired("remote_unpair", "Unpaired from Muse")
        assertEquals(1, state.value.setupOverrideStep)
    }

    @Test fun aLateWordOfAnUnpairingDoesNotTouchTheNewPairing() {
        pairing.unpaired("remote_unpair", "Unpaired from Muse")
        assertEquals(emptyList<String>(), steps)
        assertTrue(state.value.isPaired)
        assertEquals("What Hanako said", state.value.transcriptText)
        assertEquals("", state.value.errorMessage)
    }

    @Test fun closingTheSetupEndsThePairing() {
        pairing.window.open(600, force = true)
        pairing.openSetupStep(1)
        assertTrue(state.value.pairingWindowOpen)
        pairing.openSetupStep(null)
        assertFalse(state.value.pairingWindowOpen)
        assertEquals(listOf("pairing off"), steps)
    }

    /** The app starts again: the screen shows what is saved of this owner, and of no other. */
    @Test fun afterARestartTheOwnersThingsAreThere() {
        state.value = MuseRoomsUiState()
        saved.show()
        assertEquals("Cooking", state.value.chats?.selected)
        assertEquals("", state.value.transcriptText)
        assertTrue(state.value.hasSdkToken)
        assertFalse("the token itself is not shown", state.value.sdkTokenMasked.contains("aaaaa"))
    }
}
