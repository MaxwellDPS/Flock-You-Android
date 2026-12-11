package com.flockyou.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import com.flockyou.ui.theme.DesignTokens

typealias NavEnter = AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition
typealias NavExit = AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition

/**
 * NavHost transitions.
 *
 * - Pushes and pops: Material shared-axis X. The new screen slides in a tenth of the width from the
 *   trailing side while fading in, the old one slides a tenth towards the leading side while fading
 *   out ([DesignTokens.Motion.standard], 300 ms); popping runs the same motion in reverse.
 *   navigation-compose 2.8 drives the pop pair from the predictive back gesture.
 * - Switching between two bottom-bar tabs: a short cross-fade ([DesignTokens.Motion.fast], 150 ms),
 *   no slide, since tabs are peers rather than a hierarchy.
 *
 * With reduced motion (animator duration scale 0) every transition is None.
 */
class NavTransitions private constructor(
    val enter: NavEnter,
    val exit: NavExit,
    val popEnter: NavEnter,
    val popExit: NavExit
) {
    companion object {
        private fun <T> pushSpec(): FiniteAnimationSpec<T> =
            tween(durationMillis = DesignTokens.Motion.standard, easing = FastOutSlowInEasing)

        private fun <T> tabSpec(): FiniteAnimationSpec<T> =
            tween(durationMillis = DesignTokens.Motion.fast, easing = LinearEasing)

        private fun AnimatedContentTransitionScope<NavBackStackEntry>.isTabSwitch(): Boolean =
            initialState.destination.isTabDestination() && targetState.destination.isTabDestination()

        private val animated = NavTransitions(
            enter = {
                if (isTabSwitch()) fadeIn(tabSpec())
                else slideInHorizontally(pushSpec()) { it / 10 } + fadeIn(pushSpec())
            },
            exit = {
                if (isTabSwitch()) fadeOut(tabSpec())
                else slideOutHorizontally(pushSpec()) { -it / 10 } + fadeOut(pushSpec())
            },
            popEnter = {
                if (isTabSwitch()) fadeIn(tabSpec())
                else slideInHorizontally(pushSpec()) { -it / 10 } + fadeIn(pushSpec())
            },
            popExit = {
                if (isTabSwitch()) fadeOut(tabSpec())
                else slideOutHorizontally(pushSpec()) { it / 10 } + fadeOut(pushSpec())
            }
        )

        private val none = NavTransitions(
            enter = { EnterTransition.None },
            exit = { ExitTransition.None },
            popEnter = { EnterTransition.None },
            popExit = { ExitTransition.None }
        )

        /** The transitions to use; [reducedMotion] comes from rememberReducedMotion(). */
        fun of(reducedMotion: Boolean): NavTransitions = if (reducedMotion) none else animated
    }
}

/** True when this destination is one of the bottom-bar tab destinations ([Route.isTabDestination]). */
internal fun NavDestination.isTabDestination(): Boolean =
    hasRoute(Route.Home::class) ||
        hasRoute(Route.Detections::class) ||
        hasRoute(Route.Nearby::class) ||
        hasRoute(Route.Map::class)
