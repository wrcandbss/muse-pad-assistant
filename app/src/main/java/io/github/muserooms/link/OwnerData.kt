package io.github.muserooms.link

import android.content.Context
import android.util.Log
import io.github.muserooms.command.Feature
import io.github.muserooms.command.Features
import io.github.muserooms.service.MuseRoomsUiState
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** What was made for the owner: it goes when the pairing does, so the next owner never sees it. */
internal class OwnerData(
    private val _state: MutableStateFlow<MuseRoomsUiState>,
    private val features: List<Feature> = Features.all,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    /** The store has wiped [files], and [forget] comes next. Leaves a mark until that is done: the app can be killed meanwhile. */
    fun begin(ctx: Context) {
        runCatching { mark(ctx).createNewFile() }.onFailure { Log.w(TAG, "cannot mark that the owner is gone: ${it.javaClass.simpleName}") }
    }

    /** The app was killed before it had forgotten the last owner. */
    fun unfinished(ctx: Context): Boolean = mark(ctx).exists()

    /**
     * Every feature lets go of what was theirs. One that fails does not keep the others from it,
     * and is tried again. The mark goes at the end in any case: left there, it would cost the next owner their things.
     */
    suspend fun forget(ctx: Context) {
        _state.update { it.copy(pinnedNotice = "") }
        var left: List<suspend () -> Unit> = features.map { f -> { f.forgetOwner(ctx) } }
        for (wait in RETRY_MS + 0L) {
            left = left.filterNot { done(it) }
            if (left.isEmpty()) break
            pause(wait)
        }
        if (left.isNotEmpty()) Log.e(TAG, "${left.size} parts of the last owner's data are still there")
        mark(ctx).delete()
    }

    private suspend fun done(step: suspend () -> Unit): Boolean = try {
        step()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "the last owner's data is not gone yet: ${e.javaClass.simpleName}")
        false
    }

    private fun mark(ctx: Context) = File(ctx.filesDir, MARK)

    companion object {
        private const val TAG = "MuseRooms"
        private const val MARK = "owner-gone"
        private val RETRY_MS = listOf(1_000L, 10_000L)

        /** Deleted by the store with the pairing. Device settings (display, calls, kiosk) stay with the device. */
        fun files(filesDir: File) = listOf(
            File(filesDir, "room"), File(filesDir, "widgets"), File(filesDir, "notices.json"),
            File(filesDir, "phone_notices.sealed"), File(filesDir, "phone_notices.json"),
            File(filesDir, "voice-samples"), File(filesDir, "wake-word.sealed"),
            File(filesDir, "quick-actions.json"), File(filesDir, "sensors.sealed"), File(filesDir, "sensors.txt"),
        )
    }
}
