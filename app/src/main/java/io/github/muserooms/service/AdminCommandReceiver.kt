package io.github.muserooms.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.muserooms.admin.ADMIN_COMMANDS
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withTimeoutOrNull

class AdminCommandReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_SET_TOKEN = "io.github.muserooms.ACTION_SET_TOKEN"
        const val ACTION_START_PAIRING = "io.github.muserooms.ACTION_START_PAIRING"
        const val ACTION_STOP_PAIRING = "io.github.muserooms.ACTION_STOP_PAIRING"
        const val ACTION_START_CALL = "io.github.muserooms.ACTION_START_CALL"
        const val ACTION_HANGUP = "io.github.muserooms.ACTION_HANGUP"

        internal fun startCall(intent: Intent, start: (String?) -> Boolean): Boolean {
            if (!intent.hasExtra("thread_id")) return start(null)
            val threadId = intent.getStringExtra("thread_id")?.takeIf { it.isNotBlank() } ?: return false
            return start(threadId)
        }

        /** Android calls the app stuck when a command takes longer: 10 seconds at the strictest. */
        private const val ANSWER_MS = 8_000L

        /** What [work] came to, or that it still goes on after [ANSWER_MS]. The work itself is not stopped. */
        internal suspend fun answerSoon(work: Deferred<String>, ms: Long = ANSWER_MS): String =
            withTimeoutOrNull(ms) { work.await() } ?: "timed out"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val act = intent?.action ?: return
        MuseRoomsRuntime.initialize(context)
        val command = ADMIN_COMMANDS[act] ?: return
        if (command.debugOnly && !io.github.muserooms.BuildConfig.DEBUG) { resultCode = 1; resultData = "ERROR: debug builds only"; return }
        command.run(this, context, intent)
    }
}
