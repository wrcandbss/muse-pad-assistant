package io.github.muserooms.command

import io.github.muserooms.muse.protocol.CommandFailure
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandPermissionsTest {
    private val flow = CommandPermissions()

    @Test fun preservesFirstCommandAndTakesItOnlyOnce() {
        var opened = 0
        flow.openSettings = { opened++; true }
        val args = JSONObject().put("percent", 42)
        val result = flow.request("display.set_brightness", args, "owner", 100)
        assertEquals(CommandPermissions.REQUIRED, result.code)
        assertTrue(result.message.startsWith("Modify system settings"))
        args.put("percent", 80)
        val duplicate = flow.request("display.set_brightness", JSONObject().put("percent", 80), "owner", 101)
        assertEquals(CommandPermissions.PENDING, duplicate.code)
        assertEquals(1, opened)
        val message = flow.takeOnReturn()!!.retry(102) { name, params, owner ->
            assertEquals("owner", owner)
            assertEquals("display.set_brightness", name)
            assertEquals(42, params.getInt("percent"))
            JSONObject()
        }
        assertTrue(message.contains("42%"))
        assertNull(flow.takeOnReturn())
    }

    @Test fun expiredCommandDoesNotBlockOrExecute() {
        flow.openSettings = { true }
        flow.request("display.set_brightness", JSONObject().put("percent", 20), "owner", 20)
        assertTrue(flow.isPending("display.set_brightness", "owner", 120_019))
        assertFalse(flow.isPending("display.set_brightness", "owner", 120_020))
        assertFalse(flow.isPending("display.set_brightness", "newOwner", 21))
        val message = flow.takeOnReturn()!!.retry(120_020) { _, _, _ -> error("must not execute") }
        assertTrue(message.contains("expired"))
    }

    @Test fun failedOrBackgroundLaunchDoesNotQueue() {
        assertEquals("unavailable", flow.request("display.set_brightness", JSONObject().put("percent", 20), "owner", 0).code)
        assertNull(flow.takeOnReturn())
        flow.openSettings = { false }
        assertEquals("unavailable", flow.request("display.set_brightness", JSONObject().put("percent", 20), "owner", 1).code)
        assertNull(flow.takeOnReturn())
    }

    @Test fun deniedOrFailedRetryDoesNotReopenSettings() {
        var opened = 0
        flow.openSettings = { opened++; true }
        val result = flow.request("display.set_brightness", JSONObject().put("percent", 20), "owner", 0)
        assertEquals(CommandPermissions.REQUIRED, result.code)
        assertTrue(result.message.contains("Modify system settings"))
        val denied = flow.takeOnReturn()!!.retry(1) { _, _, _ -> throw CommandPermissions.missingAccess() }
        assertTrue(denied.contains("permission was not granted"))
        assertNull(flow.takeOnReturn())

        flow.request("display.set_brightness", JSONObject().put("percent", 20), "owner", 2)
        val unpaired = flow.takeOnReturn()!!.retry(3) { _, _, _ -> throw CommandFailure("unpaired", "unpaired") }
        assertTrue(unpaired.contains("pairing changed"))

        flow.request("display.set_brightness", JSONObject().put("percent", 20), "owner", 4)
        val failedCommand = flow.takeOnReturn()!!.retry(5) { _, _, _ ->
            throw CommandFailure("failed", "could not set brightness")
        }
        assertTrue(failedCommand.contains("Could not complete"))

        flow.request("display.set_brightness", JSONObject().put("percent", 20), "owner", 6)
        val failed = flow.takeOnReturn()!!.retry(7) { _, _, _ -> throw SecurityException() }
        assertTrue(failed.contains("Could not complete"))
        assertEquals(4, opened)
    }
}
