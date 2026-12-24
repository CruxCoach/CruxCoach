package com.cruxcoach.android.community

import android.app.Application
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.R
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A setter without a name was "npub:8c24b11c954f8eba" – no npub looks like that – with "1 Climbs" below (device check of 0.2.6). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SetterNamesTest {

    private val key = "8c24b11c954f8eba0123456789abcdef0123456789abcdef0123456789abcdef"

    @Test
    fun `a setter without a name is shown by a real npub`() {
        for (stored in listOf("npub:8c24b11c954f8eba", null, "", " ")) {
            val name = setterName(stored, key)!!
            assertTrue(Regex("npub1[a-z0-9]{7}…[a-z0-9]{6}").matches(name), "stored '$stored': $name")
            assertEquals('?', setterInitial(name))
        }
    }

    @Test
    fun `a name stays, and without a key so does what is stored`() {
        assertEquals("Ada", setterName("Ada", key))
        assertEquals('A', setterInitial("ada"))
        assertEquals("npub:8c24b11c954f8eba", setterName("npub:8c24b11c954f8eba", null))
        assertNull(setterName(null, null))
        assertNull(setterName("", " "))
    }

    @Test
    fun `one climb is one climb`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        for ((locale, one, many) in listOf(Triple(Locale.ENGLISH, "1 climb", "2 climbs"), Triple(Locale.GERMAN, "1 Climb", "2 Climbs"))) {
            val res = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(locale) }).resources
            for (id in listOf(R.plurals.setters_list_count, R.plurals.setter_detail_climb_count)) {
                assertEquals(one, res.getQuantityString(id, 1, 1))
                assertEquals(many, res.getQuantityString(id, 2, 2))
            }
        }
    }
}
