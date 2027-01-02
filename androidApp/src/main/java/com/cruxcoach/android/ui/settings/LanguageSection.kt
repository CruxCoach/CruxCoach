package com.cruxcoach.android.ui.settings

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.core.os.LocaleListCompat
import com.cruxcoach.android.R

internal const val LOCALE_PREFS = "locale_prefs"
internal const val KEY_USER_CHOICE = "user_language_choice" // "system", "de", "en"

/**
 * Resolve the effective locale tag for "system" mode.
 * Only considers the primary system language — if it's German, use "de",
 * otherwise fall back to "en" (the app's default).
 *
 * Uses LocaleManager (API 33+) to get the TRUE system locales,
 * because Resources.getSystem().configuration.locales is contaminated
 * by AppCompat's per-app locale override.
 */
internal fun resolveSystemLocaleTag(context: android.content.Context): String {
    val primaryLang = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
        val localeManager = context.getSystemService(android.app.LocaleManager::class.java)
        localeManager.systemLocales[0].language
    } else {
        // Pre-Android 13: no per-app locale override, so this is reliable
        android.content.res.Resources.getSystem().configuration.locales[0].language
    }
    return if (primaryLang == "de") "de" else "en"
}

/** The language the app shows: the one chosen in the settings, else the phone's as far as the app speaks it. */
internal fun appLanguageTag(context: android.content.Context): String {
    val choice = context.getSharedPreferences(LOCALE_PREFS, android.content.Context.MODE_PRIVATE)
        .getString(KEY_USER_CHOICE, "system") ?: "system"
    return if (choice == "system") resolveSystemLocaleTag(context) else choice
}

/**
 * [base]'s resources in the language of the app, for texts made without a screen: notifications,
 * workers, services. Android 9 to 12 know the chosen language on the app's screens only, so these
 * texts came in the phone's. Null from Android 13 on, where the system applies it to the whole app.
 */
internal fun appLanguageResources(
    base: android.content.Context,
    sdk: Int = android.os.Build.VERSION.SDK_INT,
): android.content.res.Resources? {
    if (sdk >= android.os.Build.VERSION_CODES.TIRAMISU) return null
    val language = android.content.res.Configuration().apply {
        fontScale = 0f // Not set: only the language differs from the phone's configuration.
        setLocale(java.util.Locale.forLanguageTag(appLanguageTag(base)))
    }
    return base.createConfigurationContext(language).resources
}

/**
 * Apply the per-app locale based on user choice.
 * Call from Application.onCreate() and lifecycle onStart() to keep in sync.
 */
internal fun applyLocaleChoice(context: android.content.Context, choice: String) {
    (context.applicationContext as? com.cruxcoach.android.CruxCoachApp)?.followAppLanguage()
    val effectiveTag = if (choice == "system") resolveSystemLocaleTag(context) else choice
    // Setting a per-app locale recreates every running activity — on a first
    // launch the one that is just starting, which then did all its startup
    // work twice and lost its notification-permission request. So only set
    // one that changes something. From Android 13 the framework holds the
    // per-app locale, so the current value can be trusted this early.
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
        val current = AppCompatDelegate.getApplicationLocales()
        if (current.toLanguageTags() == effectiveTag) return
        // Following the system already shows its language when it is the
        // one the app would pick.
        val systemLanguage = context.getSystemService(android.app.LocaleManager::class.java)
            .systemLocales[0].language
        if (current.isEmpty && choice == "system" && effectiveTag == systemLanguage) return
    }
    AppCompatDelegate.setApplicationLocales(
        LocaleListCompat.forLanguageTags(effectiveTag)
    )
}

@Composable
internal fun LanguageSection() {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences(LOCALE_PREFS, android.content.Context.MODE_PRIVATE)
    var userChoice by remember {
        mutableStateOf(prefs.getString(KEY_USER_CHOICE, "system") ?: "system")
    }

    val options = listOf(
        "system" to "System",
        "de" to "Deutsch",
        "en" to "English"
    )

    Text(
        stringResource(R.string.settings_language_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold
    )

    SettingsChoices(
        options = options,
        selected = userChoice,
        onSelect = { tag ->
            if (tag != userChoice) {
                prefs.edit().putString(KEY_USER_CHOICE, tag).apply()
                userChoice = tag
                applyLocaleChoice(context, tag)
            }
        },
    )
}
