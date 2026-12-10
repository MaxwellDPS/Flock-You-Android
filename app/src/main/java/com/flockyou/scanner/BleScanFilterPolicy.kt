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
 * - Stricter still on the Android 16 QPR2 based tree a Pixel 9 Pro XL ran in the v0.0.6 test:
 *   `ScanClient.isFiltered` is `filters.isNotEmpty() && filters.none { it.isAllFieldsEmpty }`
 *   when the flag `anyEmptyFilterMeansUnfiltered` is on (reported from that tree's source by
 *   its maintainer; not in the AOSP branches read here). ONE empty filter in the list makes
 *   the whole scan unfiltered. v0.0.6 put an empty filter first in the list, and that stack
 *   kept logging "Cannot start unfiltered scan in screen-off" with zero results.
 *   So: never put an empty filter in a list that also has to count as filtered.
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
 * ## What is used
 * - Screen on: no filters (exactly the scan the app always ran, every advertisement).
 * - Screen off: [screenOffFilterSpecs]:
 *   - API 33+: one filter per advertising-data type in [SCREEN_OFF_AD_TYPES], each "this AD
 *     type is present", and NO empty filter. Every one is non-empty, so the scan is filtered
 *     under all three rules above. An advertisement is delivered when it carries at least one
 *     of the listed AD types. That covers everything the detectors match on (names, service
 *     UUIDs, service data, manufacturer data) plus the other types adverts commonly consist
 *     of. What is lost with the screen off: an advertisement whose payload has none of the
 *     listed types (for example an empty payload). Such a device is still seen with the
 *     screen on. The list is longer than a controller's offload slots, so the stack programs
 *     an all-pass controller filter and matches on the host (`shouldUseAllPassFilter()`).
 *   - API 26-32: one empty filter. Those stacks (Android 8.1-12L) use the old rule, where it
 *     counts as filtered and passes everything; AD-type filters do not exist there.
 * - If a filtered start fails (offload resources, unsupported feature), the caller records it
 *   in [FilteredScanFallback] and restarts with null filters: suspended with the screen off,
 *   but never worse than before.
 * - An OS may exempt a privileged scanner from the suspension (ChaOS does for holders of
 *   NETWORK_SETTINGS). The filters are still passed with the screen off there; that is
 *   harmless, and the app cannot tell whether the exemption is present.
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
    val DETECTOR_AD_TYPES: List<Int> = listOf(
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

    /**
     * Further AD types an advertisement may consist of without any of [DETECTOR_AD_TYPES], so
     * that such a device is still seen (address, rate, signal) with the screen off. Values read
     * from `ScanRecord.DATA_TYPE_*` in AOSP `framework/java/android/bluetooth/le/ScanRecord.java`
     * (android16-qpr2-release), which mirror the Bluetooth SIG "Common Data Types".
     */
    val OTHER_AD_TYPES: List<Int> = listOf(
        0x0A, // DATA_TYPE_TX_POWER_LEVEL
        0x12, // DATA_TYPE_SLAVE_CONNECTION_INTERVAL_RANGE
        0x14, // DATA_TYPE_SERVICE_SOLICITATION_UUIDS_16_BIT
        0x15, // DATA_TYPE_SERVICE_SOLICITATION_UUIDS_128_BIT
        0x19, // DATA_TYPE_APPEARANCE
        0x1A, // DATA_TYPE_ADVERTISING_INTERVAL
        0x1B, // DATA_TYPE_LE_BLUETOOTH_DEVICE_ADDRESS
        0x1C, // DATA_TYPE_LE_ROLE
        0x1F, // DATA_TYPE_SERVICE_SOLICITATION_UUIDS_32_BIT
        0x24, // DATA_TYPE_URI
        0x29, // DATA_TYPE_PB_ADV
        0x2A, // DATA_TYPE_MESH_MESSAGE
        0x2B  // DATA_TYPE_MESH_BEACON
    )

    /** Every AD type filtered on with the screen off. */
    val SCREEN_OFF_AD_TYPES: List<Int> = DETECTOR_AD_TYPES + OTHER_AD_TYPES

    /** Filters for a scan started while the screen is off, on [sdkInt]. Never empty. */
    fun screenOffFilterSpecs(sdkInt: Int): List<FilterSpec> =
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            // No MatchAll here: one empty filter makes the whole scan unfiltered on a strict stack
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
        // Should the literals ever disagree with the platform, do not filter on the wrong
        // structures: use the pre-33 list (one empty filter; unfiltered on current stacks).
        val sdk = if (adTypeConstantsMatchPlatform()) Build.VERSION.SDK_INT
        else minOf(Build.VERSION.SDK_INT, Build.VERSION_CODES.S_V2)
        return toScanFilters(filterSpecsFor(screenInteractive, filtersUsable, sdk))
    }

    /** True when the literal AD types equal the platform constants (API 33+ only; else true). */
    fun adTypeConstantsMatchPlatform(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return DETECTOR_AD_TYPES == listOf(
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
