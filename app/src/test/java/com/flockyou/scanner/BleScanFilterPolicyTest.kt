package com.flockyou.scanner

import com.flockyou.scanner.BleScanFilterPolicy.FilterSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleScanFilterPolicyTest {

    @Test
    fun `screen on keeps the unfiltered scan`() {
        assertNull(BleScanFilterPolicy.filterSpecsFor(screenInteractive = true, filtersUsable = true, sdkInt = 34))
    }

    @Test
    fun `screen off uses a filter list (startScan with null filters is suspended there)`() {
        val specs = BleScanFilterPolicy.filterSpecsFor(screenInteractive = false, filtersUsable = true, sdkInt = 34)
        assertTrue(specs != null && specs.isNotEmpty())
    }

    @Test
    fun `after a filtered start failed the scan falls back to unfiltered`() {
        assertNull(BleScanFilterPolicy.filterSpecsFor(screenInteractive = false, filtersUsable = false, sdkInt = 34))
    }

    @Test
    fun `every screen-off list starts with a match-all filter so no advert is dropped`() {
        for (sdk in listOf(26, 27, 30, 32, 33, 34, 35, 36)) {
            val specs = BleScanFilterPolicy.screenOffFilterSpecs(sdk)
            assertEquals("sdk $sdk", FilterSpec.MatchAll, specs.first())
            assertEquals("sdk $sdk: one match-all only", 1, specs.count { it == FilterSpec.MatchAll })
        }
    }

    @Test
    fun `before API 33 only the empty filter is used (it counts as filtered on those stacks)`() {
        assertEquals(listOf(FilterSpec.MatchAll), BleScanFilterPolicy.screenOffFilterSpecs(32))
        assertEquals(listOf(FilterSpec.MatchAll), BleScanFilterPolicy.screenOffFilterSpecs(26))
    }

    @Test
    fun `API 33 and later add a non-empty filter for every AD type the detectors read`() {
        val adTypes = BleScanFilterPolicy.screenOffFilterSpecs(33)
            .filterIsInstance<FilterSpec.AdTypePresent>().map { it.adType }.toSet()
        // Names (name regexes), service UUID lists, service data, manufacturer data, flags
        val required = setOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x16, 0x20, 0x21, 0xFF)
        assertEquals(required, adTypes)
    }

    @Test
    fun `AD types are distinct and valid single-octet values`() {
        val types = BleScanFilterPolicy.SCREEN_OFF_AD_TYPES
        assertEquals(types.size, types.toSet().size)
        assertTrue(types.all { it in 1..0xFF })
    }

    @Test
    fun `fallback disables filters after a filtered failure and retries later`() {
        val fallback = BleScanFilterPolicy.FilteredScanFallback(retryAfterMs = 1_000L)
        assertTrue(fallback.filtersUsable(now = 0L))
        fallback.recordFilteredFailure(now = 10_000L)
        assertFalse(fallback.filtersUsable(now = 10_500L))
        assertTrue(fallback.filtersUsable(now = 11_000L))
    }

    @Test
    fun `only failures of filtered starts trigger the fallback, never already-started`() {
        val fallback = BleScanFilterPolicy.FilteredScanFallback()
        val outOfHardware = 5 // ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES
        val featureUnsupported = 4 // ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED
        assertTrue(fallback.shouldFallBack(outOfHardware, wasFiltered = true))
        assertTrue(fallback.shouldFallBack(featureUnsupported, wasFiltered = true))
        assertFalse(fallback.shouldFallBack(outOfHardware, wasFiltered = false))
        assertFalse(fallback.shouldFallBack(
            BleScanFilterPolicy.FilteredScanFallback.SCAN_FAILED_ALREADY_STARTED, wasFiltered = true
        ))
    }

    @Test
    fun `the start-rate limit does not disable screen-off filters`() {
        val fallback = BleScanFilterPolicy.FilteredScanFallback()
        assertFalse(fallback.shouldFallBack(
            BleScanFilterPolicy.FilteredScanFallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY, wasFiltered = true
        ))
        assertTrue(fallback.filtersUsable())
    }
}
