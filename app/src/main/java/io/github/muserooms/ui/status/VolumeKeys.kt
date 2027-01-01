package io.github.muserooms.ui.status

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager

/** The volume keys and changes of the volume from elsewhere, shown on [hud] without Android's panel. */
internal class VolumeKeys(private val context: Context, private val hud: VolumeHud) {
    private val changed = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return
            show()
        }
    }

    fun listen() { context.registerReceiver(changed, IntentFilter("android.media.VOLUME_CHANGED_ACTION")) }

    fun stopListening() { runCatching { context.unregisterReceiver(changed) } }

    /** A volume key: [up] or down. */
    fun press(up: Boolean) {
        context.getSystemService(AudioManager::class.java)?.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
            0,
        )
        show()
    }

    private fun show() {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        hud.show(cur.toFloat() / max)
    }
}
