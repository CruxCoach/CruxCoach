package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import com.cruxcoach.communityclient.MAX_DISPLAY_NAME_LENGTH
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** A field that opens with a text in it has the cursor behind that text: what is typed goes on there. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w411dp-h891dp-xhdpi")
class CommunityFieldCursorTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun editingAMessage_goesOnBehindItsText() {
        compose.setContent {
            var value by rememberFieldValue("See you")
            MaterialTheme { EditField(value, onChange = { value = it }, saving = false, error = null) }
        }
        compose.onNodeWithTag("community_edit_field").performTextInput(" at eight")
        compose.onNodeWithTag("community_edit_field").assertTextContains("See you at eight")
    }

    @Test
    fun changingTheName_goesOnBehindIt_upToItsLimit() {
        var name by mutableStateOf("Anna")
        compose.setContent { MaterialTheme { NameField(name, onChange = { name = it }, error = null) } }
        compose.onNodeWithTag("community_name_field").performTextInput(" B")
        compose.runOnIdle { assertEquals("Anna B", name) }
        compose.onNodeWithTag("community_name_field").performTextInput("x".repeat(MAX_DISPLAY_NAME_LENGTH))
        compose.runOnIdle { assertEquals("Anna B", name) }
        compose.onNodeWithTag("community_name_field").assertTextContains("Anna B")
    }
}
