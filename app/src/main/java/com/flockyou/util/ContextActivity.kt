package com.flockyou.util

import android.content.Context
import android.content.ContextWrapper
import androidx.fragment.app.FragmentActivity

/** Upper bound on wrapper depth, so a wrapper that returns itself cannot loop forever. */
private const val MAX_CONTEXT_DEPTH = 32

/**
 * The [FragmentActivity] behind this context, or null when there is none.
 *
 * `LocalContext.current` is the activity only in the activity's own window. Inside a Compose
 * `Dialog` (the lock screen is shown in one) it is a `ContextThemeWrapper` around the
 * activity, so a plain `context as? FragmentActivity` is null there and the biometric prompt,
 * which needs the activity, was never shown. This walks the `baseContext` chain instead.
 */
fun Context.findFragmentActivity(): FragmentActivity? {
    var current: Context? = this
    repeat(MAX_CONTEXT_DEPTH) {
        when (val context = current) {
            is FragmentActivity -> return context
            is ContextWrapper -> current = context.baseContext
            else -> return null
        }
    }
    return null
}
