package com.flockyou.ui.components

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.flockyou.ui.theme.FlockTheme

/**
 * True when the user has turned animations off (developer option / accessibility
 * "Remove animations": `Settings.Global.ANIMATOR_DURATION_SCALE == 0`).
 *
 * Read once per composition entry and re-read on every ON_RESUME, since the setting can change
 * while the app is in the background.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val resumeTick = remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick.intValue++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val tick = resumeTick.intValue
    return remember(context, tick) {
        val scale = try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        } catch (e: Exception) {
            1f
        }
        scale == 0f
    }
}

/**
 * A pulse value in 0f..1f that cycles 0 -> 1 -> 0 every [periodMillis] while [active] and the
 * user has not turned animations off. When inactive (or reduced motion) it snaps to 0f and the
 * animation coroutine ends; nothing keeps running in the background.
 *
 * Rule: read `.value` ONLY inside `Modifier.graphicsLayer { }`, `drawBehind { }` or a Canvas
 * draw lambda, so only the draw/layer phase re-runs per frame. Never read it in composition or
 * in size/padding modifiers.
 */
@Composable
fun rememberPulse(
    active: Boolean,
    periodMillis: Int = FlockTheme.motion.pulse
): State<Float> {
    val reduced = rememberReducedMotion()
    val anim = remember { Animatable(0f) }
    LaunchedEffect(active, reduced, periodMillis) {
        if (!active || reduced) {
            anim.snapTo(0f)
            return@LaunchedEffect
        }
        val half = (periodMillis / 2).coerceAtLeast(1)
        while (true) {
            anim.animateTo(1f, tween(durationMillis = half, easing = FastOutSlowInEasing))
            anim.animateTo(0f, tween(durationMillis = half, easing = FastOutSlowInEasing))
        }
    }
    return anim.asState()
}

/**
 * A sweep angle in degrees that loops linearly 0 -> 360 every [periodMillis] while [active] and
 * the user has not turned animations off. When inactive (or reduced motion) it snaps to 0f and
 * the animation coroutine ends.
 *
 * Rule: read `.value` ONLY inside `Modifier.graphicsLayer { }`, `drawBehind { }` or a Canvas
 * draw lambda, never in composition or in size/padding modifiers.
 */
@Composable
fun rememberSweepDegrees(
    active: Boolean,
    periodMillis: Int = FlockTheme.motion.sweep
): State<Float> {
    val reduced = rememberReducedMotion()
    val anim = remember { Animatable(0f) }
    LaunchedEffect(active, reduced, periodMillis) {
        if (!active || reduced) {
            anim.snapTo(0f)
            return@LaunchedEffect
        }
        val period = periodMillis.coerceAtLeast(1)
        while (true) {
            // Continue from wherever the sweep is (e.g. after a re-key) at constant speed.
            val start = anim.value % 360f
            anim.snapTo(start)
            val remaining = (period * (1f - start / 360f)).toInt().coerceAtLeast(1)
            anim.animateTo(360f, tween(durationMillis = remaining, easing = LinearEasing))
            anim.snapTo(0f)
        }
    }
    return anim.asState()
}
