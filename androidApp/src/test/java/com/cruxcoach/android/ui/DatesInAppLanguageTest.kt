package com.cruxcoach.android.ui

import android.app.Application
import com.cruxcoach.android.ui.board.dateRangeLabel
import com.cruxcoach.android.ui.devcontact.formatTimestamp
import com.cruxcoach.android.ui.settings.backupTimeLabel
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Dates that were written the German way in every language, or in the language the page was opened in. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DatesInAppLanguageTest {
    private val at = LocalDateTime.of(2026, 11, 2, 15, 53).atZone(ZoneId.systemDefault()).toInstant()

    // Newer locale data puts a narrow no-break space before "PM".
    private fun String.plainSpaces() = replace(Regex("[\\u00A0\\u202F]"), " ")

    @Test fun `the statistics date range`() {
        val from = LocalDate.of(2026, 11, 1)
        val to = LocalDate.of(2026, 11, 16)
        assertEquals("01.11. – 16.11.", dateRangeLabel(from, to, Locale.GERMANY))
        assertEquals("11/01 – 11/16", dateRangeLabel(from, to, Locale.US))
    }

    @Test fun `messages and announcements`() {
        assertEquals("02.11.2026, 15:53", formatTimestamp(at.toEpochMilli(), Locale.GERMANY).plainSpaces())
        assertEquals("Nov 2, 2026, 3:53 PM", formatTimestamp(at.toEpochMilli(), Locale.US).plainSpaces())
    }

    @Test fun `the last backup`() {
        assertEquals("02.11.26, 15:53", backupTimeLabel(at.epochSecond, Locale.GERMANY).plainSpaces())
        assertEquals("11/2/26, 3:53 PM", backupTimeLabel(at.epochSecond, Locale.US).plainSpaces())
    }
}
