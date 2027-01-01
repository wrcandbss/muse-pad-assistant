package io.github.muserooms.admin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.muserooms.service.AdminCommandReceiver

/** What one action from ADB does. [run] works on the receiver, where its answer goes: resultCode (0 is fine) and resultData. */
internal class AdminCommand(
    /** Refused in a release build. */
    val debugOnly: Boolean = false,
    val run: BroadcastReceiver.(Context, Intent) -> Unit,
)

/** Every action [AdminCommandReceiver] takes. A new one goes into the file of its group. */
internal val ADMIN_COMMANDS: Map<String, AdminCommand> = CONVERSATION_ADMIN
