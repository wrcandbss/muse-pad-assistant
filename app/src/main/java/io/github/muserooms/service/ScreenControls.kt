package io.github.muserooms.service

import android.view.Surface
import io.github.muserooms.link.PairingControls
import io.github.muserooms.talk.ChatAction
import io.github.muserooms.talk.TalkControls
import kotlinx.coroutines.flow.StateFlow

/**
 * What the screens show and what they can ask of the features. A part of the screen takes only the
 * controls it uses, so it can be tried without the app running; only the settings use nearly all.
 */
internal class ScreenControls(
    val state: StateFlow<MuseRoomsUiState>,
    val talk: TalkControls,
    val pairing: PairingControls,
)

/** The controls of the running app. */
internal fun runtimeControls() =
    ScreenControls(MuseRoomsRuntime.state, RuntimeTalk, RuntimePairing)

private object RuntimeTalk : TalkControls {
    override fun start() = MuseRoomsRuntime.startVoiceCall()
    override fun hangUp() = MuseRoomsRuntime.hangupCall()
    override fun answerMuse() = MuseRoomsRuntime.answerMuseCall()
    override fun declineMuse() = MuseRoomsRuntime.declineMuseCall()
    override fun closeFailure() = MuseRoomsRuntime.closeCallFailure()
    override fun showVideoOn(surface: Surface?) = MuseRoomsRuntime.attachVideoSurface(surface)
    override fun toggleVideo() = MuseRoomsRuntime.toggleVideoCallMode()
    override fun setSilenceLength(length: Int) = MuseRoomsRuntime.setSilenceLength(length)
    override suspend fun changeChat(owner: String, name: String, action: ChatAction) {
        MuseRoomsRuntime.changeChat(owner, name, action)
    }
    override suspend fun dropGoneChats() { MuseRoomsRuntime.dropGoneChats() }
}

private object RuntimePairing : PairingControls {
    override fun setToken(raw: String) = MuseRoomsRuntime.setSdkToken(raw)
    override fun openSetupStep(step: Int?) { MuseRoomsRuntime.openSetupStep(step) }
    override fun start(force: Boolean) { MuseRoomsRuntime.startBlePairing(force = force) }
    override fun stop() { MuseRoomsRuntime.stopBlePairing() }
}
