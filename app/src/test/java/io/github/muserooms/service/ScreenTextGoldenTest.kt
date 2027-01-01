package io.github.muserooms.service

import io.github.muserooms.command.DeviceGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks that [DeviceGuide] advertises the active voice-assistant tool contract cleanly. */
class ScreenTextGoldenTest {
    @Test fun deviceGuideDescribesActiveCommands() {
        val desc = DeviceGuide.description("node-1", "hi")
        assertEquals("node-1", desc.nodeId)
        assertEquals("MuseRooms", desc.displayName)
        assertEquals("muserooms-android", desc.modelId)
        val guide = desc.guide.orEmpty()
        for (command in listOf("chat.list", "chat.switch", "chat.current", "chat.create", "muserooms.health", "sound.play", "sound.speak", "audio.set_volume", "display.set_brightness")) {
            assertTrue("guide should mention $command", command in guide)
        }
    }
}
