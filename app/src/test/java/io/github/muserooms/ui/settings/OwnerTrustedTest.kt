package io.github.muserooms.ui.settings

import io.github.muserooms.service.MuseRoomsUiState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerTrustedTest {
    @Test fun withAPinSomebodyMustShowTheyAreTheOwner() {
        assertFalse(ownerTrusted(false, MuseRoomsUiState()) { true })
    }

    @Test fun openSettingsOrNoPinAreEnough() {
        assertTrue(ownerTrusted(true, MuseRoomsUiState()) { true })
        assertTrue(ownerTrusted(false, MuseRoomsUiState()) { false })
    }
}
