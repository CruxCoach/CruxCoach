package com.cruxcoach.android.communityclient

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/**
 * A timeline's screen (a room, a DM, a thread): the bars on top ([top]: the app bar, the chips and
 * lines under it), the timeline with the snackbar at its foot, and the bar at the bottom ([bottom]:
 * the composer, the join or read-only bar; null where there is none), all in one column. The
 * timeline's height comes from the bars of the same frame.
 *
 * In a Scaffold the content reads the bars' heights from a state the Scaffold writes as it
 * measures. A room opened cold gets its chips, its composer and its rows in one frame; when that
 * frame also measured the whole window, the content was measured before the Scaffold, against the
 * bars of the frame before: the newest row stood under the composer, and a frame later every row
 * moved up by the composer's height (device round 3d, G3d-1). Here every bar is a child of the
 * column itself: one that comes or goes measures the column, and the timeline in it, first.
 * [modifier] goes to the timeline's box.
 */
@Composable
internal fun TimelineFrame(
    snackbar: SnackbarHostState,
    top: @Composable ColumnScope.() -> Unit,
    bottom: (@Composable ColumnScope.() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    // As a Scaffold pads its content: the system bars' sides, and their bottom where no bar is;
    // without what a screen around it took already.
    val insets = ScaffoldDefaults.contentWindowInsets
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            top()
            Box(modifier.weight(1f).fillMaxWidth().windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal))) {
                content()
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
            }
            if (bottom != null) bottom() else Spacer(Modifier.windowInsetsBottomHeight(insets))
        }
    }
}
