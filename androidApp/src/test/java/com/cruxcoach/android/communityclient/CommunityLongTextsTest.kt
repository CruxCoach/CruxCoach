package com.cruxcoach.android.communityclient

import android.app.Application
import android.os.Parcel
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A text of any length in a field of the community: the saved state of the screen, for which Android
 * has about 1 MB, stays small, and the text is there again when the screen comes back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityLongTextsTest {
    @get:Rule val compose = createComposeRule()

    private val scope = SaverScope { true }
    private val long = "Lorem ipsum ".repeat(50_000)

    private fun parcelSize(value: Any?): Int = Parcel.obtain().run {
        writeValue(value)
        dataSize().also { recycle() }
    }

    @Test
    fun aLongText_isNotInTheSavedState_andComesBack() {
        val saved = with(LongTexts.FieldSaver) { scope.save(TextFieldValue(long, TextRange(7))) }!!
        assertTrue(parcelSize(saved) < 1_000, "${parcelSize(saved)} bytes")
        val back = LongTexts.FieldSaver.restore(saved)!!
        assertEquals(long, back.text)
        assertEquals(TextRange(7), back.selection)
    }

    @Test
    fun aNewTopic_keepsALongBody_withoutSavingIt() {
        val draft = TopicDraft(open = true, title = "Topo", body = long)
        val saved = with(TopicDraft.Saver) { scope.save(draft) }!!
        assertTrue(parcelSize(saved) < 1_000, "${parcelSize(saved)} bytes")
        val back = TopicDraft.Saver.restore(saved)!!
        assertEquals("Topo" to long, back.title.text to back.body.text)
    }

    @Test
    fun aShortText_isSavedAsItIs_andAnUnknownLongOneIsEmpty() {
        assertEquals("tHallo", LongTexts.save("Hallo"))
        assertEquals("Hallo", LongTexts.restore(LongTexts.save("Hallo")))
        assertEquals("", LongTexts.restore(LongTexts.save("")))
        // The process ended: what was held in memory is gone, the screen still opens.
        assertEquals("", LongTexts.restore("h0b6f3c2e-6a51-4c1e-9d43-5f1a2b3c4d5e"))
    }

    @Test
    fun theFieldOfAnEditedMessage_hasItsLongTextAgain() {
        val restoration = StateRestorationTester(compose)
        var shown = ""
        restoration.setContent {
            MaterialTheme {
                val value by rememberFieldValue(long)
                shown = value.text
            }
        }
        compose.waitForIdle()
        shown = ""
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(long, shown)
    }
}
