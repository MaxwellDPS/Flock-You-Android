package com.flockyou.monitoring

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Bounded buffer of raw radio observations captured before the first unlock after boot.
 *
 * Lives in DEVICE-PROTECTED storage, the only storage available before first unlock. It is
 * written by the OEM-only `com.flockyou.directboot.DirectBootReceiver` and is meant to be
 * drained once by the scanning service after the user unlocks, where the observations go
 * through the normal detection pipeline.
 *
 * Constraints this class must keep:
 *  - No Hilt, no DataStore, no Room/SQLCipher, no (Encrypted)SharedPreferences: all of those
 *    live in credential-protected storage and throw before unlock.
 *  - Only plain files under `createDeviceProtectedStorageContext().filesDir`.
 *  - Hard caps on entries and bytes, so a hostile RF environment cannot fill the partition.
 *
 * Privacy note: device-protected storage is encrypted with a key that is available as soon
 * as the device boots, so this buffer is NOT protected by the user's credential the way the
 * SQLCipher database is. It holds only timestamp, kind, address, name and RSSI, is capped, and
 * is deleted on [drain]. Emergency-wipe code should also call [clear].
 */
object DirectBootObservationBuffer {
    private const val TAG = "DirectBootBuffer"
    private const val DIR_NAME = "directboot"
    private const val FILE_NAME = "observations.tsv"

    const val MAX_ENTRIES = 2000
    const val MAX_BYTES = 512L * 1024L
    private const val MAX_NAME_LENGTH = 64

    const val KIND_BLE = "BLE"

    data class Observation(
        val timestampMs: Long,
        val kind: String,
        val address: String,
        val name: String?,
        val rssi: Int
    )

    private val lock = Any()

    private fun bufferFile(context: Context): File {
        val deContext = context.createDeviceProtectedStorageContext()
        return File(File(deContext.filesDir, DIR_NAME), FILE_NAME)
    }

    /**
     * Append observations, dropping whatever does not fit under the caps.
     * @return number of observations actually written
     */
    fun append(context: Context, observations: List<Observation>): Int = synchronized(lock) {
        if (observations.isEmpty()) return 0
        try {
            val file = bufferFile(context)
            file.parentFile?.mkdirs()

            var entries = if (file.exists()) countLines(file) else 0
            var bytes = if (file.exists()) file.length() else 0L
            if (entries >= MAX_ENTRIES || bytes >= MAX_BYTES) return 0

            val out = StringBuilder()
            var written = 0
            for (obs in observations) {
                val line = encode(obs)
                // MAX_BYTES is a size on disk: count UTF-8 bytes, not UTF-16 chars
                val lineBytes = line.toByteArray(Charsets.UTF_8).size
                if (entries >= MAX_ENTRIES || bytes + lineBytes > MAX_BYTES) break
                out.append(line)
                entries++
                bytes += lineBytes
                written++
            }
            if (written > 0) file.appendText(out.toString(), Charsets.UTF_8)
            written
        } catch (e: Exception) {
            Log.w(TAG, "Failed to append direct-boot observations: ${e.message}")
            0
        }
    }

    /** Read every buffered observation and delete the buffer. Call after unlock. */
    fun drain(context: Context): List<Observation> = synchronized(lock) {
        try {
            val file = bufferFile(context)
            if (!file.exists()) return emptyList()
            val result = file.readLines(Charsets.UTF_8).mapNotNull { decode(it) }
            if (!file.delete()) Log.w(TAG, "Could not delete direct-boot buffer after drain")
            result
        } catch (e: Exception) {
            Log.w(TAG, "Failed to drain direct-boot observations: ${e.message}")
            emptyList()
        }
    }

    /** Delete the buffer without reading it (emergency wipe, feature disabled). */
    fun clear(context: Context): Unit = synchronized(lock) {
        try {
            bufferFile(context).delete()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear direct-boot buffer: ${e.message}")
        }
    }

    fun size(context: Context): Int = synchronized(lock) {
        try {
            val file = bufferFile(context)
            if (file.exists()) countLines(file) else 0
        } catch (e: Exception) {
            0
        }
    }

    private fun countLines(file: File): Int = file.useLines(Charsets.UTF_8) { it.count() }

    private fun sanitize(value: String?): String =
        (value ?: "").replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').take(MAX_NAME_LENGTH)

    internal fun encode(obs: Observation): String =
        "${obs.timestampMs}\t${sanitize(obs.kind)}\t${sanitize(obs.address)}\t${sanitize(obs.name)}\t${obs.rssi}\n"

    internal fun decode(line: String): Observation? {
        val parts = line.split('\t')
        if (parts.size != 5) return null
        val ts = parts[0].toLongOrNull() ?: return null
        val rssi = parts[4].toIntOrNull() ?: return null
        if (parts[2].isEmpty()) return null
        return Observation(ts, parts[1], parts[2], parts[3].ifEmpty { null }, rssi)
    }
}
