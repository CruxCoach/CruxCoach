package com.cruxcoach.android.ui.navigation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Setup, "Restore", key pasted, app restarts: the setup asks about the backup it found; nothing may cover it. */
class SetupKeepsRestoreVisibleTest {
    @Test fun `the backup page stays closed while the setup is running`() {
        assertTrue(hiddenDuringSetup(Routes.BACKUP_SETTINGS, Routes.ONBOARDING))
    }

    @Test fun `after the setup an account change still opens the backup page`() {
        assertFalse(hiddenDuringSetup(Routes.BACKUP_SETTINGS, Routes.BOARD_BROWSER))
    }

    @Test fun `other targets open during the setup as before`() {
        assertFalse(hiddenDuringSetup(Routes.APP_SHARE, Routes.ONBOARDING))
        assertFalse(hiddenDuringSetup(Routes.MOONBOARD_CSV_IMPORT, Routes.ONBOARDING))
    }
}
