package io.github.muserooms.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import io.github.muserooms.R
import io.github.muserooms.admin.PreviewLocale
import io.github.muserooms.audio.EarconPlayer
import io.github.muserooms.command.CommandPermissions
import io.github.muserooms.command.DeviceCommandHandler
import io.github.muserooms.command.DeviceGuide
import io.github.muserooms.command.Features
import io.github.muserooms.command.MuseCommands
import io.github.muserooms.command.matchesPairing
import io.github.muserooms.command.oneRound
import io.github.muserooms.input.KeyBinding
import io.github.muserooms.link.AvatarRounds
import io.github.muserooms.link.BlePairingRadio
import io.github.muserooms.link.LinkCoordinator
import io.github.muserooms.link.MuseLink
import io.github.muserooms.link.NetworkReturn
import io.github.muserooms.link.OwnerData
import io.github.muserooms.link.Pairing
import io.github.muserooms.link.SavedOwner
import io.github.muserooms.muse.audio.SoundPlayer
import io.github.muserooms.muse.protocol.AndroidKeystoreSealer
import io.github.muserooms.muse.protocol.Command
import io.github.muserooms.muse.protocol.DeviceDescription
import io.github.muserooms.muse.protocol.GadgetService
import io.github.muserooms.muse.protocol.GadgetStateStore
import io.github.muserooms.muse.protocol.LinkSession
import io.github.muserooms.muse.protocol.ServiceEvent
import io.github.muserooms.muse.protocol.ServicePolicy
import io.github.muserooms.muse.protocol.WaitReason
import io.github.muserooms.muse.rtc.VideoCall
import io.github.muserooms.screen.readScreenGeometry
import io.github.muserooms.talk.ActiveCall
import io.github.muserooms.talk.AndroidCallDevice
import io.github.muserooms.talk.CallFailure
import io.github.muserooms.talk.CallFailures
import io.github.muserooms.talk.CallRequest
import io.github.muserooms.talk.CallTalk
import io.github.muserooms.talk.ChatAction
import io.github.muserooms.talk.ChatByWords
import io.github.muserooms.talk.ChatCommands
import io.github.muserooms.talk.ChatController
import io.github.muserooms.talk.ChatFile
import io.github.muserooms.talk.ChatMove
import io.github.muserooms.talk.ChatMoveRoom
import io.github.muserooms.talk.ChatTargets
import io.github.muserooms.talk.Conversation
import io.github.muserooms.talk.EndCallSender
import io.github.muserooms.talk.FreshSessions
import io.github.muserooms.talk.LiveVideo
import io.github.muserooms.talk.MuseRing
import io.github.muserooms.talk.MuseSound
import io.github.muserooms.talk.MuseSpeech
import io.github.muserooms.talk.MuseVoice
import io.github.muserooms.talk.PttRecorder
import io.github.muserooms.talk.VmSessions
import io.github.muserooms.talk.VoiceOutput
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

@SuppressLint("StaticFieldLeak")
object MuseRoomsRuntime {
    private const val TAG = "MuseRooms"
    private val runtimeExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Unhandled background coroutine exception", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + runtimeExceptionHandler)
    private val _state = MutableStateFlow(MuseRoomsUiState())
    val state: StateFlow<MuseRoomsUiState> = _state.asStateFlow()
    internal val commandPermissions = CommandPermissions()

    private var appContext: Context? = null

    private fun mainChatNames(): Set<String> =
        setOfNotNull(appContext?.getString(R.string.chat_main), appContext?.getString(R.string.chat_main_full))

    private var store: GadgetStateStore? = null
    private var storeDir: File? = null

    private val sound = MuseSound({ isCallActive }, MuseVoice) { appContext }
    internal var soundPlayerFactory: () -> SoundPlayer by sound::newPlayer
    internal val runtimeSoundPlayer: SoundPlayer get() = sound.player
    internal fun closeSoundPlayer() = sound.close()

    /** The answer button on Muse's call: a conversation where Muse speaks first. */
    fun answerMuseCall() = ring.accept()
    /** The decline button on Muse's call. */
    fun declineMuseCall() = ring.decline()

    /** What Muse said and wrote in the conversation that is open now. */
    internal fun conversationLines(): List<String> = _state.value.let { st ->
        if (st.callPhase == CallPhase.IDLE) emptyList() else st.transcriptText.split("\n\n").filter { it.isNotBlank() && !it.startsWith(USER_LINE) }
    }
    internal val conversationOpen: Boolean get() = _state.value.callPhase != CallPhase.IDLE

    private val calls = ActiveCall()
    private val texts = AppTexts { appContext }
    private val ownerData = OwnerData(_state)
    private val speech: MuseSpeech = MuseSpeech(_state, sound, MuseVoice, { appContext }, { isCallActive })

    private val links = LinkCoordinator(
        scope, { store }, { _state.value.linkConnected }, { isCallActive },
        { network.isOnline() }, ::buildDeviceDescription,
    )

    private val video = LiveVideo(_state) { isCallActive }
    private val callDevice = AndroidCallDevice { appContext }
    private val pttRecorder = PttRecorder(scope) { callDevice.inputRate() }
    @Volatile private var pttHoldActive = false
    @Volatile private var pttSawSpeaking = false
    private var pttAutoHangupJob: Job? = null

    private val endCalls: EndCallSender = EndCallSender(scope, _state, { store }, { link.control }, texts, { link.reconnect() })

    internal val link: MuseLink = MuseLink(scope, _state, this, { store }, { storeDir }, links, endCalls, texts, linkRoom())
    private val network: NetworkReturn = NetworkReturn(scope, _state, texts, { appContext }, link)
    private val avatars = AvatarRounds(scope, _state, this, { store }, { storeDir }, { appContext != null }, link)

    private val conversation: Conversation = Conversation(scope, _state, calls, { store }, conversationRoom(), callDevice,
        endCalls, texts, { video.decoder.resetSession() }, ::callTalk)

    private val ring: MuseRing = MuseRing(scope, _state, calls, ringRoom())

    private fun linkRoom(): MuseLink.Room = object : MuseLink.Room {
        override val inCall get() = isCallActive
        override val started get() = appContext != null
        override fun newService(store: GadgetStateStore, onEvent: (ServiceEvent) -> Unit) = gadgetService(store, onEvent)
        override fun closeSoundPlayer() = this@MuseRoomsRuntime.closeSoundPlayer()
        override fun clearWifiWarning() = network.clearWarning()
        override fun serviceWaits(reason: WaitReason) = network.serviceWaits(reason)
        override fun mainChatNames() = this@MuseRoomsRuntime.mainChatNames()
        override fun savedPinned(ownerKey: String) = ""
        override fun connected(session: LinkSession, ownerKey: String) { avatars.fetch() }
        override fun unpaired(hangupReason: String, message: String) = pairing.unpaired(hangupReason, message)
    }

    /** The SDK's connection service with this app's commands and policy. */
    private fun gadgetService(st: GadgetStateStore, onEvent: (ServiceEvent) -> Unit) = GadgetService(
        st,
        // The service fills in each pairing's node id.
        buildDeviceDescription(nodeId = ""),
        commands = { owner -> commands.build(this, owner.pairingId, sound.player) },
        onEvent = onEvent,
        policy = ServicePolicy(
            // The VM is left to sleep; a call or a due notice wakes it on purpose.
            wakeUnreachableVm = false,
            skipSuspendedVm = true,
            isNetworkAvailable = network::isOnline,
        ),
        onCommandEvent = CallDiagnostics::record,
        // Crash reports stay off: none are recorded or sent unless the owner opts in.
    )

    private fun conversationRoom(): Conversation.Room = object : Conversation.Room {
        override fun refused() { _talkRefused.tryEmit(Unit) }
        override fun retryLink() = link.retryNow()
        override fun silence() { speech.stop(); sound.close() }
        override fun failed(request: CallRequest, failure: CallFailure) = failures.failed(request, failure)
        override fun prepareNext(delayMs: Long) = resumeAfterCall(delayMs)
    }

    private fun ringRoom(): MuseRing.Room = object : MuseRing.Room {
        override fun startTalk(greeting: Boolean, answering: Boolean) = startVoiceCall(greeting = greeting, answering = answering)
        override fun hangUp(reason: String, expectedCall: Long?, chime: Boolean) = hangupCall(reason, expectedCall, chime)
        override fun stopVoice() = speech.stop()
    }

    private fun callWords(): CallTalk.Words = object : CallTalk.Words {
        override fun changeChat(said: String) = chatByWords.take(said)
        override fun answerMuse(yes: Boolean?, callGen: Long) = ring.answered(yes, callGen)
        override fun hangUp(reason: String) = hangupCall(reason)
    }

    private fun callTalk(request: CallRequest): Conversation.Talk = CallTalk(
        request, scope, _state, calls, links, { link.control }, endCalls, callDevice, callWords(),
        newSessions = ::vmSessions, newCall = { it.open(video.decoder) }, resetVideo = { video.decoder.resetSession() },
    )

    private fun vmSessions(request: CallRequest): FreshSessions = VmSessions(
        request, _state, calls, links, { link.control }, texts, network::isOnline,
        refreshToken = { link.rotateToken(it).first }, retryLink = link::retryNow,
    )

    private val isCallActive: Boolean
        get() = calls.active

    fun initialize(context: Context) {
        val ctx = context.applicationContext
        var ownerLeft = false
        synchronized(this) {
            if (appContext == null) {
                ownerLeft = ownerData.unfinished(ctx)
                // A debug build may show another language for screenshots (ACTION_PREVIEW_LOCALE).
                appContext = PreviewLocale.wrap(ctx)
                // Before anything tells Muse about the screen: the briefs and guides use its size.
                readScreenGeometry(ctx)
                KeyBinding.load(ctx)
                EarconPlayer.loadClips(ctx)
                Features.all.forEach { it.load(ctx) }
                VoiceOutput.choose(ctx)
                network.watch(ctx)
                scope.launch {
                    _state.collect {
                        oneRound(TAG, "following the conversation") {
                            followPttLifecycle(it)
                            // A Wi-Fi kick held back by a call runs once the call is over.
                            if (network.kickPending && it.callPhase == CallPhase.IDLE) network.tryKick()
                        }
                    }
                }
                val dir = File(ctx.filesDir, "musegadget")
                storeDir = dir
                // Secrets sealed before the app was renamed move to the new key first.
                SecretKeyMove.run(dir)
                // What Muse made for this owner goes when the pairing does, so the next owner never sees it.
                store = GadgetStateStore(
                    dir,
                    ownerData = OwnerData.files(ctx.filesDir),
                    // The SDK token and the device's tokens stay encrypted on disk, with a key kept in Android Keystore.
                    sealer = AndroidKeystoreSealer(SecretKeyMove.ALIAS),
                    onOwnerGone = {
                        ownerData.begin(ctx)
                        scope.launch { ownerData.forget(ctx) }
                    },
                )
            }
        }
        refreshStateFromDisk()
        callPrefs()?.getInt("silence_length", 1)?.let { v -> _state.update { it.copy(silenceLength = v) } }
        // Killed in the middle of it: the last owner's data goes now, once the features know where theirs is.
        if (ownerLeft) scope.launch { ownerData.forget(ctx) }
        ensureBackgroundLoops()
    }

    internal fun onConfigurationChanged() = refreshStateFromDisk()

    fun refreshPermissions() {
        val ctx = appContext ?: return
        val hasMic = ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        _state.update { it.copy(hasMicPermission = hasMic) }
    }

    fun attachVideoSurface(surface: Surface?) {
        video.decoder.attachSurface(surface)
        if (surface != null) {
            (calls.session as? VideoCall)?.requestKeyframe()
        }
    }

    fun toggleVideoCallMode() {
        _state.update { it.copy(videoCallEnabled = !it.videoCallEnabled) }
    }

    internal fun attachStoreForTest(
        testStore: GadgetStateStore?,
        testStoreDir: File? = null,
        initialState: MuseRoomsUiState? = null,
    ) {
        closeSoundPlayer()
        link.stopService()
        avatars.forget()
        links.clearPrewarmedVoiceLink(clearVmCache = true)
        endCalls.clear()
        link.forget()
        calls.forgetOwner()
        store = testStore
        storeDir = testStoreDir
        if (initialState != null) {
            _state.value = initialState
        }
    }

    private val savedOwner = SavedOwner(_state, { store }, { storeDir }, texts, ::micAllowed, { link.isLive(it) }, ::mainChatNames)

    fun refreshStateFromDisk() = savedOwner.show()

    private fun micAllowed(): Boolean? = appContext?.let {
        it.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private val pairing: Pairing = Pairing(
        scope, _state, { store }, { storeDir ?: appContext?.let { File(it.filesDir, "musegadget") } },
        calls, link, links, endCalls, avatars, savedOwner, texts,
        object : Pairing.Room {
            override fun closeSoundPlayer() = sound.close()
            override fun hangUp(reason: String) = hangupCall(reason)
        },
        BlePairingRadio({ appContext }, { store }),
    )

    internal fun tokenChangesOwner(pairedHint: String, newToken: String) = pairing.tokenChangesOwner(pairedHint, newToken)
    fun setSdkToken(rawToken: String): Result<Unit> = pairing.setToken(rawToken)
    fun openSetupStep(step: Int?) = pairing.openSetupStep(step)
    fun startBlePairing(timeoutSec: Int = 600, force: Boolean = false) = pairing.window.open(timeoutSec, force)
    fun stopBlePairing() = pairing.window.stop()

    private fun callPrefs() = appContext?.getSharedPreferences("call", Context.MODE_PRIVATE)

    fun setSilenceLength(length: Int) {
        val v = length.coerceIn(0, 2)
        callPrefs()?.edit()?.putInt("silence_length", v)?.apply()
        _state.update { it.copy(silenceLength = v) }
    }

    /** A call was refused because Muse is unreachable; the screen flashes red. */
    private val _talkRefused = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val talkRefused: kotlinx.coroutines.flow.SharedFlow<Unit> = _talkRefused

    /** A message with a file to the chat this device talks in. */
    internal suspend fun sendToChat(text: String, mime: String, name: String, bytes: ByteArray) {
        val session = link.control?.session ?: throw java.io.IOException("not connected to Muse")
        ChatFile.send(session, _state.value.chats?.threadId, text, mime, name, bytes)
    }

    internal fun pendingEndCallsFor(ownerKey: String, vmId: String) = endCalls.snapshot(ownerKey, vmId)
    internal fun enqueuePendingEndCall(ownerKey: String, vmId: String, callId: String, bodyBytes: ByteArray, autoFlush: Boolean = true) =
        endCalls.enqueue(ownerKey, vmId, callId, bodyBytes, autoFlush)

    /** Starts a conversation with Muse, see [Conversation.start]; false when none can start now. */
    fun startVoiceCall(threadId: String? = null, greeting: Boolean = false, answering: Boolean = false): Boolean =
        conversation.start(threadId, greeting, answering)

    /** Starts a walkie-talkie PTT turn using already-recorded 24 kHz PCM frames. */
    fun startPttCall(frames: List<ByteArray>): Boolean {
        if (frames.isEmpty()) return false
        return conversation.start(pttFrames = frames)
    }

    /** Called on hardware key ACTION_DOWN so opening syllables are buffered right away. */
    fun beginKeyHold() {
        val st = _state.value
        if (!st.isPaired || !st.hasMicPermission) return
        if (st.callPhase != CallPhase.IDLE || st.museCalling) return
        if (pttHoldActive) return
        pttHoldActive = true
        pttRecorder.start { rms, ms ->
            if (_state.value.pttRecording) {
                _state.update { it.copy(micRms = rms, pttDurationMs = ms) }
            }
        }
    }

    /** Promoted to PTT hold once the key stays down past the long-press threshold. */
    fun promoteKeyHoldToPtt() {
        dismissCallPreview()
        val st = _state.value
        if (!st.isPaired) return
        if (!st.hasMicPermission) {
            _state.update { it.copy(errorSeverity = ErrorSeverity.NETWORK_WARNING, errorMessage = "请先授予麦克风权限") }
            return
        }
        if (st.callPhase != CallPhase.IDLE) {
            hangupCall("ptt_override", chime = false)
        }
        if (!pttHoldActive) {
            pttHoldActive = true
            pttRecorder.start { rms, ms ->
                if (_state.value.pttRecording) {
                    _state.update { it.copy(micRms = rms, pttDurationMs = ms) }
                }
            }
        }
        EarconPlayer.playReadyChime()
        _state.update { it.copy(pttRecording = true, pttDurationMs = 0L, micRms = 0, callFailure = null) }
    }

    /** Hardware key released after entering PTT hold: free mic immediately and send speech. */
    fun finishPttHold() {
        pttHoldActive = false
        val frames = pttRecorder.finishAndTake()
        _state.update { it.copy(pttRecording = false, pttDurationMs = 0L, micRms = 0) }
        if (frames.size >= 8) {
            startPttCall(frames)
        }
    }

    /** Short press (< long-press threshold): toggle live continuous call or answer Muse's call. */
    fun cancelKeyHoldAndShortPress() {
        pttHoldActive = false
        pttRecorder.stopAndDiscard()
        _state.update { it.copy(pttRecording = false, pttDurationMs = 0L) }
        onShortKeyPress()
    }

    fun cancelKeyHoldOnly() {
        pttHoldActive = false
        pttRecorder.stopAndDiscard()
        _state.update { it.copy(pttRecording = false, pttDurationMs = 0L) }
    }

    fun onShortKeyPress() {
        dismissCallPreview()
        val st = _state.value
        when {
            st.museCalling -> answerMuseCall()
            st.callPhase != CallPhase.IDLE || isCallActive -> hangupCall("key_short_press")
            else -> startVoiceCall()
        }
    }

    private fun followPttLifecycle(st: MuseRoomsUiState) {
        if (!st.pttMode || st.callPhase == CallPhase.IDLE) {
            pttSawSpeaking = false
            pttAutoHangupJob?.cancel()
            pttAutoHangupJob = null
            return
        }
        if (st.callPhase == CallPhase.SPEAKING) {
            pttSawSpeaking = true
            pttAutoHangupJob?.cancel()
            pttAutoHangupJob = null
        } else if (pttSawSpeaking && st.callPhase == CallPhase.LISTENING && pttAutoHangupJob?.isActive != true) {
            val expectedGen = calls.gen
            pttAutoHangupJob = scope.launch {
                delay(1_600L)
                val cur = _state.value
                if (cur.pttMode && cur.callPhase == CallPhase.LISTENING) {
                    hangupCall("ptt_complete", expectedCall = expectedGen, chime = false)
                }
            }
        }
    }

    fun bargeInCall() = conversation.bargeIn()

    fun hangupCall(reason: String = "user_hangup", expectedCall: Long? = null, chime: Boolean = true): Unit =
        conversation.hangUp(reason, expectedCall, chime)

    fun toggleCallPreview() {
        _state.update { it.copy(previewCallCard = !it.previewCallCard) }
    }

    fun dismissCallPreview() {
        _state.update { if (it.previewCallCard) it.copy(previewCallCard = false) else it }
    }

    fun showPinnedNotice(text: String) {
        _state.update { it.copy(pinnedNotice = text.trim().take(200)) }
    }

    fun dismissPinnedNotice() {
        _state.update { if (it.pinnedNotice.isNotEmpty()) it.copy(pinnedNotice = "") else it }
    }

    private fun resumeAfterCall(delayMs: Long) {
        if (_state.value.isPaired && _state.value.linkConnected) {
            links.ensurePrewarmedVoiceLink(delayMs = delayMs)
            avatars.fetch(delayMs = 1_500L)
        }
    }

    private fun ensureBackgroundLoops() {
        link.ensureService()
        avatars.ensureLoop()
    }

    fun reconnectNow() = link.reconnectNow()

    internal fun levelForPercent(percent: Int, max: Int): Int = (percent * max / 100.0).roundToInt()

    internal fun buildDeviceDescription(nodeId: String): DeviceDescription =
        DeviceGuide.description(nodeId, texts.get(R.string.chat_first_message, ChatTargets.FIRST_MESSAGE))

    private val chat = ChatController(
        _state, { store?.matchesPairing(it) == true }, { link.control?.session },
        { storeDir }, ::mainChatNames, texts::get,
    )

    internal suspend fun changeChat(
        owner: String,
        name: String,
        action: ChatAction,
        session: LinkSession? = link.control?.session,
    ): ChatTargets = chat.changeChat(owner, name, action, session)

    internal suspend fun dropGoneChats() = chat.dropGone()
    private val failures: CallFailures = CallFailures(scope, _state, { isCallActive }, endCalls, chat::dropGone)
    fun closeCallFailure() = failures.close()
    private val chatMove = ChatMove(scope, _state, ChatMoveRoom(calls, links, conversation))
    private val chatByWords = ChatByWords(scope, _state, chat, chatMove, ::mainChatNames)

    private val deviceCommands = DeviceCommandHandler(_state, { store }, { appContext }, sound::close)

    private val commands: MuseCommands = MuseCommands({ store }, { appContext }, commandPermissions, ChatCommands(_state, chat, texts, chatMove), deviceCommands, commandsRoom())

    private fun commandsRoom(): MuseCommands.Room = object : MuseCommands.Room {
        override suspend fun speak(session: LinkSession, path: String, onlyIf: (() -> Boolean)?) = speech.speak(session, path, onlyIf)
        override suspend fun ring(topic: String, speak: suspend (onlyIf: () -> Boolean) -> Unit) = ring.call(topic, speak)
        override fun ran(name: String) = Unit
    }

    internal fun buildDeviceCommands(session: LinkSession, ownerKey: String, player: SoundPlayer): List<Command> =
        commands.build(session, ownerKey, player)

    internal fun executeDeviceCommand(
        name: String,
        params: JSONObject,
        ownerKey: String? = null,
    ): JSONObject = deviceCommands.executeDeviceCommand(name, params, ownerKey)
}

