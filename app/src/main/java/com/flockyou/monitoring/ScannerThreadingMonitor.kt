package com.flockyou.monitoring

import android.os.Debug
import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Samples what can really be measured about the scanning process while scanning runs: heap,
 * native heap, thread count and the number of connected IPC clients.
 *
 * It holds no figures per scanner. Whether a detector runs, stalls, fails or was restarted is
 * tracked by the watchdog (`DetectorHealthStatus`, ScanningServiceHealth.kt).
 */
@Singleton
class ScannerThreadingMonitor @Inject constructor() {

    companion object {
        private const val TAG = "ThreadingMonitor"
        private const val SNAPSHOT_INTERVAL_MS = 1_000L
        // The process thread count is refreshed far less often than the snapshot: it used to
        // walk every thread's stack (Thread.getAllStackTraces) once a second all session.
        private const val THREAD_COUNT_REFRESH_MS = 30_000L
        private const val BYTES_PER_MB = 1024 * 1024
    }

    private val monitorScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var snapshotJob: Job? = null

    @Volatile private var ipcClientCount = 0
    @Volatile private var cachedThreadCount: Int? = null
    @Volatile private var threadCountSampledAt = 0L

    private val _systemState = MutableStateFlow<SystemThreadingState?>(null)

    /** The latest sample; null until the first one was taken. */
    val systemState: StateFlow<SystemThreadingState?> = _systemState.asStateFlow()

    /** Start sampling - call when scanning starts. */
    fun startMonitoring() {
        snapshotJob?.cancel()
        snapshotJob = monitorScope.launch {
            while (isActive) {
                try {
                    captureSnapshot()
                } catch (e: Exception) {
                    Log.e(TAG, "Error sampling the scanning process", e)
                }
                delay(SNAPSHOT_INTERVAL_MS)
            }
        }
    }

    /** Stop sampling - call when scanning stops. The last sample stays, with its time. */
    fun stopMonitoring() {
        snapshotJob?.cancel()
        snapshotJob = null
    }

    fun updateIpcClientCount(count: Int) {
        ipcClientCount = count
    }

    internal fun captureSnapshot(now: Long = System.currentTimeMillis()) {
        val runtime = Runtime.getRuntime()
        _systemState.value = SystemThreadingState(
            timestamp = now,
            processThreadCount = processThreadCount(now),
            heapUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / BYTES_PER_MB,
            heapMaxMb = runtime.maxMemory() / BYTES_PER_MB,
            nativeHeapMb = Debug.getNativeHeapAllocatedSize() / BYTES_PER_MB,
            ipcConnectedClients = ipcClientCount
        )
    }

    private fun processThreadCount(now: Long): Int? {
        cachedThreadCount?.let { if (now - threadCountSampledAt in 0 until THREAD_COUNT_REFRESH_MS) return it }
        cachedThreadCount = readProcThreadCount() ?: try {
            Thread.getAllStackTraces().size
        } catch (e: Exception) {
            null
        }
        threadCountSampledAt = now
        return cachedThreadCount
    }

    /** "Threads:" from /proc/self/status: the kernel's count, no stack walking. */
    private fun readProcThreadCount(): Int? = try {
        java.io.File("/proc/self/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("Threads:") }
                ?.substringAfter("Threads:")?.trim()?.toIntOrNull()
        }
    } catch (e: Exception) {
        null
    }

    /** One sample of the scanning process. [processThreadCount] is null when it could not be read. */
    data class SystemThreadingState(
        val timestamp: Long,
        val processThreadCount: Int?,
        val heapUsedMb: Long,
        val heapMaxMb: Long,
        val nativeHeapMb: Long,
        val ipcConnectedClients: Int
    )
}
