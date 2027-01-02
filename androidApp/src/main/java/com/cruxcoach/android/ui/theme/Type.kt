package com.cruxcoach.android.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.sp

/**
 * Every style hyphenates, which only touches a word too long for its line: it breaks at a syllable or behind its own
 * hyphen ("Open-Source-" / "Lizenzen"). Without this Android breaks it wherever the line ends ("Open-Source-Lizen" /
 * "zen") and never at a hyphen, which it leaves to its hyphenation. A word with a digit in it (a key, a file name)
 * is never given a hyphen.
 */
val Typography = Typography(
    displayLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 40.sp
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 28.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 24.sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    )
).hyphenated()

private fun Typography.hyphenated(): Typography {
    fun TextStyle.hyphenated() = copy(hyphens = Hyphens.Auto)
    return copy(
        displayLarge = displayLarge.hyphenated(),
        displayMedium = displayMedium.hyphenated(),
        displaySmall = displaySmall.hyphenated(),
        headlineLarge = headlineLarge.hyphenated(),
        headlineMedium = headlineMedium.hyphenated(),
        headlineSmall = headlineSmall.hyphenated(),
        titleLarge = titleLarge.hyphenated(),
        titleMedium = titleMedium.hyphenated(),
        titleSmall = titleSmall.hyphenated(),
        bodyLarge = bodyLarge.hyphenated(),
        bodyMedium = bodyMedium.hyphenated(),
        bodySmall = bodySmall.hyphenated(),
        labelLarge = labelLarge.hyphenated(),
        labelMedium = labelMedium.hyphenated(),
        labelSmall = labelSmall.hyphenated(),
    )
}
