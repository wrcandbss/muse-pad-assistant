package io.github.muserooms.command

import android.content.Context
import io.github.muserooms.FakeContext
import io.github.muserooms.assertRefused
import io.github.muserooms.muse.protocol.GadgetStateStore
import io.github.muserooms.muse.protocol.SavedPairing
import io.github.muserooms.service.MuseRoomsUiState
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Whose commands the device runs, and what Muse is told when it cannot. */
class DeviceCommandHandlerTest {
    @get:Rule val temp = TemporaryFolder()
    private val state = MutableStateFlow(MuseRoomsUiState(isPaired = true, pairedOwnerKey = "owner", pinnedNotice = "Back at six"))
    private val saved = mutableListOf<Pair<String, String>>()
    private var app: Context? = null
    private lateinit var store: GadgetStateStore
    private val handler = DeviceCommandHandler(state, { store }, { app }, {}, { owner, text -> saved += owner to text })

    @Before fun pair() {
        store = GadgetStateStore(temp.newFolder())
        store.saveNewPairing(SavedPairing("access", "refresh", "device", "user", "", "", "", 0, "none", "gadget-123abc", pairingId = "owner"))
        app = FakeContext(temp.root)
    }

    private fun run(name: String, params: JSONObject = JSONObject(), owner: String? = "owner", quick: Boolean = false) =
        handler.executeDeviceCommand(name, params, owner, quick)

    @Test fun aCardIsCleanedCutAndKept() {
        assertEquals("Milk", run("display.card", JSONObject().put("text", " Mi\u0007lk ")).getString("pinned"))
        assertEquals("Milk", state.value.pinnedNotice)
        run("display.card", JSONObject().put("text", "x".repeat(500)))
        assertEquals("x".repeat(200), state.value.pinnedNotice)
        run("display.card")
        assertEquals("", state.value.pinnedNotice)
        assertEquals(listOf("Milk", "x".repeat(200), ""), saved.map { it.second })
        assertEquals(setOf("owner"), saved.map { it.first }.toSet())
    }

    @Test fun theLastOwnersMuseChangesNothing() {
        for (name in listOf("display.card", "audio.set_volume", "display.set_brightness")) {
            assertRefused("unpaired") { run(name, JSONObject().put("text", "Hello").put("percent", 50), owner = "last-owner") }
        }
        // The pairing is new, and the screen does not show it yet.
        store.unpair()
        store.saveNewPairing(SavedPairing("access", "refresh", "device", "user", "", "", "", 0, "none", "gadget-123abc", pairingId = "next-owner"))
        assertRefused("unpaired") { run("display.card", JSONObject().put("text", "Hello"), owner = "next-owner") }
        assertRefused("unpaired") { run("display.card", JSONObject().put("text", "Hello")) }
        assertEquals("Back at six", state.value.pinnedNotice)
        assertEquals(0, saved.size)
    }

    @Test fun beforeTheAppIsReadyItSaysSo() {
        app = null
        for (name in listOf("audio.set_volume", "display.set_brightness")) assertRefused("unavailable") { run(name, JSONObject().put("percent", 50)) }
    }

    @Test fun brightnessNeedsTheOwnersPermission() {
        assertRefused(CommandPermissions.REQUIRED) { run("display.set_brightness", JSONObject().put("percent", 50)) }
    }
}
