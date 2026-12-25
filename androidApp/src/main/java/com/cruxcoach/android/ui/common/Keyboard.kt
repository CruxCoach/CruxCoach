package com.cruxcoach.android.ui.common

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable

/**
 * Whether the on-screen keyboard is open. It leaves little more than half of a small screen: what only leads
 * elsewhere (a tab bar, a round button) makes room then for what is typed and found.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun keyboardOpen(): Boolean = WindowInsets.isImeVisible
