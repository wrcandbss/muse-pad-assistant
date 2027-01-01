package io.github.muserooms.command

import io.github.muserooms.muse.protocol.LinkSession
import io.github.muserooms.service.MuseRoomsRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeaturesTest {
    @Test fun everyTopicHasAGuideOfItsOwn() {
        assertEquals(emptyList<String>(), Features.topics)
        assertEquals(Features.topics.size, Features.topics.map { Features.guide(it) }.distinct().size)
        assertTrue(Features.topics.all { Features.guide(it)!!.isNotBlank() })
        assertNull(Features.guide("nothing"))
    }

    /** Otherwise Muse could not find a guide: the index in the device's guide names each one. */
    @Test fun theDeviceGuideNamesEveryTopic() {
        val index = MuseRoomsRuntime.buildDeviceDescription("test").guide!!
        for (topic in Features.topics) assertTrue(topic, index.contains("\n- $topic: "))
    }

    /** No two features may claim the same command. */
    @Test fun commandNamesAreUnique() {
        val session = LinkSession(noiseHost = "localhost", vmId = "vm", vmAuthToken = "token", device = MuseRoomsRuntime.buildDeviceDescription("test"))
        val names = Features.all.flatMap { it.commands(FeatureScope(session, {}, { null })) }.map { it.name }
        assertEquals(names.distinct(), names)
    }
}
