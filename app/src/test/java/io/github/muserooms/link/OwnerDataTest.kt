package io.github.muserooms.link

import android.content.Context
import io.github.muserooms.FakeContext
import io.github.muserooms.command.Feature
import io.github.muserooms.command.FeatureScope
import io.github.muserooms.command.forgetEach
import io.github.muserooms.muse.protocol.Command
import io.github.muserooms.muse.protocol.GadgetStateStore
import io.github.muserooms.service.MuseRoomsUiState
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The device goes to someone else: nothing the last owner made, said or allowed goes with it. */
class OwnerDataTest {
    @get:Rule val temp = TemporaryFolder()
    private val app by lazy { FakeContext(temp.root) }
    private val state = MutableStateFlow(MuseRoomsUiState(pinnedNotice = "Dentist at 10"))

    @Test fun theirFilesGoWithThePairingAndTheDevicesStay() {
        val store = GadgetStateStore(File(temp.root, "musegadget"), ownerData = OwnerData.files(temp.root))
        store.saveNewPairing(testPairing("owner"))
        // By name, as they are on devices that are in use.
        val folders = listOf("room", "widgets", "voice-samples").map { File(temp.root, it) }
        val files = listOf("notices.json", "phone_notices.sealed", "phone_notices.json", "wake-word.sealed", "quick-actions.json", "sensors.sealed", "sensors.txt").map { File(temp.root, it) }
        folders.forEach { it.mkdirs(); File(it, "something").writeText("of theirs") }
        files.forEach { it.writeText("of theirs") }
        val devices = File(temp.root, "speech-model").apply { writeText("of the device") }
        store.unpair()
        assertEquals(emptyList<File>(), (folders + files).filter { it.exists() })
        assertTrue(devices.exists())
    }

    @Test fun whatTheyAllowedAndSavedGoesToo() {
        OwnerData(state, pause = {}).let { it.begin(app); runBlocking { it.forget(app) }; assertFalse(it.unfinished(app)) }
    }

    /** Fails the first [times] that it is to forget. */
    private class Stubborn(private val times: Int) : Feature {
        var asked = 0
        override fun commands(scope: FeatureScope) = emptyList<Command>()
        override suspend fun forgetOwner(context: Context) { if (++asked <= times) throw IOException("busy") }
    }

    @Test fun oneThatFailsIsTriedAgainAndKeepsNobodyElseFromIt() = runBlocking {
        val first = Stubborn(2)
        val second = Stubborn(0)
        val waits = mutableListOf<Long>()
        OwnerData(state, listOf(first, second)) { waits += it }.forget(app)
        assertEquals(3, first.asked)
        assertEquals("what is gone is not asked again", 1, second.asked)
        assertEquals(listOf(1_000L, 10_000L), waits)
    }

    @Test fun killedMeanwhileItIsFinishedAtTheNextStart() = runBlocking {
        val before = OwnerData(state, emptyList())
        assertFalse(before.unfinished(app))
        before.begin(app)
        val next = OwnerData(state, listOf(Stubborn(9))) { }
        assertTrue(next.unfinished(app))
        // Also when a part of it never works: the next owner's things must not go at every start.
        next.forget(app)
        assertFalse(next.unfinished(app))
    }

    @Test fun everyStepOfAFeatureIsDone() {
        val done = mutableListOf<Int>()
        val e = runCatching { runBlocking { forgetEach({ done += 1 }, { throw IOException("busy") }, { done += 3 }) } }.exceptionOrNull()
        assertEquals(listOf(1, 3), done)
        assertEquals("busy", e?.message)
    }
}
