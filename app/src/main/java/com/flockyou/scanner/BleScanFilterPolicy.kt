package com.flockyou.scanner

import android.bluetooth.le.ScanFilter
import android.os.Build

/**
 * Which scan filters to pass to `BluetoothLeScanner.startScan` so that BLE scanning keeps
 * running while the screen is off, without narrowing what the app sees.
 *
 * ## What the platform does (AOSP packages/modules/Bluetooth, read 2026-12)
 *
 * `android/app/src/com/android/bluetooth/le_scan/ScanManager.java` (main, android-15.0.0_r1,
 * android-16.0.0_r1):
 * - `requiresScreenOn(client)` is `!isOpportunistic && !isFilteredScan(client)`. A scan that
 *   requires the screen is not started while the screen is off ("Cannot start unfiltered scan in
 *   screen-off") and `handleSuspendScans()` stops running ones on screen-off ("suspend scan").
 *   That is the 46 % suspended time seen in the test drive (startScan was called with null).
 * - `isFilteredScan(client)` is true only when the filter list holds at least one filter with
 *   `!filter.isAllFieldsEmpty()`. A list containing only `ScanFilter.Builder().build()` is NOT
 *   a filtered scan there.
 *
 * Older stacks (packages/apps/Bluetooth `src/com/android/bluetooth/gatt/ScanManager.java`,
 * android-8.1.0_r1 through android-14.0.0_r1): `isFiltered = filters != null &&
 * !filters.isEmpty()`, so a list holding one empty filter already counts as filtered.
 * android-8.0.0_r1 has no screen-off suspension at all.
 *
 * How filters are matched (main):
 * - `ScanController.matchesFilters()` delivers a result when ANY filter in the list matches,
 *   and `framework/java/android/bluetooth/le/ScanFilter.java` `matches()` returns true for a
 *   filter with every field unset. So an empty filter in the list lets every advertisement
 *   through on the host side.
 * - `ScanManager.configureScanFilters()` programs one controller filter per ScanFilter with
 *   the feature selection from `ScanFilterQueue`; an empty filter has feature selection 0, the
 *   same value as `ALL_PASS_FILTER_SELECTION`. When the list is longer than the free offload
 *   slots, `shouldUseAllPassFilter()` falls back to one ALL_PASS controller filter and the host
 *   matching above. Neither case drops advertisements that the host filters accept.
 * - `ScanFilter.matches()` checks an advertising-data-type filter as "the AD type is present and
 *   its data starts with the filter data"; with empty data that is "the AD type is present".
 *   `setAdvertisingDataType(type)` alone leaves the data null, which `matchesPartialData` would
 *   dereference, so the data is always given as an empty array via
 *   `setAdvertisingDataTypeWithData` (API 33+).
 *
 * ## Strict rule (Android 17)
 * Reported from a device on Android 17 (GrapheneOS 2026120600) by reading its Bluetooth module
 * source and from its logs, 2026-12-10; not yet checked against a public AOSP tag:
 * `ScanClient.isFiltered` is, behind `Flags.anyEmptyFilterMeansUnfiltered()` (b/507764599),
 * `filters.isNotEmpty() && filters.none { it.isAllFieldsEmpty }`: one empty filter anywhere in
 * the list makes the whole scan unfiltered. v0.0.6 passed an empty filter plus the AD-type
 * filters and every screen-off scan on that device was suspended ("Cannot start unfiltered
 * scan in screen-off", about 78 s suspended per 78 s scan). So a list must never mix an empty
 * filter with real ones.
 *
 * ## What is used
 * - Screen on: no filters (exactly the scan the app always ran).
 * - Screen off: [screenOffFilterSpecs]:
 *   - before API 33: one empty filter. On 8.1-14 stacks it alone makes the scan "filtered",
 *     and it passes every advertisement (host match + all-pass controller filter). AD-type
 *     filters do not exist there.
 *   - API 33+: one filter per AD type the detectors read (flags, service UUID lists, local
 *     name, service data, manufacturer data) and no empty filter. That is "filtered" under
 *     both the any-non-empty rule (15, 16) and the strict rule (17). It covers every
 *     advertisement the app can match on: the app matches names, service UUIDs, service data
 *     and manufacturer data, and judges behaviour (rate, rotation) from those same adverts.
 *     An advert carrying none of these structures (for example TX power alone) is not
 *     delivered with the screen off; no detector can match such an advert.
 *     The constants are the Bluetooth SIG "Common Data Types" values as exposed by
 *     `android.bluetooth.le.ScanRecord.DATA_TYPE_*`.
 * - If a filtered start fails (offload resources, unsupported feature), the caller records it
 *   in [FilteredScanFallback] and restarts with null filters: today's behaviour, suspended with
 *   the screen off but never worse than before.
 *
 * This is the same on sideload, system and OEM builds: the stack decides "filtered" from the
 * filter list only; privileged apps get no exemption from the screen-off suspension.
 */
object BleScanFilterPolicy {

    /** Platform-independent description of one filter (unit-testable without android.jar). */
    sealed class FilterSpec {
        /** `ScanFilter.Builder().build()`: matches everything. */
        object MatchAll : FilterSpec()

        /** Matches adverts that carry AD structure [adType] (any content). API 33+. */
        data class AdTypePresent(val adType: Int) : FilterSpec()
    }

    /**
     * AD types the detectors use. Values: Bluetooth SIG Assigned Numbers, "Common Data Types",
     * as published in `android.bluetooth.le.ScanRecord.DATA_TYPE_*` (API 33). Kept as literals
     * so the list can be built and tested on older SDKs; [adTypeConstantsMatchPlatform] checks
     * them against the platform constants at runtime on API 33+.
     */
    val SCREEN_OFF_AD_TYPES: List<Int> = listOf(
        0x01, // DATA_TYPE_FLAGS: present in nearly every connectable / discoverable advert
        0x02, // DATA_TYPE_SERVICE_UUIDS_16_BIT_PARTIAL
        0x03, // DATA_TYPE_SERVICE_UUIDS_16_BIT_COMPLETE
        0x04, // DATA_TYPE_SERVICE_UUIDS_32_BIT_PARTIAL
        0x05, // DATA_TYPE_SERVICE_UUIDS_32_BIT_COMPLETE
        0x06, // DATA_TYPE_SERVICE_UUIDS_128_BIT_PARTIAL
        0x07, // DATA_TYPE_SERVICE_UUIDS_128_BIT_COMPLETE
        0x08, // DATA_TYPE_LOCAL_NAME_SHORT
        0x09, // DATA_TYPE_LOCAL_NAME_COMPLETE
        0x16, // DATA_TYPE_SERVICE_DATA_16_BIT
        0x20, // DATA_TYPE_SERVICE_DATA_32_BIT
        0x21, // DATA_TYPE_SERVICE_DATA_128_BIT
        0xFF  // DATA_TYPE_MANUFACTURER_SPECIFIC_DATA
    )

    /** Filters for a scan started while the screen is off, on [sdkInt]. Never empty. */
    fun screenOffFilterSpecs(sdkInt: Int): List<FilterSpec> =
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            // No empty filter here: see "Strict rule" in the class comment
            SCREEN_OFF_AD_TYPES.map { FilterSpec.AdTypePresent(it) }
        } else {
            listOf(FilterSpec.MatchAll)
        }

    /**
     * Filter specs for a scan start: null (unfiltered, today's behaviour) while the screen is
     * on or after filtered scans failed, otherwise [screenOffFilterSpecs].
     */
    fun filterSpecsFor(screenInteractive: Boolean, filtersUsable: Boolean, sdkInt: Int): List<FilterSpec>? =
        if (screenInteractive || !filtersUsable) null else screenOffFilterSpecs(sdkInt)

    /** Android [ScanFilter]s for [specs]; null stays null (unfiltered scan). */
    fun toScanFilters(specs: List<FilterSpec>?): List<ScanFilter>? = specs?.mapNotNull { spec ->
        when (spec) {
            FilterSpec.MatchAll -> ScanFilter.Builder().build()
            is FilterSpec.AdTypePresent ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ScanFilter.Builder()
                        .setAdvertisingDataTypeWithData(spec.adType, ByteArray(0), ByteArray(0))
                        .build()
                } else null
        }
    }

    /** Filters to pass to startScan for the current screen state, or null for an unfiltered scan. */
    fun scanFiltersFor(screenInteractive: Boolean, filtersUsable: Boolean): List<ScanFilter>? {
        // Should the literals ever disagree with the platform, leave the AD-type filters out
        // rather than filter on the wrong structures (the empty filter is used instead).
        val sdk = if (adTypeConstantsMatchPlatform()) Build.VERSION.SDK_INT
        else minOf(Build.VERSION.SDK_INT, Build.VERSION_CODES.S_V2)
        return toScanFilters(filterSpecsFor(screenInteractive, filtersUsable, sdk))
    }

    /** True when the literal AD types equal the platform constants (API 33+ only; else true). */
    fun adTypeConstantsMatchPlatform(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return SCREEN_OFF_AD_TYPES == listOf(
            android.bluetooth.le.ScanRecord.DATA_TYPE_FLAGS,
            android.bluetooth.le.ScanRecord.DATA_TYPE_SERVICE_UUIDS_16_BIT_PARTIAL,
            android.bluetooth.le.ScanRecord.DATA_TYPE_SERVICE_UUIDS_16_BIT_COMPLETE,
            android.bluetooth.le.ScanRecord.DATA_TYPE_SERVICE_UUIDS_32_BIT_PARTIAL,
            android.bluetooth.le.ScanRecord.DATA_TYPE_SERVICE_UUIDS_32_BIT_COMPLETE,
            android.bluetooth.le.ScanRecord.DATA_TYPE_SERVICE_UUIDS_128_BIT_PARTIAL,
            android.bluetooth.le.ScanRecord.DATA_TYPE_SERVICE_UUIDS_128_BIT_COMPLETE,
            android.bluetooth.le.ScanRecord.DATA_TYPE_LOCAL_NAME_SHORT,
            android.bluetooth.le.ScanRecord.DATA_TYPE_LOCAL_NAME_COMPLETE,
            android.bluetooth.le.ScanRecord.DATA_TYPE_SERVICE_DATA_16_BIT,
            android.bluetooth.le.ScanRecord.DATA_TYPE_SERVICE_DATA_32_BIT,
            android.bluetooth.le.ScanRecord.DATA_TYPE_SERVICE_DATA_128_BIT,
            android.bluetooth.le.ScanRecord.DATA_TYPE_MANUFACTURER_SPECIFIC_DATA
        )
    }

    /**
     * Remembers that a filtered start failed, so the next starts use null filters (today's
     * behaviour) for [retryAfterMs] before filters are tried again. Thread-safe.
     */
    class FilteredScanFallback(private val retryAfterMs: Long = 30 * 60 * 1000L) {
        @Volatile private var failedAt: Long? = null

        fun filtersUsable(now: Long = System.currentTimeMillis()): Boolean {
            val at = failedAt ?: return true
            return now - at >= retryAfterMs
        }

        fun recordFilteredFailure(now: Long = System.currentTimeMillis()) {
            failedAt = now
        }

        /**
         * Whether a start failure with [errorCode] on a filtered scan should switch to the
         * unfiltered fallback. "Already started" means the scan runs and is not a failure.
         * "Scanning too frequently" is the per-app start-rate limit (ScanController
         * `registerScanner`: `isScanningTooFrequently()` for non-privileged callers); it says
         * nothing about the filters, and falling back on it would leave the scan suspended
         * with the screen off for the whole retry period.
         */
        fun shouldFallBack(errorCode: Int, wasFiltered: Boolean): Boolean =
            wasFiltered &&
                errorCode != SCAN_FAILED_ALREADY_STARTED &&
                errorCode != SCAN_FAILED_SCANNING_TOO_FREQUENTLY

        companion object {
            /** android.bluetooth.le.ScanCallback.SCAN_FAILED_ALREADY_STARTED */
            const val SCAN_FAILED_ALREADY_STARTED = 1
            /** android.bluetooth.le.ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY */
            const val SCAN_FAILED_SCANNING_TOO_FREQUENTLY = 6
        }
    }
}
