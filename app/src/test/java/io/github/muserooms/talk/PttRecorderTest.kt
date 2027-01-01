package io.github.muserooms.talk

import io.github.muserooms.muse.protocol.VoiceCall
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PttRecorderTest {
    @Test fun bufferedFramesBurstBeforeRealtimeSilenceAndStopOnInactive() = runBlocking {
        val f1 = byteArrayOf(1, 2, 3, 4)
        val f2 = byteArrayOf(5, 6, 7, 8)
        var running = true
        val source = PttPcmSource(listOf(f1, f2)) { running }

        assertFalse(source.realtime)
        assertArrayEquals(f1, source.nextFrame())
        assertFalse(source.realtime)
        assertArrayEquals(f2, source.nextFrame())
        assertTrue(source.realtime)

        val tail = source.nextFrame()!!
        assertEquals(VoiceCall.FRAME_BYTES, tail.size)
        assertTrue(tail.all { it == 0.toByte() })

        running = false
        assertNull(source.nextFrame())
    }

    @Test fun emptyBufferStartsInRealtimeAndStopsImmediatelyWhenInactive() = runBlocking {
        val source = PttPcmSource(emptyList()) { false }
        assertTrue(source.realtime)
        assertNull(source.nextFrame())
    }
}
