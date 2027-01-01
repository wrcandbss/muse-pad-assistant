package io.github.muserooms.talk

import android.content.Context
import io.github.muserooms.FakeContext
import io.github.muserooms.assertRefused
import io.github.muserooms.link.closedSession
import io.github.muserooms.muse.audio.SoundPlayer
import io.github.muserooms.service.MuseRoomsUiState
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Muse's recorded voice, and the sounds she plays: when they may be heard, and what they give way to. */
class MuseSpeechTest {
    private val steps = mutableListOf<String>()
    private val state = MutableStateFlow(MuseRoomsUiState())
    private var inCall = false
    private var whileDownloading = {}
    private var app: Context? = FakeContext(File("unused"))

    private inner class Voice : RecordedVoice {
        override var playing = false
        var length = 4_000
        lateinit var ends: () -> Unit
        override suspend fun play(mp3: ByteArray, limitMs: Int, onEnd: () -> Unit): Int {
            steps += "play ${mp3.size} bytes"
            if (length == 0) throw IOException("not playable")
            playing = true
            ends = { playing = false; onEnd() }
            return length
        }
        override fun stop() { playing = false; steps += "stop" }
    }

    private val voice = Voice()
    private val sound = MuseSound({ inCall }, voice) { null }
    private val speech = MuseSpeech(state, sound, voice, { app }, { inCall }, { _, file, _ -> steps += "fetch $file"; whileDownloading(); ByteArray(3) })

    private fun speak(path: String = "/workspace/hello.mp3", onlyIf: (() -> Boolean)? = null): JSONObject =
        runBlocking { speech.speak(closedSession(), path, onlyIf) }

    @Test fun museSpeaksAndClearsState() {
        val told = speak()
        assertEquals(listOf("fetch workspace/hello.mp3", "play 3 bytes"), steps)
        assertTrue(state.value.museSpeaking)
        assertEquals(4_000, told.getInt("duration_ms"))
        assertFalse(told.getBoolean("truncated"))
        voice.ends()
        assertFalse(state.value.museSpeaking)
    }

    @Test fun aLongMessageIsCutAndMuseIsTold() {
        voice.length = 45_000
        val told = speak()
        assertEquals(30_000, told.getInt("duration_ms"))
        assertTrue(told.getBoolean("truncated"))
    }

    @Test fun nothingIsFetchedWhenItCouldNotPlay() {
        inCall = true
        assertRefused("busy") { speak() }
        inCall = false; voice.playing = true
        assertRefused("busy") { speak() }
        voice.playing = false; app = null
        assertRefused("unavailable") { speak() }
        for (path in listOf("", "/", "../secret.mp3", "a/../b.mp3", "a\\b.mp3", "a\nb.mp3", "a".repeat(256))) assertRefused("bad_params") { speak(path) }
        assertEquals(emptyList<String>(), steps)
    }

    @Test fun aConversationThatOpenedMeanwhileComesFirst() {
        whileDownloading = { inCall = true }
        assertRefused("interrupted") { speak() }
        // The message of a call that was answered meanwhile is not needed any more: no failure.
        inCall = false
        assertFalse(speak { true }.getBoolean("queued"))
        inCall = false; whileDownloading = {}
        assertFalse(speak { false }.getBoolean("queued"))
        assertFalse(steps.any { it.startsWith("play") })
    }

    @Test fun aFileThatDoesNotPlayLeavesTheRoomAsItWas() {
        voice.length = 0
        assertRefused("not_mp3") { speak() }
        assertFalse(state.value.museSpeaking)
    }

    @Test fun aConversationThatStopsTheVoiceStopsItOnce() {
        speak()
        inCall = true
        speech.stop()
        assertFalse(state.value.museSpeaking)
        assertEquals("stop", steps.last())
        speech.stop()
        assertEquals("nothing is left to stop", 1, steps.count { it == "stop" })
    }

    @Test fun aSoundDoesNotPlayOverAConversationOrMusesVoice() {
        var heard = 0
        sound.newPlayer = {
            object : SoundPlayer {
                override val state = SoundPlayer.State.IDLE
                override val interruptions = 0L
                override suspend fun play(mp3: ByteArray, limitMs: Int, beforeStart: () -> Unit): Int { beforeStart(); heard++; return 1 }
            }
        }
        fun play() = runBlocking { sound.player.play(ByteArray(1), 1_000) {} }
        play()
        // They can begin while the sound is on its way: it asks once more just before it starts.
        inCall = true
        assertEquals(SoundPlayer.State.BUSY, sound.player.state)
        assertRefused("interrupted") { play() }
        inCall = false; voice.playing = true
        assertEquals(SoundPlayer.State.BUSY, sound.player.state)
        assertRefused("busy") { play() }
        assertEquals(1, heard)
    }
}
