package io.github.muserooms.admin

import io.github.muserooms.service.AdminCommandReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminCommandsTest {
    @Test fun everyAdminActionIsRegisteredWithoutDebugOnly() {
        val actions = setOf(
            AdminCommandReceiver.ACTION_SET_TOKEN,
            AdminCommandReceiver.ACTION_START_PAIRING,
            AdminCommandReceiver.ACTION_STOP_PAIRING,
            AdminCommandReceiver.ACTION_START_CALL,
            AdminCommandReceiver.ACTION_HANGUP,
        )
        assertEquals(actions, ADMIN_COMMANDS.keys)
        assertEquals(CONVERSATION_ADMIN, ADMIN_COMMANDS)
        assertTrue(ADMIN_COMMANDS.values.none { it.debugOnly })
    }
}
