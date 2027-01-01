package io.github.muserooms.talk

import android.os.SystemClock
import android.util.Log
import io.github.muserooms.link.LinkCoordinator
import io.github.muserooms.link.OwnedControlSession
import io.github.muserooms.link.vmIdFor
import io.github.muserooms.muse.protocol.CallSilenceTimer
import io.github.muserooms.muse.protocol.LinkSession
import io.github.muserooms.muse.protocol.RealtimeCall
import io.github.muserooms.muse.protocol.VoiceCall
import io.github.muserooms.muse.protocol.VoicePcmSink
import io.github.muserooms.muse.protocol.VoicePcmSource
import io.github.muserooms.muse.rtc.VideoCall
import io.github.muserooms.muse.rtc.VideoH264Sink
import io.github.muserooms.service.CallDiagnostics
import io.github.muserooms.service.CallPhase
import io.github.muserooms.service.MuseRoomsUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The conversation of [request] from the connection to the last word: over the connection made ahead, or a fresh one. */
internal class CallTalk(
    private val request: CallRequest,
    /** The app's own scope: what is asked for in the talk goes on when the talk is over. */
    private val appScope: CoroutineScope,
    private val _state: MutableStateFlow<MuseRoomsUiState>,
    private val calls: ActiveCall,
    private val links: LinkCoordinator,
    private val controlLink: () -> OwnedControlSession?,
    private val ends: EndCallSender,
    private val device: CallDevice,
    private val words: Words,
    private val newSessions: (CallRequest) -> FreshSessions,
    private val newCall: (CallSetup) -> RealtimeCall,
    private val resetVideo: () -> Unit,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
) : Conversation.Talk {
    /** What the owner's words do besides the talk with Muse. */
    interface Words {
        /** They ask for another chat; true when the conversation moves there. */
        fun changeChat(said: String): Boolean
        /** The answer to Muse's call: yes, no, or null when they do not say which. */
        fun answerMuse(yes: Boolean?, callGen: Long)
        fun hangUp(reason: String)
    }

    /** The parts that stay the same when the connection is opened again. */
    private class Media(
        val source: VoicePcmSource,
        val sink: VoicePcmSink,
        val silenceTimer: CallSilenceTimer,
        val events: CallCoordinator,
        val video: Boolean,
    )

    private val callGen = request.gen
    private val ownerKey = request.ownerKey
    private val callStartMs = elapsedMs()
    private var speaker: CallDevice.Speaker? = null
    private var mic: CallDevice.Mic? = null
    private var loudVoice: LoudVoice? = null
    private var voiceLinkStop: CompletableDeferred<Unit>? = null
    private var admissionSent = false

    override suspend fun run(scope: CoroutineScope) {
        val sessions = newSessions(request)
        ends.flush(ownerKey)
        if (!calls.isOn(callGen)) return
        val media = openMedia() ?: return

        val prewarmed = links.takePrewarmedVoiceLink(ownerKey, controlLink().vmIdFor(ownerKey))
        if (prewarmed == null) {
            talkFresh(scope, sessions, allowCache = true, media) {
                Log.i(TAG, "startVoiceCall: fresh Noise transport ready in ${elapsedMs() - callStartMs}ms (video=${media.video})")
            }
            return
        }
        voiceLinkStop = prewarmed.stopSignal
        Log.i(TAG, "startVoiceCall: fast-path prewarmed Noise session (${elapsedMs() - callStartMs}ms, video=${media.video})")
        try {
            runOnSession(prewarmed.session, media)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (admissionSent || !calls.isOn(callGen)) throw e
            Log.w(TAG, "Prewarmed transport failed before admission, reopening")
            calls.disconnect(callGen)
            voiceLinkStop?.complete(Unit)
            voiceLinkStop = null
            links.cachedVmTarget = null
            talkFresh(scope, sessions, allowCache = false, media)
        }
    }

    private suspend fun talkFresh(scope: CoroutineScope, sessions: FreshSessions, allowCache: Boolean, media: Media, onReady: () -> Unit = {}) {
        val fresh = sessions.open(scope, allowCache) ?: run {
            CallDiagnostics.note("call not connected")
            Log.i(TAG, "Call ended before Muse answered: ${_state.value.errorMessage.ifEmpty { "no reason shown" }}")
            return
        }
        voiceLinkStop = fresh.second
        onReady()
        runOnSession(fresh.first, media)
    }

    /** The speaker, the microphone and what follows the events; null when the call was hung up meanwhile. */
    private fun openMedia(): Media? {
        val createdSpeaker = device.openSpeaker()
        val pttFrames = request.pttFrames
        val createdMic = if (pttFrames != null) {
            CallDevice.Mic(PttPcmSource(pttFrames) { calls.isOn(callGen) }, java.io.Closeable {})
        } else {
            try {
                device.openMic()
            } catch (e: Exception) {
                createdSpeaker.closer.close()
                throw e
            }
        }
        if (!calls.choose(
                callGen,
                on = {
                    speaker = createdSpeaker
                    mic = createdMic
                },
                off = {
                    createdMic.closer.close()
                    createdSpeaker.closer.close()
                },
            )
        ) return null
        // On a phone too: beside the chimes and the media the voice is quiet as it comes.
        val louder = LoudVoice(createdSpeaker.sink).also { loudVoice = it }

        val startMuteUntil = if (pttFrames != null) 0L else request.startedAt + device.startSoundMs()
        val pcmSource = CallInput(createdMic.source, { calls.isOn(callGen) }, startMuteUntil, elapsedMs)
        val silenceTimer = silenceTimer()
        calls.silenceTimer = silenceTimer
        val events = events(silenceTimer, pcmSource, ptt = pttFrames != null)

        // Muse's first words come on the voice call, which can ask for them.
        // The call that hears the answer to Muse's call is voice only: it reads the owner's words.
        val useVideoCall = pttFrames == null && _state.value.videoCallEnabled && !request.greeting && !request.answering && !_state.value.museCalling
        resetVideo()
        return Media(pcmSource, louder, silenceTimer, events, useVideoCall)
    }

    private fun silenceTimer(): CallSilenceTimer {
        val (firstMs, talkMs, questionMs) = SILENCE_WAITS[_state.value.silenceLength.coerceIn(0, 2)]
        return CallSilenceTimer(firstMs, talkMs, questionMs) { seconds ->
            if (calls.isOn(callGen)) {
                // While Muse's call waits for the answer, its own answer time rules: no countdown.
                val shown = if (_state.value.museCalling) 0 else seconds
                _state.update { if (calls.isOn(callGen)) it.copy(hangupSeconds = shown) else it }
                Log.i(TAG, "Silence countdown: $seconds")
            }
        }
    }

    private fun events(silenceTimer: CallSilenceTimer, pcmSource: CallInput, ptt: Boolean) = CallCoordinator(
        _state, { calls.isOn(callGen) }, silenceTimer,
        onEndWord = { appScope.launch { words.hangUp("end_word") } },
        onQuickAction = { false },
        onChatWords = words::changeChat,
        onTalk = {},
        onMoreSaid = {},
        onMuseAnswer = { yes -> appScope.launch { if (calls.isOn(callGen)) words.answerMuse(yes, callGen) } },
    ) {
        if (!ptt) {
            pcmSource.muteUntil(elapsedMs() + READY_CHIME_MUTE_MS)
            device.playReady()
        }
    }

    private suspend fun runOnSession(session: LinkSession, media: Media) {
        if (!calls.isOn(callGen)) return
        val control = controlLink()
        check(control == null || control.ownerKey == ownerKey && control.session.vmId == session.vmId) {
            "Call aborted because connection target changed"
        }
        if (request.threadId == null && request.destination != null) {
            check(request.chats?.vmId == session.vmId) { "Call aborted because chat destination Muse changed" }
        }
        val call = newCall(CallSetup(
            session, request.pairing.nodeId, request.destination, media.video, request.greeting, media.silenceTimer, media.events,
            onCleanupFailed = { id, body -> ends.enqueue(ownerKey, session.vmId, id, body) },
        ))
        if (!calls.connect(callGen, call)) return
        val thread = CallThread(
            session = { controlLink()?.takeIf { it.ownerKey == ownerKey && it.session.vmId == session.vmId }?.session },
            speaking = { _state.value.callPhase == CallPhase.SPEAKING },
        ) { m ->
            calls.isOn(callGen) && !_state.value.museCalling && media.events.onMessage(m)
        }
        val following = appScope.launch { thread.follow(request.destination) }
        val reason = try {
            call.run(media.source, VoiceLevel.Tap(media.sink))
        } finally {
            following.cancel()
            admissionSent = call.admissionSent
        }
        CallDiagnostics.record("call", reason)
    }

    override fun close() {
        voiceLinkStop?.complete(Unit)
        try {
            mic?.closer?.close()
        } catch (_: Exception) {
        }
        try {
            speaker?.closer?.close()
            loudVoice?.ended()
        } catch (_: Exception) {
        }
    }

    internal companion object {
        private const val TAG = "MuseRooms"
        private const val READY_CHIME_MUTE_MS = 190L

        /**
         * The longest a call runs (the official SDK uses 5 minutes). The silence timeout ends a quiet
         * call long before this; the limit only stops one that never goes quiet.
         */
        const val CALL_LIMIT_SEC = 1800.0

        /** Silence waits per length choice: before the first words, after talk, after a question. */
        private val SILENCE_WAITS = listOf(
            // The first wait stays above the 5 s countdown, or the countdown would show the moment a call opens.
            Triple(7_000L, 10_000L, 20_000L),
            Triple(7_000L, 15_000L, 30_000L),
            Triple(14_000L, 30_000L, 60_000L),
        )
    }
}

/** What a call with Muse is opened with. */
internal class CallSetup(
    val session: LinkSession,
    val deviceId: String,
    val threadId: String?,
    val video: Boolean,
    val greeting: Boolean,
    val silenceTimer: CallSilenceTimer,
    val events: CallCoordinator,
    /** Muse did not confirm the end of the call: its number and what to send again. */
    val onCleanupFailed: (String, ByteArray) -> Unit,
) {
    /** The SDK's call: with Muse's picture on [videoSink], or by voice only. */
    fun open(videoSink: VideoH264Sink): RealtimeCall = if (video) {
        VideoCall(
            session = session,
            deviceId = deviceId,
            videoSink = videoSink,
            threadId = threadId,
            halfDuplex = true,
            silenceTimer = silenceTimer,
            overallTimeoutSec = CallTalk.CALL_LIMIT_SEC,
            onRemoteCleanupFailed = onCleanupFailed,
            onEvent = events::onVideo,
        )
    } else {
        VoiceCall(
            holdMicDuringReply = true, // Room sounds between two sentences would cut Muse off.
            session = session,
            deviceId = deviceId,
            threadId = threadId,
            screen = true,
            halfDuplex = true,
            silenceTimer = silenceTimer,
            greeting = greeting,
            overallTimeoutSec = CallTalk.CALL_LIMIT_SEC,
            onRemoteCleanupFailed = onCleanupFailed,
            onEvent = events::onVoice,
        )
    }
}
