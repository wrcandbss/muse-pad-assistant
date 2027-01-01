package io.github.muserooms.command

import io.github.muserooms.BuildConfig
import io.github.muserooms.muse.audio.AndroidSoundPlayer
import io.github.muserooms.muse.audio.SoundPlayer
import io.github.muserooms.muse.protocol.CommandFailure
import io.github.muserooms.muse.protocol.LinkSession
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.talk.ChatTargets
import java.io.Closeable
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DeviceControlsTest {
    private val commands = listOf("audio.set_volume", "display.set_brightness")

    private fun dummyCommands() = MuseRoomsRuntime.buildDeviceCommands(
        session = LinkSession(
            noiseHost = "localhost",
            vmId = "vm",
            vmAuthToken = "token",
            device = MuseRoomsRuntime.buildDeviceDescription("test"),
        ),
        ownerKey = "owner",
        player = object : SoundPlayer {
            override val state = SoundPlayer.State.IDLE
            override val interruptions = 0L
            override suspend fun play(mp3: ByteArray, limitMs: Int, beforeStart: () -> Unit): Int {
                beforeStart()
                return 0
            }
        },
    )

    private fun expectFailure(block: () -> Unit): CommandFailure {
        try {
            block()
        } catch (e: CommandFailure) {
            return e
        }
        fail("expected CommandFailure")
        throw AssertionError()
    }

    @Test fun registersExpectedCommandsAndGuide() {
        val description = MuseRoomsRuntime.buildDeviceDescription("test")
        val guide = requireNotNull(description.guide)
        assertTrue(guide.toByteArray(Charsets.UTF_8).size in 1..4096)
        // On a Japanese device the first chat message is longer: the guide must still fit, or the app stops at start.
        for (res in listOf("values", "values-ja")) {
            val xml = java.io.File("src/main/res/$res/strings.xml").readText()
            val first = Regex("<string name=\"chat_first_message\">([^<]*)</string>").find(xml)!!.groupValues[1]
            val localised = guide.replace(ChatTargets.FIRST_MESSAGE, first)
            assertTrue("$res guide is ${localised.toByteArray().size} bytes", localised.toByteArray(Charsets.UTF_8).size <= 4096)
        }
        assertTrue(guide.contains("muserooms.health"))
        assertTrue(guide.contains("sdk_version"))
        assertTrue(guide.contains("sound.play"))

        val names = dummyCommands().map { it.name }.toSet()
        assertEquals(
            setOf(
                "chat.create", "chat.list", "chat.switch", "chat.current",
                "sound.play",
                "sound.speak",
                "muserooms.guide",
                "muserooms.health",
                "muserooms.call",
                "display.card",
                "audio.set_volume",
                "display.set_brightness",
            ),
            names,
        )
        assertFalse("device.health" in names)
    }

    @Test fun guideExplainsVoiceDestinationsAndCreationConsent() {
        val guide = requireNotNull(MuseRoomsRuntime.buildDeviceDescription("test").guide)
        assertTrue(guide.contains("voice and video calls in side chats"))
        for (command in listOf("chat.list", "chat.current", "chat.create", "chat.switch")) {
            assertTrue(guide.contains(command))
        }
        assertTrue(guide.contains(ChatTargets.FIRST_MESSAGE))
        assertTrue(guide.contains("confirmed=true"))
        assertTrue(guide.contains("select=false"))
        assertTrue(guide.contains("reopens=true"))
    }

    @Test fun rejectsInvalidInputsAndUnpairedChanges() {
        for (name in commands) {
            for (value in listOf(null, JSONObject.NULL, "50", true, -1, 0.5, 101)) {
                val failure = expectFailure {
                    MuseRoomsRuntime.executeDeviceCommand(name, JSONObject().put("percent", value))
                }
                assertEquals("invalid_params", failure.code)
                assertEquals("percent must be an integer from 0 to 100", failure.message)
            }
            for (value in listOf(0, 50, 100)) {
                val failure = expectFailure {
                    MuseRoomsRuntime.executeDeviceCommand(name, JSONObject().put("percent", value))
                }
                assertEquals("unpaired", failure.code)
            }
        }
    }

    @Test fun rejectsLegacyDeviceHealthCommandName() {
        val failure = expectFailure { MuseRoomsRuntime.executeDeviceCommand("device.health", JSONObject()) }
        assertEquals("unsupported", failure.code)
    }

    @Test fun healthReportsValidSdkVersionTag() {
        val health = MuseRoomsRuntime.executeDeviceCommand("muserooms.health", JSONObject())
        val sdkVersion = health.getString("sdk_version")
        assertEquals(BuildConfig.MUSE_GADGET_SDK_VERSION, sdkVersion)
        assertTrue("Expected v-prefixed SemVer tag, got $sdkVersion", Regex("^v\\d+\\.\\d+\\.\\d+(-[0-9A-Za-z.]+)?$").matches(sdkVersion))
        assertTrue(health.has("uptime_seconds"))
        assertTrue(health.has("jvm_used_mb"))
        assertTrue(health.has("wake_listening_active"))
        assertTrue(health.has("hardware_mic_muted"))
    }

    @Test fun roundsToNearestDeviceStep() {
        assertEquals(0, MuseRoomsRuntime.levelForPercent(0, 15))
        assertEquals(5, MuseRoomsRuntime.levelForPercent(30, 15))
        assertEquals(15, MuseRoomsRuntime.levelForPercent(100, 15))
        assertEquals(128, MuseRoomsRuntime.levelForPercent(50, 255))
        assertEquals(255, MuseRoomsRuntime.levelForPercent(100, 255))
    }

    @Test fun runtimeSoundPlayerRecoversAfterClose() {
        class FakeSoundPlayer : SoundPlayer, Closeable {
            override var state: SoundPlayer.State = SoundPlayer.State.IDLE
            var playCalls: Int = 0
            var closeCalls: Int = 0

            override val interruptions get() = closeCalls.toLong()
            override suspend fun play(mp3: ByteArray, limitMs: Int, beforeStart: () -> Unit): Int {
                check(state != SoundPlayer.State.CLOSED) { "closed player should not be reused" }
                beforeStart()
                playCalls += 1
                return mp3.size
            }

            override fun close() {
                closeCalls += 1
                state = SoundPlayer.State.CLOSED
            }
        }

        val created = mutableListOf<FakeSoundPlayer>()
        MuseRoomsRuntime.closeSoundPlayer()
        MuseRoomsRuntime.soundPlayerFactory = { FakeSoundPlayer().also { created += it } }
        try {
            assertEquals(SoundPlayer.State.IDLE, MuseRoomsRuntime.runtimeSoundPlayer.state)

            val generation = MuseRoomsRuntime.runtimeSoundPlayer.interruptions
            var started = false
            assertEquals(3, runBlocking {
                MuseRoomsRuntime.runtimeSoundPlayer.play(byteArrayOf(1, 2, 3), 5_000) { started = true }
            })
            assertTrue(started)
            assertEquals(1, created.size)
            assertEquals(1, created[0].playCalls)

            created[0].state = SoundPlayer.State.BUSY
            assertEquals(SoundPlayer.State.BUSY, MuseRoomsRuntime.runtimeSoundPlayer.state)

            MuseRoomsRuntime.closeSoundPlayer()
            assertEquals(generation + 1, MuseRoomsRuntime.runtimeSoundPlayer.interruptions)
            assertEquals(1, created[0].closeCalls)
            assertEquals(SoundPlayer.State.CLOSED, created[0].state)
            assertEquals(SoundPlayer.State.IDLE, MuseRoomsRuntime.runtimeSoundPlayer.state)

            val failure = expectFailure {
                runBlocking {
                    MuseRoomsRuntime.runtimeSoundPlayer.play(byteArrayOf(1), 3_000) {
                        if (generation != MuseRoomsRuntime.runtimeSoundPlayer.interruptions)
                            throw CommandFailure("interrupted", "The call interrupted the download")
                    }
                }
            }
            assertEquals("interrupted", failure.code)
            assertEquals(0, created[1].playCalls)
            assertEquals(2, runBlocking { MuseRoomsRuntime.runtimeSoundPlayer.play(byteArrayOf(4, 5), 3_000) {} })
            assertEquals(2, created.size)
            assertEquals(1, created[1].playCalls)

            created[1].state = SoundPlayer.State.CLOSED
            assertEquals(SoundPlayer.State.IDLE, MuseRoomsRuntime.runtimeSoundPlayer.state)

            assertEquals(1, runBlocking { MuseRoomsRuntime.runtimeSoundPlayer.play(byteArrayOf(6), 1_000) {} })
            assertEquals(3, created.size)
            assertEquals(1, created[2].playCalls)
        } finally {
            MuseRoomsRuntime.closeSoundPlayer()
            MuseRoomsRuntime.soundPlayerFactory = ::AndroidSoundPlayer
        }
    }
}
