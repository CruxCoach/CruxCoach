package com.cruxcoach.android.ui.board

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.cruxcoach.android.ble.WallChoice
import com.cruxcoach.android.ble.WallClimb
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.brand
import kotlinx.coroutines.flow.first

/** How long the lit climbs and the choice may take to change one after the other: one answer for both. */
internal const val WALL_SETTLE_MS = 40L

/**
 * "Fits beside": the climbs the lamp could light together with the ones on the wall, by the lamp's own
 * rule. The list and a swipe on the climb page both ask here, so they never disagree with the lamp.
 *
 * Only while [WallClimbPages.several] are wanted.
 */
internal class WallFit(val lit: List<WallClimb>, val choice: WallChoice, private val board: WallClimbBoard) {

    /** The wall has one angle, and what is added is climbed at it. */
    val angle: Int = lit.first().angle

    /** Those of [climbs] that fit; the lit ones are not among them. */
    fun filter(climbs: List<ClimbWithStats>, repository: BoardRepository): List<ClimbWithStats> {
        val limits = board.limits(lit.first().layoutId)
        val stored = repository.getClimbFramesByUuids(climbs.filter { it.frames.isBlank() }.map { it.uuid })
        return climbs.filter { climb ->
            val frames = climb.frames.ifBlank { stored[climb.uuid].orEmpty() }
            if (frames.isBlank() || lit.any { it.uuid == climb.uuid }) return@filter false
            val holds = wallHolds(climb.brand, frames)
            val leds = board.ledsByHold(holds, frames, climb.layoutId)
            val candidate = climb.copy(frames = frames)
                .toWallClimb(angle, holds, board.productSizeId, leds.values.flatten().toSet()) ?: return@filter false
            WallClimbPages.fits(lit, choice, WallCandidate(candidate, leds, isOnePicture(climb.brand, frames)), limits)
        }
    }
}

/**
 * What a swipe on the climb page goes through while only climbs that fit are wanted.
 *
 * @property climbs the list the page was opened from, then the climbs the list has found since.
 * @property shown those of [climbs] that fit, and the lit ones.
 */
internal data class WallSwipe(val climbs: List<String>, val shown: Set<String>, val angle: Int) {
    /** In the order of the list. The page on screen stays, whether it fits or not. */
    fun pages(current: String?): List<String> = climbs.filter { it in shown || it == current }.keeping(current)
}

/** This list with the page on screen in it. */
internal fun List<String>.keeping(current: String?): List<String> = if (current == null || current in this) this else this + current

/** The pages of the climb pager, by climb. They can change under it: [change] is the only way. */
internal class SwipePages(initial: List<String>) {
    var list: List<String> by mutableStateOf(initial)
        private set

    fun at(index: Int): String? = list.getOrNull(index)

    /**
     * Other pages from the next swipe on; the one on screen stays. The pager finds a page that moved only
     * in its neighbourhood, so it is told the number here, in one step with the pages: nothing ever sees
     * the old number with the new pages and opens another climb.
     */
    suspend fun change(pager: PagerState, wanted: (current: String?) -> List<String>) {
        snapshotFlow { pager.isScrollInProgress }.first { !it }
        val current = at(pager.currentPage)
        val next = wanted(current)
        if (next == list) return
        list = next
        pager.requestScrollToPage(next.indexOf(current).coerceAtLeast(0))
    }
}
