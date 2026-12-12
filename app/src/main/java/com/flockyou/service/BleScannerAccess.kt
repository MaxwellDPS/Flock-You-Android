package com.flockyou.service

/**
 * Where the BLE scanner for a scan start comes from.
 *
 * `BluetoothAdapter.getBluetoothLeScanner()` returns null while Bluetooth is off. The service
 * used to take the scanner once in onCreate(): started with Bluetooth off, it kept the null
 * for its whole life, so after Bluetooth was switched on every scan start was a no-op on a
 * null reference while the status said "Active" and the scan heartbeat kept the watchdog quiet.
 *
 * The scanner is therefore acquired at every scan start, and a start is only reported as
 * running when there is a scanner to run it on. Generic so the rule is testable without the
 * Bluetooth classes.
 */
internal object BleScannerAccess {

    sealed interface Outcome<out S>

    /** Bluetooth is on and the adapter handed out [scanner]. */
    data class Ready<S>(val scanner: S) : Outcome<S>

    /** Bluetooth is off: nothing can scan. Reported as Disabled, never as Active. */
    object BluetoothOff : Outcome<Nothing>

    /** Bluetooth reports on but there is no scanner (adapter still starting, or LE unavailable). */
    object ScannerUnavailable : Outcome<Nothing>

    /**
     * @param adapterEnabled the adapter's current state, read now
     * @param acquire asks the adapter for its scanner; called on every start, only when enabled
     */
    fun <S : Any> resolve(adapterEnabled: Boolean, acquire: () -> S?): Outcome<S> {
        if (!adapterEnabled) return BluetoothOff
        val scanner = acquire() ?: return ScannerUnavailable
        return Ready(scanner)
    }
}
