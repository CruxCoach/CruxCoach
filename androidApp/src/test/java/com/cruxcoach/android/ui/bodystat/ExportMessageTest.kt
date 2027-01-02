package com.cruxcoach.android.ui.bodystat

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** What a manual export says about itself: on screen and in the file. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ExportMessageTest {

    private fun message(categories: Int, entries: Int?) =
        exportedMessage(RuntimeEnvironment.getApplication().resources, categories, entries)

    @Test
    @Config(qualifiers = "en")
    fun theMessageNamesCategoriesAndEntries() {
        assertEquals("3 categories exported (128 entries)", message(3, 128))
        assertEquals("1 category exported (1 entry)", message(1, 1))
        assertEquals("1 category exported (0 entries)", message(1, 0))
        assertEquals("2 categories exported", message(2, null))
    }

    @Test
    @Config(qualifiers = "de")
    fun theMessageIsGermanInGerman() {
        assertEquals("3 Kategorien exportiert (128 Einträge)", message(3, 128))
        assertEquals("1 Kategorie exportiert (1 Eintrag)", message(1, 1))
    }

    @Test
    fun theExportTimeCarriesItsOffset() {
        val local = LocalDateTime.of(2026, 12, 24, 9, 0, 0, 123_000_000)
        assertEquals("2026-12-24T09:00:00+01:00", exportTime(OffsetDateTime.of(local, ZoneOffset.ofHours(1))))
        assertEquals("2026-12-24T09:00:00Z", exportTime(OffsetDateTime.of(local, ZoneOffset.UTC)))
    }
}
