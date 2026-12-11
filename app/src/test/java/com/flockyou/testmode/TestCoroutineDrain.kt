package com.flockyou.testmode

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Cancels the coroutines owned by a test-mode object (a mock scanner, the orchestrator and
 * the scanners it holds) and waits until they have really finished.
 *
 * These classes launch on Dispatchers.Default and their `stop()` / `destroy()` only cancel.
 * An iteration that is already running goes on after the test method returns, and what it
 * then does (logging through an `android.util.Log` mock another test class has since removed)
 * throws in a coroutine nobody awaits. kotlinx-coroutines-test reports that against whichever
 * `runTest` starts next in the same JVM, so an unrelated test fails now and then.
 *
 * The scopes are private, hence reflection: every field holding a [Job] or a
 * [CoroutineScope] is cancelled and joined, and fields holding other test-mode objects are
 * followed.
 */
internal object TestCoroutineDrain {

    private const val TIMEOUT_MS = 10_000L

    fun drain(vararg owners: Any?) {
        val jobs = LinkedHashSet<Job>()
        val seen = HashSet<Int>()
        owners.filterNotNull().forEach { collect(it, jobs, seen) }
        runBlocking {
            for (job in jobs) {
                checkNotNull(withTimeoutOrNull(TIMEOUT_MS) { job.cancelAndJoin() }) {
                    "A test-mode coroutine did not finish within $TIMEOUT_MS ms: $job"
                }
            }
        }
    }

    private fun collect(owner: Any, jobs: MutableSet<Job>, seen: MutableSet<Int>) {
        if (!seen.add(System.identityHashCode(owner))) return
        var type: Class<*>? = owner.javaClass
        while (type != null && type.name.startsWith("com.flockyou.testmode")) {
            for (field in type.declaredFields) {
                if (java.lang.reflect.Modifier.isStatic(field.modifiers)) continue
                field.isAccessible = true
                when (val value = field.get(owner)) {
                    is Job -> jobs.add(value)
                    is CoroutineScope -> value.coroutineContext[Job]?.let { jobs.add(it) }
                    null -> Unit
                    else -> if (value.javaClass.name.startsWith("com.flockyou.testmode.scanner")) {
                        collect(value, jobs, seen)
                    }
                }
            }
            type = type.superclass
        }
    }
}
