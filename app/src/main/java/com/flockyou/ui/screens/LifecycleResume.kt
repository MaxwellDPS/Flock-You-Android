package com.flockyou.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/**
 * A counter that increases every time the host lifecycle reaches ON_RESUME.
 *
 * Use it as a `remember` key for values read from the system that can change while the app is
 * in the background (permissions granted in system settings, biometrics enrolled, ...):
 * `val granted = remember(resumeTick) { checkPermission() }`. The value is recomputed once per
 * resume, not on every recomposition.
 */
@Composable
internal fun rememberResumeTick(): State<Int> {
    val lifecycleOwner = LocalLifecycleOwner.current
    val tick = remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick.intValue++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return tick
}
