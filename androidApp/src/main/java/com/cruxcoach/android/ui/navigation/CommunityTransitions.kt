package com.cruxcoach.android.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut

/**
 * Moving into, out of and within the community: short, so a tapped room, or the list after Back,
 * is there at once. The navigation's own cross-fade takes 700 ms, with both screens drawn all
 * along. Here a new screen fades in over the one it covers, which stays as it is, and Back fades
 * the top screen out over the one below. Every other move keeps the navigation's cross-fade.
 * The NavHost asks with the route patterns of both screens ([from], [to]).
 */
internal object CommunityTransitions {
    const val FADE_MILLIS = 150

    private val routes = setOf(Routes.COMMUNITY, Routes.COMMUNITY_SEARCH, Routes.COMMUNITY_ROOM, Routes.COMMUNITY_THREAD)

    /** navigation-compose's own transitions (NavHost's defaults in 2.9.7), for every other move. */
    private val DEFAULT_ENTER = fadeIn(animationSpec = tween(700))
    private val DEFAULT_EXIT = fadeOut(animationSpec = tween(700))

    fun involves(from: String?, to: String?): Boolean = from in routes || to in routes

    /** The new screen, on top. */
    fun enter(from: String?, to: String?): EnterTransition =
        if (involves(from, to)) fadeIn(animationSpec = tween(FADE_MILLIS)) else DEFAULT_ENTER

    /**
     * The covered screen stays fully drawn while the new one fades in over it. A fade-out to full
     * opacity leaves it unchanged on screen; its only effect is that the screen is kept until that
     * [FADE_MILLIS] tween has run, because AnimatedContent removes an exiting screen once its exit
     * animations are done. [ExitTransition.None] has nothing to run, so the covered screen would be
     * removed on the first frame and the plain background behind the NavHost would show through
     * the half-transparent new screen.
     */
    fun exit(from: String?, to: String?): ExitTransition =
        if (involves(from, to)) fadeOut(animationSpec = tween(FADE_MILLIS), targetAlpha = 1f) else DEFAULT_EXIT

    /** Back: the screen below stands as it was. */
    fun popEnter(from: String?, to: String?): EnterTransition =
        if (involves(from, to)) EnterTransition.None else DEFAULT_ENTER

    /** Back: the screen left, on top, fades out. */
    fun popExit(from: String?, to: String?): ExitTransition =
        if (involves(from, to)) fadeOut(animationSpec = tween(FADE_MILLIS)) else DEFAULT_EXIT
}
