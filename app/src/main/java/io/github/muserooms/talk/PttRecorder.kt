package io.github.muserooms.talk

import android.util.Log
import io.github.muserooms.muse.audio.AndroidMic24kCapture
import io.github.muserooms.muse.protocol.VoiceCall
import io.github.muserooms.muse.protocol.VoicePcmSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Buffers 24 kHz mono PCM frames while the hardware key is held down, freeing the microphone
 * immediately on release so short pauses mid-utterance never trigger premature server VAD.
 */
internal class PttRecorder(
    private val scope: CoroutineScope,
    private val deviceRate: () -> Int,
) {
    private val lock = Any()
    private val frames = ArrayList<ByteArray>(256)
    private var capture: AndroidMic24kCapture? = null
    private var job: Job? = null
    private var startedAtMs = 0L

    @Volatile var isCapturing: Boolean = false
        private set

    fun start(onProgress: (rms: Int, durationMs: Long) -> Unit) {
        stopAndDiscard()
        synchronized(lock) {
            frames.clear()
            startedAtMs = System.currentTimeMillis()
            isCapturing = true
        }
        job = scope.launch(Dispatchers.IO) {
            var mic: AndroidMic24kCapture? = null
            try {
                mic = AndroidMic24kCapture(deviceRate = deviceRate())
                synchronized(lock) {
                    if (!isCapturing) {
                        mic.close()
                        return@launch
                    }
                    capture = mic
                }
                while (isActive && isCapturing) {
                    val frame = mic.nextFrame() ?: break
                    val totalFrames = synchronized(lock) {
                        if (!isCapturing) return@launch
                        if (frames.size < MAX_FRAMES) {
                            frames.add(frame)
                        }
                        frames.size
                    }
                    onProgress(pcmRms(frame), totalFrames * VoiceCall.FRAME_MS)
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                Log.w(TAG, "PTT mic capture error: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                try {
                    mic?.close()
                } catch (_: Exception) {
                }
                synchronized(lock) {
                    if (capture === mic) capture = null
                }
            }
        }
    }

    fun finishAndTake(): List<ByteArray> {
        val taken: List<ByteArray>
        val micToClose: AndroidMic24kCapture?
        val jobToCancel: Job?
        synchronized(lock) {
            isCapturing = false
            taken = if (frames.isEmpty()) emptyList() else ArrayList(frames)
            frames.clear()
            micToClose = capture
            capture = null
            jobToCancel = job
            job = null
        }
        try {
            micToClose?.close()
        } catch (_: Exception) {
        }
        jobToCancel?.cancel()
        return taken
    }

    fun stopAndDiscard() {
        val micToClose: AndroidMic24kCapture?
        val jobToCancel: Job?
        synchronized(lock) {
            isCapturing = false
            frames.clear()
            micToClose = capture
            capture = null
            jobToCancel = job
            job = null
        }
        try {
            micToClose?.close()
        } catch (_: Exception) {
        }
        jobToCancel?.cancel()
    }

    private companion object {
        const val TAG = "MuseRoomsPtt"
        const val MAX_FRAMES = 3000 // ~60 s at 20 ms/frame
    }
}

/**
 * Feeds captured PTT PCM frames to [VoiceCall] as fast as the transport drains them, then keeps
 * streaming silent 20 ms frames so server VAD sees end-of-speech cleanly without needing the mic open.
 */
internal class PttPcmSource(
    private val frames: List<ByteArray>,
    private val active: () -> Boolean,
) : VoicePcmSource {
    private var index = 0
    private val silence = ByteArray(VoiceCall.FRAME_BYTES)

    override val realtime: Boolean get() = index >= frames.size
    override val inputLatencyMs: Long get() = 0L
    override val wakePreRollBytes: Int? get() = null

    override suspend fun nextFrame(): ByteArray? {
        if (!active()) return null
        if (index < frames.size) {
            return frames[index++]
        }
        delay(VoiceCall.FRAME_MS)
        return if (active()) silence else null
    }
}

private fun pcmRms(pcm: ByteArray): Int {
    if (pcm.size < 2) return 0
    var sum = 0.0
    var i = 0
    val samples = pcm.size / 2
    while (i + 1 < pcm.size) {
        val lo = pcm[i].toInt() and 0xFF
        val hi = pcm[i + 1].toInt() shl 8
        val s = (hi or lo).toShort().toDouble()
        sum += s * s
        i += 2
    }
    return sqrt(sum / samples).toInt()
}
