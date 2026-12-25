package com.cruxcoach.android.ui.common

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity

/**
 * Whether the on-screen keyboard is open. It leaves little more than half of a small screen: what only leads
 * elsewhere (a tab bar, a round button) makes room then for what is typed and found.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun keyboardOpen(): Boolean = WindowInsets.isImeVisible

/** From here on a font is so large that what stands around a search leaves no room above the keyboard for a result. */
const val LARGE_FONT_SCALE = 1.3f

/**
 * Whether a search for [query] has only the strip that a large font leaves above the keyboard. What merely stands
 * around it (a title, filters nobody has set) steps aside then, and is back once the keyboard closes or the field is
 * empty.
 */
@Composable
fun searchIsCramped(query: String): Boolean =
    query.isNotEmpty() && LocalDensity.current.fontScale >= LARGE_FONT_SCALE && keyboardOpen()
