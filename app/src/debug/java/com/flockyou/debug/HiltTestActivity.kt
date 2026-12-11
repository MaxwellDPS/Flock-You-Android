package com.flockyou.debug

import androidx.activity.ComponentActivity
import dagger.hilt.android.AndroidEntryPoint

/**
 * DEBUG-ONLY empty Hilt host activity for instrumented Compose tests.
 *
 * `createComposeRule()` hosts content in a plain `ComponentActivity`, which is not a Hilt entry
 * point, so any screen that calls `hiltViewModel()` crashes there. Tests that render such a
 * screen use `createAndroidComposeRule<HiltTestActivity>()` (with `HiltAndroidRule` at order 0)
 * and call `setContent { ... }` on the rule.
 *
 * Registered in the debug manifest with `exported="false"` and no intent filters, so nothing
 * outside the app (or its instrumentation) can start it.
 */
@AndroidEntryPoint
class HiltTestActivity : ComponentActivity()
