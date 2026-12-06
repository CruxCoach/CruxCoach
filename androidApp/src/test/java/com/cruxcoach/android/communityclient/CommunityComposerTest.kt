package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The composer's text across process death, where the view model's send count starts at 0 again. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
class CommunityComposerTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aNewViewModelAfterProcessDeath_keepsTheText_andTheNextSendClearsIt() {
        val text = "Hat jemand Chalk übrig?"
        val restoration = StateRestorationTester(compose)
        // What the view model counted when the screen was built; a new one after process death starts at 0.
        var counted = 1
        val sentSince = mutableIntStateOf(0)
        restoration.setContent {
            CruxCoachTheme(DarkModeSetting.LIGHT) {
                Composer(hint = "Message", sending = false, error = null, sentCount = counted + sentSince.intValue, onSend = { _, _ -> })
            }
        }
        compose.onNodeWithTag("community_composer").performTextInput(text)
        counted = 0
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("community_composer").assert(hasText(text))

        // The next send clears the field as before.
        sentSince.intValue = 1
        compose.waitForIdle()
        compose.onNodeWithTag("community_composer").assert(!hasText(text, substring = true))
    }
}
