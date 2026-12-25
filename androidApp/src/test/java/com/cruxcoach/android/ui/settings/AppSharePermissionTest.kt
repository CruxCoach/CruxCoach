package com.cruxcoach.android.ui.settings

import android.Manifest
import android.app.Application
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import com.cruxcoach.android.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** "Share offline" without its permission: named as in Android's settings, with the way there. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w360dp-h800dp")
class AppSharePermissionTest {
    @get:Rule val compose = createComposeRule()

    private val app: Application = RuntimeEnvironment.getApplication()

    /** What the user allows in Android's dialog. */
    private var allowed = emptySet<String>()
    private val dialog = object : ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                @Suppress("UNCHECKED_CAST")
                val answer = (input as Array<String>).associateWith { it in allowed } as O
                dispatchResult(requestCode, answer)
            }
        }
    }

    private fun show() = compose.setContent {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides dialog) {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) { AppShareSection() }
            }
        }
    }

    private fun shareOffline() = compose.onNodeWithText(app.getString(R.string.settings_share_local)).performScrollTo().performClick()

    private fun missing(@StringRes permission: Int) =
        compose.onNodeWithText(app.getString(R.string.settings_share_permissions_needed, app.getString(permission)))

    @Test
    fun `a refused permission has a name people find, and the button leads to it`() {
        show()
        shareOffline()

        missing(R.string.settings_share_permission_nearby).assertExists()
        compose.onNodeWithText("NEARBY", substring = true).assertDoesNotExist()
        // Nothing is broken, so there is nothing to report.
        compose.onNodeWithText(app.getString(R.string.error_report_bug)).assertDoesNotExist()

        compose.onNodeWithText(app.getString(R.string.settings_share_open_settings)).performScrollTo().performClick()
        compose.waitForIdle()
        val started = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals("package:${app.packageName}", started.dataString)
        // Back from the settings the share can be started right away.
        missing(R.string.settings_share_permission_nearby).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.settings_share_local)).assertExists()
    }

    @Test
    @Config(sdk = [31])
    fun `up to Android 12 it is the location, and the approximate one is not enough`() {
        show()
        shareOffline()
        missing(R.string.settings_share_permission_location).assertExists()

        compose.onNodeWithContentDescription(app.getString(R.string.action_dismiss)).performScrollTo().performClick()
        allowed = setOf(Manifest.permission.ACCESS_COARSE_LOCATION)
        shareOffline()
        missing(R.string.settings_share_permission_location_precise).assertExists()
    }
}
