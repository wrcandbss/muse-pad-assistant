package io.github.muserooms.talk

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceOutputTest {
    @Test
    fun alwaysUsesMediaStreamSoDeviceVolumeKeysControlCalls() {
        assertEquals(
            AudioAttributes.USAGE_MEDIA,
            VoiceOutput.usageFor(listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER), phone = false),
        )
        assertEquals(
            AudioAttributes.USAGE_MEDIA,
            VoiceOutput.usageFor(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER), phone = true),
        )
        assertEquals(
            AudioAttributes.USAGE_MEDIA,
            VoiceOutput.usageFor(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER), phone = false),
        )
    }
}
