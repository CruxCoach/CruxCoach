package com.cruxcoach.android.ble

import android.util.Log
import com.cruxcoach.android.data.BoardConstants
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.data.toRemembered
import com.cruxcoach.domain.board.BoardBrand
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The board the app sends to: brand plus the layout and size its LED map comes from. */
internal data class ActiveBoardSelection(
    val brand: BoardBrand,
    val layoutId: Int,
    val productSizeId: Int,
)

/**
 * Releases a board link when the user switches to another board.
 *
 * A send builds its LED map from the ACTIVE board. Switching from a 16 x 12 to
 * a 12 x 12 Kilter while connected used to keep the link, so the next climb
 * lit size-10 positions on the 16 x 12 wall — both brand and size guards pass.
 * The official Kilter app fixed the same in 2.11.3 by disconnecting on a wall
 * switch; this does the same.
 *
 * Two links do not match the selection from the start:
 * - one made during onboarding is made before the board is chosen. It follows
 *   every change and is never released by this policy; the next connection is
 *   bound normally;
 * - one to a board of another brand than the selected one (the mismatch
 *   prompt) is corrected by changing the selection TOWARD the connected board.
 *   It follows until then; after that a change is a switch as on any other
 *   link. Only the size may still change on a board with a single layout: its
 *   catalogue, once downloaded, replaces the size chosen before it.
 *
 * A size the board-size check confirmed on the connected board is no switch
 * either: the user saw that board light the new size's holds, so the link
 * stays and is bound to the corrected size. The board picker saves it only
 * after the check has closed, so the confirmation is kept with the link
 * ([BoardBleConnection.sizeConfirmedOnBoard]), not read from the open check.
 * The same holds for a layout and size accepted for the connected board in the
 * connection sheet
 * ([BoardBleConnection.setupAcceptedForBoard]).
 */
internal class BoardSwitchLinkPolicy {
    private var bound: ActiveBoardSelection? = null
    private var boundToLink = false

    /** The link came up with another brand selected; see the class comment. */
    private var toCorrect = false

    fun onLinkUp(selection: ActiveBoardSelection, connectedBrand: BoardBrand?, onboarded: Boolean) {
        bound = selection
        boundToLink = onboarded && connectedBrand != null && selection.brand == connectedBrand
        toCorrect = onboarded && connectedBrand != null && selection.brand != connectedBrand
    }

    fun onLinkDown() {
        bound = null
        boundToLink = false
        toCorrect = false
    }

    /**
     * @param sizeConfirmedOnBoard the board, layout and size the board-size check confirmed on
     *   the connected board during this link. Only that very size keeps the link: one picked by
     *   hand was never lit, and its LED map may be wrong for the board.
     * @param setupAcceptedForBoard what the climber just accepted for the connected board in
     *   the connection sheet. Unlike a confirmed size it may change the layout.
     * @return true when the link must be released because the user switched boards.
     */
    fun onSelectionChanged(
        selection: ActiveBoardSelection,
        connectedBrand: BoardBrand?,
        onboarded: Boolean,
        sizeConfirmedOnBoard: ActiveBoardSelection? = null,
        setupAcceptedForBoard: ActiveBoardSelection? = null,
    ): Boolean {
        val previous = bound ?: return false
        if (selection == previous) return false
        val sameBoard = selection.brand == previous.brand && selection.layoutId == previous.layoutId
        if (sameBoard && selection == sizeConfirmedOnBoard) {
            bound = selection
            return false
        }
        if (selection.brand == connectedBrand && selection == setupAcceptedForBoard) {
            bound = selection
            return false
        }
        if (boundToLink) return true
        if (toCorrect && previous.brand == connectedBrand) {
            val sizeFromCatalogue = sameBoard && selection.brand in BoardConstants.AURORA_SINGLE_LAYOUT_DEFAULTS
            if (!sizeFromCatalogue) return true
        }
        bound = selection
        return false
    }
}

/** Runs [BoardSwitchLinkPolicy] on the app's one link. Call on Main: disconnect() drives the GATT. */
internal suspend fun releaseLinkOnBoardSwitch(connection: BoardBleConnection, userPreferences: UserPreferences) {
    val policy = BoardSwitchLinkPolicy()
    var linkWasUp = false
    val linkUp = connection.connectionState
        .map { it == ConnectionState.CONNECTED || it == ConnectionState.SENDING }
        .distinctUntilChanged()
    combine(userPreferences.activeBoardSelection, linkUp) { board, up -> board to up }.collect { (board, up) ->
        val connectedBrand = connection.connectedBoardBrand.value
        when {
            up && !linkWasUp ->
                policy.onLinkUp(board, connectedBrand, userPreferences.isAppSetUp())
            !up && linkWasUp -> policy.onLinkDown()
            up && policy.onSelectionChanged(
                board, connectedBrand, userPreferences.isAppSetUp(),
                sizeConfirmedOnBoard = connection.sizeConfirmedOnBoard,
                setupAcceptedForBoard = connection.setupAcceptedForBoard,
            ) -> {
                Log.i("BoardSwitchLinkPolicy", "Active board switched to $board while connected — releasing the link")
                val released = connection.connectedBoardDescriptor.value
                connection.disconnect()
                if (released != null && !released.isCruxRelay && released.boardBrand == board.brand) {
                    userPreferences.noteRememberedBoardSetupChanged(released.toRemembered())
                }
            }
        }
        linkWasUp = up
    }
}
