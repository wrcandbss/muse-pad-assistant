package io.github.muserooms.talk

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Plays Muse's voice and chimes through Android's standard media stream (`USAGE_MEDIA`)
 * so physical volume keys and system media sliders control call volume directly on phones and tablets.
 */
internal object VoiceOutput {
    @Volatile var usage = AudioAttributes.USAGE_MEDIA
        private set

    /** Muse's volume is apart from the music's. */
    val apart: Boolean get() = usage == AudioAttributes.USAGE_VOICE_COMMUNICATION

    fun choose(context: Context) {
        val outputs = context.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
        usage = usageFor(outputs.map { it.type }, context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY))
    }

    fun usageFor(@Suppress("UNUSED_PARAMETER") outputs: List<Int>, @Suppress("UNUSED_PARAMETER") phone: Boolean): Int =
        AudioAttributes.USAGE_MEDIA
}
