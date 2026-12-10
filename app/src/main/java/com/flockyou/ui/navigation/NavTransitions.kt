package com.flockyou.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.navigation.NavBackStackEntry
import com.flockyou.ui.theme.DesignTokens

typealias NavEnter = AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition
typealias NavExit = AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition

/**
 * Material shared-axis X transitions for the NavHost: the new screen slides in a tenth of the
 * width from the trailing side while fading in, the old one slides a tenth towards the leading
 * side while fading out; popping runs the same motion in reverse. navigation-compose 2.8 drives
 * the pop pair from the predictive back gesture.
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
        private fun <T> spec(): FiniteAnimationSpec<T> =
            tween(durationMillis = DesignTokens.Motion.standard, easing = FastOutSlowInEasing)

        private val sharedAxisX = NavTransitions(
            enter = { slideInHorizontally(spec()) { it / 10 } + fadeIn(spec()) },
            exit = { slideOutHorizontally(spec()) { -it / 10 } + fadeOut(spec()) },
            popEnter = { slideInHorizontally(spec()) { -it / 10 } + fadeIn(spec()) },
            popExit = { slideOutHorizontally(spec()) { it / 10 } + fadeOut(spec()) }
        )

        private val none = NavTransitions(
            enter = { EnterTransition.None },
            exit = { ExitTransition.None },
            popEnter = { EnterTransition.None },
            popExit = { ExitTransition.None }
        )

        /** The transitions to use; [reducedMotion] comes from rememberReducedMotion(). */
        fun of(reducedMotion: Boolean): NavTransitions = if (reducedMotion) none else sharedAxisX
    }
}
