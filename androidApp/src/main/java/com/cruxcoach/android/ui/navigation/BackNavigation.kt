package com.cruxcoach.android.ui.navigation

import androidx.navigation.NavController

/**
 * Back from a screen's own arrow, or once the screen has done its job.
 *
 * Never closes the first screen, which the plain [NavController.popBackStack] does: the leaving screen stays on top
 * and clickable while it fades out, every further tap on its arrow popped one more entry, in the end the first one
 * too, and NavHost draws nothing for an empty back stack. That was a black screen until the app was closed. System
 * Back never got there, it only works above the first screen.
 *
 * @return whether a screen was closed.
 */
internal fun NavController.goBack(): Boolean = previousBackStackEntry != null && popBackStack()

/**
 * A climb from a link. It replaces an already-open climb detail: the detail VM reads its climbUuid once at init from
 * SavedStateHandle, so reusing the entry via launchSingleTop would keep the old climb.
 *
 * Not when that would close the climb editor: it stands above the detail it was opened from, and an edited climb's
 * changes are nowhere else. The linked climb then opens on top, and Back leads into the editor again.
 */
internal fun NavController.openLinkedClimb(route: String) {
    val detailOnTop = currentDestination?.route == Routes.BOARD_CLIMB_DETAIL
    val editing = runCatching { getBackStackEntry(Routes.CLIMB_CREATOR) }.isSuccess
    navigate(route) {
        launchSingleTop = true
        if (detailOnTop || !editing) popUpTo(Routes.BOARD_CLIMB_DETAIL) { inclusive = true }
    }
}
