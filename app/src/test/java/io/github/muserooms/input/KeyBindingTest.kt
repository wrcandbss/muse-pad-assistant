package io.github.muserooms.input

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyBindingTest {
    @Test fun overlayDockParsesValidValuesAndDefaultsToCenter() {
        assertEquals(OverlayDock.LEFT, OverlayDock.fromPref("left"))
        assertEquals(OverlayDock.CENTER, OverlayDock.fromPref("center"))
        assertEquals(OverlayDock.RIGHT, OverlayDock.fromPref("right"))
        assertEquals(OverlayDock.CENTER, OverlayDock.fromPref("unknown"))
        assertEquals(OverlayDock.CENTER, OverlayDock.fromPref(null))
    }

    @Test fun triggerHandlesKeyCodeScanCodeAndUnboundStates() {
        assertTrue(KeyTrigger(KeyEvent.KEYCODE_F11).isBound)
        assertTrue(KeyTrigger(KeyEvent.KEYCODE_UNKNOWN, scanCode = 87).isBound)
        assertFalse(KeyTrigger.NONE.isBound)
    }
}
