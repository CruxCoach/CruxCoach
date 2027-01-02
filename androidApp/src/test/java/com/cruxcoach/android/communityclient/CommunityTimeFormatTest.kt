package com.cruxcoach.android.communityclient

import android.app.Application
import android.text.format.DateFormat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/** A row's time format is made once per language and skeleton, and reads as one made for the row. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityTimeFormatTest {
    private val at = Instant.ofEpochSecond(1_760_025_600)

    @Test
    fun aTimeFormat_isMadeOncePerLanguageAndSkeleton_andReadsAsBefore() {
        val german = timeFormat(Locale.GERMAN, "Hm")
        assertSame(german, timeFormat(Locale.GERMAN, "Hm"))
        assertNotSame(german, timeFormat(Locale.GERMAN, "hm"))
        assertNotSame(german, timeFormat(Locale.ENGLISH, "Hm"))
        for ((locale, skeleton) in listOf(Locale.GERMAN to "Hm", Locale.ENGLISH to "hm", Locale.ENGLISH to "yMdhm", Locale.GERMAN to "yMdHm")) {
            val made = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).withZone(ZoneId.systemDefault())
            assertEquals(made.format(at), timeFormat(locale, skeleton).format(at), "$locale $skeleton")
        }
    }
}
