package io.github.muserooms.link

import io.github.muserooms.R
import io.github.muserooms.muse.protocol.AvatarAssets
import io.github.muserooms.muse.protocol.AvatarSync
import io.github.muserooms.muse.protocol.GadgetStateStore
import io.github.muserooms.service.AppTexts
import io.github.muserooms.service.ErrorSeverity
import io.github.muserooms.service.MuseRoomsUiState
import io.github.muserooms.talk.ChatTargets
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Shows what is saved of the pairing: who the owner is, and their chats, avatar and pinned note. What the screen shows
 * already stays while the owner does; of another owner it takes nothing over.
 */
internal class SavedOwner(
    private val _state: MutableStateFlow<MuseRoomsUiState>,
    private val store: () -> GadgetStateStore?,
    private val storeDir: () -> File?,
    private val texts: AppTexts,
    /** Whether the app may use the microphone, or null before it has started. */
    private val micAllowed: () -> Boolean?,
    /** The control link is open, and is this owner's. */
    private val isLive: (ownerKey: String) -> Boolean,
    private val mainChatNames: () -> Set<String>,
) {
    fun show() {
        val st = store() ?: return
        val baseDir = storeDir()
        val ident = st.loadOrCreateIdentity()
        val token = try { st.loadSdkToken() } catch (_: Exception) { null }
        val initialPairing = st.loadPairing()
        val (reconciledOwner, cachedAvatar) = if (baseDir != null) {
            AvatarSync.reconcileAndLoadCache(baseDir) {
                st.loadPairing()?.pairingId ?: ""
            }
        } else {
            (st.loadPairing()?.pairingId ?: "") to AvatarAssets()
        }
        val pairing = if ((initialPairing?.pairingId ?: "") == reconciledOwner) {
            initialPairing
        } else {
            st.loadPairing()
        }
        val ownerKey = pairing?.pairingId ?: ""
        val effectiveCachedAvatar = if (cachedAvatar.ownerKey == ownerKey) cachedAvatar else AvatarAssets()
        val hasMic = micAllowed() ?: _state.value.hasMicPermission
        val masked = if (!token.isNullOrBlank() && token.length >= 16) {
            "mgst_••••${token.takeLast(4)}"
        } else {
            ""
        }

        _state.update { prev ->
            if ((st.loadPairing()?.pairingId ?: "") != ownerKey) {
                return@update prev
            }
            val sameOwner = ownerKey.isNotEmpty() && prev.pairedOwnerKey == ownerKey
            val hasLiveSession = ownerKey.isNotEmpty() && isLive(ownerKey)
            val effectiveConnected = sameOwner && hasLiveSession && prev.linkConnected
            val effectiveName = if (sameOwner) prev.museName else "Muse"
            prev.copy(
                initialized = true,
                hasMicPermission = hasMic,
                bleName = ident.bleName,
                nodeId = ident.nodeId,
                hasSdkToken = !token.isNullOrBlank(),
                sdkTokenFingerprint = if (token.isNullOrBlank()) {
                    texts.get(R.string.token_not_set, "Not set")
                } else {
                    GadgetStateStore.sdkTokenFingerprint(token)
                },
                sdkTokenMasked = masked,
                isPaired = pairing != null,
                needsPairingRepair = pairing == null && st.hasUnreadablePairing(),
                pairedOwnerKey = ownerKey,
                chats = if (sameOwner) prev.chats else ChatTargets.load(baseDir, ownerKey, mainChatNames()),
                pairedUsername = pairing?.username ?: "",
                museName = effectiveName,
                linkConnected = effectiveConnected,
                suspendedVmId = if (sameOwner) prev.suspendedVmId else null,
                avatarAssets = if (!sameOwner) {
                    effectiveCachedAvatar
                } else if (prev.avatarAssets.ownerKey == ownerKey && prev.avatarAssets.hasAnyMedia) {
                    prev.avatarAssets
                } else if (effectiveCachedAvatar.hasAnyMedia) {
                    effectiveCachedAvatar
                } else {
                    prev.avatarAssets
                },
                pinnedNotice = if (sameOwner) prev.pinnedNotice else "",
                transcriptText = if (sameOwner) prev.transcriptText else "",
                linkStatusText = if (pairing == null) {
                    texts.get(R.string.status_unpaired, "Unpaired")
                } else if (effectiveConnected) {
                    texts.format(R.string.status_connected, "%1\$s connected", effectiveName)
                } else {
                    texts.format(R.string.status_waiting_connection, "%1\$s waiting to connect", effectiveName)
                },
                errorSeverity = if (pairing != null && prev.errorSeverity == ErrorSeverity.AUTH_REQUIRED) ErrorSeverity.NONE else prev.errorSeverity,
                errorMessage = if (pairing != null && prev.errorSeverity == ErrorSeverity.AUTH_REQUIRED) "" else prev.errorMessage,
            )
        }
    }
}
