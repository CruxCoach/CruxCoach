package com.cruxcoach.android.ui.settings

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.cruxcoach.android.updater.PipelineStage
import com.cruxcoach.android.updater.UpdateNotifier
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
class PendingUpdateErrorTest {
    @get:Rule val compose = createComposeRule()

    private fun row(stage: PipelineStage, error: UpdateNotifier.DownloadError?) = compose.setContent {
        MaterialTheme {
            PendingUpdateRow("9.9.9", 1234L, stage, null, null, error, onDownload = {}, onInstall = {})
        }
    }

    @Test fun `a rejected download says why next to the download button`() {
        row(PipelineStage.PENDING_DOWNLOAD, UpdateNotifier.DownloadError.CORRUPT)
        compose.onNodeWithText("Download war beschädigt — bitte erneut versuchen").assertIsDisplayed()
        compose.onNodeWithText("Herunterladen").assertIsDisplayed()
    }

    @Test fun `an update that was not tried yet shows no error`() {
        row(PipelineStage.PENDING_DOWNLOAD, null)
        compose.onNodeWithTag("updater_download_error").assertDoesNotExist()
    }

    @Test fun `a new try hides the old reason`() {
        row(PipelineStage.DOWNLOADING, UpdateNotifier.DownloadError.GENERIC)
        compose.onNodeWithTag("updater_download_error").assertDoesNotExist()
    }
}
