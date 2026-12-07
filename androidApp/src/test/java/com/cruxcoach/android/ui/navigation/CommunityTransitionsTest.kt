package com.cruxcoach.android.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which transition each move gets: a short one wherever a community screen takes part (a new screen
 * fades in over the one it covers; Back fades the top one out over the one below), and the
 * navigation's own 700 ms cross-fade for every other move.
 */
class CommunityTransitionsTest {
    private val community = listOf(Routes.COMMUNITY, Routes.COMMUNITY_SEARCH, Routes.COMMUNITY_ROOM, Routes.COMMUNITY_THREAD)
    private val elsewhere = listOf(Routes.SETTINGS, Routes.BOARD_BROWSER, Routes.BUG_REPORT)

    private val shortIn = fadeIn(animationSpec = tween(CommunityTransitions.FADE_MILLIS))
    private val shortOut = fadeOut(animationSpec = tween(CommunityTransitions.FADE_MILLIS))
    private val hold = fadeOut(animationSpec = tween(CommunityTransitions.FADE_MILLIS), targetAlpha = 1f)
    private val defaultIn = fadeIn(animationSpec = tween(700))
    private val defaultOut = fadeOut(animationSpec = tween(700))

    private fun assertShort(from: String?, to: String?) {
        val move = "$from -> $to"
        assertTrue(move, CommunityTransitions.involves(from, to))
        assertEquals(move, shortIn, CommunityTransitions.enter(from, to))
        assertEquals(move, hold, CommunityTransitions.exit(from, to))
        assertEquals(move, EnterTransition.None, CommunityTransitions.popEnter(from, to))
        assertEquals(move, shortOut, CommunityTransitions.popExit(from, to))
    }

    @Test
    fun withinTheCommunity_everyMoveIsShort() {
        for (from in community) for (to in community) assertShort(from, to)
    }

    @Test
    fun intoAndOutOfTheCommunity_bothScreensMoveShort() {
        for (outside in elsewhere + listOf<String?>(null)) {
            for (inside in community) {
                assertShort(outside, inside)
                assertShort(inside, outside)
            }
        }
    }

    @Test
    fun everyOtherMove_keepsTheNavigationsOwnCrossFade() {
        for (from in elsewhere + listOf<String?>(null)) {
            for (to in elsewhere) {
                val move = "$from -> $to"
                assertFalse(move, CommunityTransitions.involves(from, to))
                assertEquals(move, defaultIn, CommunityTransitions.enter(from, to))
                assertEquals(move, defaultOut, CommunityTransitions.exit(from, to))
                assertEquals(move, defaultIn, CommunityTransitions.popEnter(from, to))
                assertEquals(move, defaultOut, CommunityTransitions.popExit(from, to))
            }
        }
    }

    @Test
    fun theShortFade_staysWithinAFifthOfASecond() {
        assertTrue(CommunityTransitions.FADE_MILLIS in 1..200)
    }
}
