package com.cruxcoach.android.ui.settings

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Texts made without a screen (notifications, workers, services) follow the app's language before Android 13 too. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [31], qualifiers = "en-night")
class AppLanguageResourcesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun choose(language: String) {
        app.getSharedPreferences(LOCALE_PREFS, Context.MODE_PRIVATE).edit().putString(KEY_USER_CHOICE, language).commit()
    }

    @Test
    fun germanChosen_onAnEnglishPhone_givesGermanTexts() {
        choose("de")
        assertEquals("New message in the community", app.getString(R.string.community_notify_public), "what the phone's language gave")
        val resources = assertNotNull(appLanguageResources(app))
        assertEquals("Neue Nachricht in der Community", resources.getString(R.string.community_notify_public))
        // Only the language differs: the rest is the phone's.
        assertEquals(app.resources.configuration.uiMode, resources.configuration.uiMode)
        assertEquals(app.resources.configuration.fontScale, resources.configuration.fontScale)
        assertEquals(app.resources.displayMetrics.density, resources.displayMetrics.density)
    }

    @Test
    fun withoutAChoice_thePhonesLanguageCounts() {
        assertEquals("New message in the community", assertNotNull(appLanguageResources(app)).getString(R.string.community_notify_public))
    }

    @Test
    fun fromAndroid13On_theSystemDoesIt() {
        choose("de")
        assertNull(appLanguageResources(app, sdk = Build.VERSION_CODES.TIRAMISU))
    }
}
