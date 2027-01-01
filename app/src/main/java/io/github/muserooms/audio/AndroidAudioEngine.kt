package io.github.muserooms.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import io.github.muserooms.muse.protocol.VoiceCall
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

object EarconPlayer {
    private const val SAMPLE_RATE = VoiceCall.SAMPLE_RATE

    /** Playback volume of the res/raw earcon clips (0.0 to 1.0); the clips are mastered loud. */
    private const val CLIP_VOLUME = 0.4f

    private data class ToneSpec(
        val freqHz: Double,
        val durationMs: Int,
        val startOffsetMs: Int,
        val amplitude: Double,
        val decayRate: Double = 7.5,
    )

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "muserooms-earcon").apply { isDaemon = true }
    }

    private val wakeChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 270,
            tones = listOf(
                ToneSpec(freqHz = 523.25, durationMs = 115, startOffsetMs = 0, amplitude = 0.56, decayRate = 8.0),
                ToneSpec(freqHz = 783.99, durationMs = 185, startOffsetMs = 85, amplitude = 0.62, decayRate = 7.0),
            ),
        )
    }

    private val readyChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 135,
            tones = listOf(
                ToneSpec(freqHz = 1046.50, durationMs = 130, startOffsetMs = 0, amplitude = 0.44, decayRate = 12.0),
            ),
        )
    }

    private val endChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 250,
            tones = listOf(
                ToneSpec(freqHz = 783.99, durationMs = 100, startOffsetMs = 0, amplitude = 0.45, decayRate = 9.0),
                ToneSpec(freqHz = 523.25, durationMs = 165, startOffsetMs = 80, amplitude = 0.48, decayRate = 8.0),
            ),
        )
    }

    /** A 16-bit mono PCM clip and its sample rate, loaded from a WAV in res/raw. */
    private class Clip(val pcm: ByteArray, val sampleRate: Int)

    @Volatile private var connectClip: Clip? = null
    @Volatile private var disconnectClip: Clip? = null

    /**
     * Loads the earcons from res/raw (earcon_connect.wav, earcon_disconnect.wav) when present.
     * Without them the synthesized chimes are used.
     */
    fun loadClips(context: Context) {
        if (connectClip != null) return
        connectClip = loadWav(context, "earcon_connect")
        disconnectClip = loadWav(context, "earcon_disconnect")
    }

    private fun loadWav(context: Context, name: String): Clip? = try {
        val id = context.resources.getIdentifier(name, "raw", context.packageName)
        if (id == 0) null else context.resources.openRawResource(id).use { parseWav(it.readBytes()) }
    } catch (_: Exception) {
        null
    }

    /** Minimal RIFF/WAVE reader: 16-bit PCM, mono. Walks the chunks to find fmt and data. */
    private fun parseWav(bytes: ByteArray): Clip? {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bytes.size < 12 || String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WAVE") return null
        var pos = 12
        var rate = 0
        var channels = 0
        var bits = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = bb.getInt(pos + 4)
            val body = pos + 8
            if (id == "fmt ") {
                channels = bb.getShort(body + 2).toInt()
                rate = bb.getInt(body + 4)
                bits = bb.getShort(body + 14).toInt()
            } else if (id == "data") {
                if (channels != 1 || bits != 16 || rate <= 0) return null
                val len = minOf(size, bytes.size - body)
                return Clip(bytes.copyOfRange(body, body + len), rate)
            }
            pos = body + size + (size and 1)
        }
        return null
    }

    fun playWakeChime() {
        val clip = connectClip
        if (clip != null) playPcmAsync(clip.pcm, clip.sampleRate, CLIP_VOLUME) else playPcmAsync(wakeChimePcm)
    }

    /** Silent when the connect earcon is used: it already played at the wake word. */
    fun playReadyChime() {
        if (connectClip == null) playPcmAsync(readyChimePcm)
    }

    /** One short note: something was taken, go on. */
    fun playStepChime() = playPcmAsync(readyChimePcm, volume = 0.6f)

    fun playEndChime() {
        val clip = disconnectClip
        if (clip != null) playPcmAsync(clip.pcm, clip.sampleRate, CLIP_VOLUME) else playPcmAsync(endChimePcm)
    }

    /** Length of the wake earcon, for muting the microphone while it plays. */
    fun wakeChimeDurationMs(): Long {
        val clip = connectClip ?: return 270L
        return (clip.pcm.size / 2L) * 1000L / clip.sampleRate
    }

    private fun synthesize(totalDurationMs: Int, tones: List<ToneSpec>): ByteArray {
        val totalSamples = (SAMPLE_RATE * totalDurationMs) / 1000
        val mix = DoubleArray(totalSamples)
        for (tone in tones) {
            val startIdx = (SAMPLE_RATE * tone.startOffsetMs) / 1000
            val lenSamples = (SAMPLE_RATE * tone.durationMs) / 1000
            val attackSamples = ((SAMPLE_RATE * 8) / 1000).coerceAtLeast(1)
            val releaseSamples = ((SAMPLE_RATE * 18) / 1000).coerceAtLeast(1)
            for (i in 0 until lenSamples) {
                val outIdx = startIdx + i
                if (outIdx >= totalSamples) break
                val t = i.toDouble() / SAMPLE_RATE
                val attack = if (i < attackSamples) {
                    0.5 * (1.0 - cos(PI * i / attackSamples))
                } else {
                    1.0
                }
                val rem = lenSamples - 1 - i
                val release = if (rem < releaseSamples) {
                    0.5 * (1.0 - cos(PI * rem / releaseSamples))
                } else {
                    1.0
                }
                val env = attack * release * exp(-tone.decayRate * t)
                val wave = 0.82 * sin(2.0 * PI * tone.freqHz * t) +
                    0.18 * sin(2.0 * PI * (tone.freqHz * 2.0) * t)
                mix[outIdx] += tone.amplitude * env * wave
            }
        }
        val bytes = ByteArray(totalSamples * 2)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalSamples) {
            val clamped = mix[i].coerceIn(-0.95, 0.95)
            bb.putShort((clamped * 32767.0).roundToInt().toShort())
        }
        return bytes
    }

    private fun playPcmAsync(pcm: ByteArray, sampleRate: Int = SAMPLE_RATE, volume: Float = 1f) {
        executor.execute {
            var track: AudioTrack? = null
            try {
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            // With Muse's voice, on its own stream: the call may turn the music down.
                            .setUsage(io.github.muserooms.talk.VoiceOutput.usage)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.setVolume(volume)
                track.play()
                val durationMs = (pcm.size / 2L) * 1000L / sampleRate
                Thread.sleep(durationMs + 90L)
            } catch (_: Exception) {
            } finally {
                try {
                    track?.stop()
                } catch (_: Exception) {
                }
                try {
                    track?.release()
                } catch (_: Exception) {
                }
            }
        }
    }
}

