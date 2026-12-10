package com.flockyou.baseline

import com.flockyou.baseline.BaselineTestData.AWAY_LAT
import com.flockyou.baseline.BaselineTestData.AWAY_LON
import com.flockyou.baseline.BaselineTestData.DAY
import com.flockyou.baseline.BaselineTestData.HOME_LAT
import com.flockyou.baseline.BaselineTestData.HOME_LON
import com.flockyou.baseline.BaselineTestData.HOUR
import com.flockyou.baseline.BaselineTestData.NOW
import com.flockyou.baseline.BaselineTestData.baselineEntry
import com.flockyou.baseline.BaselineTestData.ble
import com.flockyou.baseline.BaselineTestData.home
import com.flockyou.baseline.BaselineTestData.keysOf
import com.flockyou.baseline.BaselineTestData.matureBaseline
import com.flockyou.baseline.BaselineTestData.other
import com.flockyou.baseline.BaselineTestData.snapshotWithBaseline
import com.flockyou.baseline.BaselineTestData.wifi
import com.flockyou.baseline.BaselineTestData.work
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceBaselinePolicyTest {

    private fun assessAtHome(
        detection: Detection,
        snapshot: BaselineSnapshot = snapshotWithBaseline(detection),
        isEscalation: Boolean = false
    ) = PlaceBaselinePolicy.assessAt(detection, snapshot, HOME_LAT, HOME_LON, NOW, isEscalation)

    // ==================== Geometry ====================

    @Test
    fun `haversine distance matches known values`() {
        // One degree of latitude is about 111.19 km
        assertEquals(111_195.0, PlaceBaselinePolicy.distanceMeters(0.0, 0.0, 1.0, 0.0), 50.0)
        // One degree of longitude at 60 degrees north is about half of that
        assertEquals(55_597.0, PlaceBaselinePolicy.distanceMeters(60.0, 0.0, 60.0, 1.0), 50.0)
        assertEquals(0.0, PlaceBaselinePolicy.distanceMeters(HOME_LAT, HOME_LON, HOME_LAT, HOME_LON), 0.001)
        // Crossing the antimeridian is a short hop, not a trip around the world
        assertEquals(22_239.0, PlaceBaselinePolicy.distanceMeters(0.0, 179.9, 0.0, -179.9), 50.0)
    }

    @Test
    fun `placeAt uses the radius`() {
        val places = listOf(home)
        assertSame(home, PlaceBaselinePolicy.placeAt(places, HOME_LAT, HOME_LON))
        // 0.001 degrees of latitude is about 111 m: inside a 150 m radius
        assertSame(home, PlaceBaselinePolicy.placeAt(places, HOME_LAT + 0.001, HOME_LON))
        // 0.002 degrees is about 222 m: outside
        assertNull(PlaceBaselinePolicy.placeAt(places, HOME_LAT + 0.002, HOME_LON))
        assertNull(PlaceBaselinePolicy.placeAt(emptyList(), HOME_LAT, HOME_LON))
    }

    @Test
    fun `placeAt picks the nearest centre when places overlap`() {
        val near = home.copy(id = "near", latitude = HOME_LAT + 0.0002, radiusMeters = 300)
        val far = home.copy(id = "far", latitude = HOME_LAT + 0.002, radiusMeters = 500)
        assertEquals("near", PlaceBaselinePolicy.placeAt(listOf(far, near), HOME_LAT, HOME_LON)?.id)
    }

    @Test
    fun `invalid coordinates match no place`() {
        val places = listOf(home.copy(latitude = 0.0, longitude = 0.0, radiusMeters = 500))
        assertNull(PlaceBaselinePolicy.placeAt(places, 0.0, 0.0))
        assertNull(PlaceBaselinePolicy.placeAt(listOf(home), Double.NaN, HOME_LON))
        assertNull(PlaceBaselinePolicy.placeAt(listOf(home), 91.0, HOME_LON))
        assertFalse(PlaceBaselinePolicy.isAwayFromAllPlaces(listOf(home), Double.NaN, 0.0))
    }

    @Test
    fun `away needs a margin beyond the radius`() {
        val places = listOf(home)
        assertFalse(PlaceBaselinePolicy.isAwayFromAllPlaces(places, HOME_LAT, HOME_LON))
        // About 222 m: outside the 150 m radius but inside radius + 150 m margin
        assertFalse(PlaceBaselinePolicy.isAwayFromAllPlaces(places, HOME_LAT + 0.002, HOME_LON))
        assertTrue(PlaceBaselinePolicy.isAwayFromAllPlaces(places, AWAY_LAT, AWAY_LON))
        // With no places everything is "away", which is harmless: nothing is baseline
        assertTrue(PlaceBaselinePolicy.isAwayFromAllPlaces(emptyList(), HOME_LAT, HOME_LON))
    }

    // ==================== Maturity ====================

    @Test
    fun `an identity is baseline only after enough days and sightings`() {
        val keys = listOf("W:1")
        assertTrue(PlaceBaselinePolicy.isBaseline(baselineEntry(keys), NOW))
        assertFalse(PlaceBaselinePolicy.isBaseline(baselineEntry(keys, daysSeen = PlaceBaselinePolicy.MIN_DAYS_SEEN - 1), NOW))
        assertFalse(PlaceBaselinePolicy.isBaseline(baselineEntry(keys, sightings = PlaceBaselinePolicy.MIN_SIGHTINGS - 1), NOW))
        // Many sightings on a single day are not sustained presence
        assertFalse(PlaceBaselinePolicy.isBaseline(baselineEntry(keys, sightings = 500, daysSeen = 1), NOW))
    }

    @Test
    fun `an identity not seen for a month is no longer baseline`() {
        val keys = listOf("W:1")
        assertTrue(PlaceBaselinePolicy.isBaseline(baselineEntry(keys, lastSeen = NOW - PlaceBaselinePolicy.BASELINE_STALE_MS), NOW))
        assertFalse(PlaceBaselinePolicy.isBaseline(baselineEntry(keys, lastSeen = NOW - PlaceBaselinePolicy.BASELINE_STALE_MS - 1), NOW))
    }

    @Test
    fun `an identity marked not normal is never baseline`() {
        val entry = baselineEntry(listOf("W:1"), sightings = 1000, daysSeen = 100, excluded = true)
        assertFalse(PlaceBaselinePolicy.isBaseline(entry, NOW))
        assertEquals(BaselineStatus.EXCLUDED, PlaceBaselinePolicy.entryStatus(entry, matureBaseline(), NOW))
    }

    @Test
    fun `entry status distinguishes learning, new and baseline`() {
        val mature = matureBaseline()
        val immature = PlaceBaseline(placeId = "home", daysPresent = 2, maturedAt = null)
        val recent = baselineEntry(listOf("W:1"), firstSeen = NOW - DAY, sightings = 2, daysSeen = 1)

        assertEquals(BaselineStatus.BASELINE, PlaceBaselinePolicy.entryStatus(baselineEntry(listOf("W:1")), mature, NOW))
        // First seen after the place matured: new
        assertEquals(BaselineStatus.NEW_AT_PLACE, PlaceBaselinePolicy.entryStatus(recent, mature, NOW))
        // Same entry at a place that is still learning: nothing is "new" yet
        assertEquals(BaselineStatus.LEARNING, PlaceBaselinePolicy.entryStatus(recent, immature, NOW))
        // Seen before the place matured: part of the initial learning, not new
        val early = recent.copy(firstSeen = NOW - 25 * DAY)
        assertEquals(BaselineStatus.LEARNING, PlaceBaselinePolicy.entryStatus(early, mature, NOW))
        // The "new" tag expires
        val old = recent.copy(firstSeen = NOW - PlaceBaselinePolicy.NEW_TAG_MS - HOUR)
        assertEquals(BaselineStatus.LEARNING, PlaceBaselinePolicy.entryStatus(old, mature, NOW))
    }

    @Test
    fun `a place is mature only with enough days of presence`() {
        assertFalse(PlaceBaselinePolicy.isPlaceMature(PlaceBaseline(placeId = "p")))
        assertFalse(PlaceBaselinePolicy.isPlaceMature(PlaceBaseline(placeId = "p", daysPresent = 2, maturedAt = NOW)))
        assertFalse(PlaceBaselinePolicy.isPlaceMature(PlaceBaseline(placeId = "p", daysPresent = 5, maturedAt = null)))
        assertTrue(PlaceBaselinePolicy.isPlaceMature(PlaceBaseline(placeId = "p", daysPresent = 3, maturedAt = NOW)))
    }

    // ==================== Assessment: the normal cases ====================

    @Test
    fun `baseline identity at its place is suppressible`() {
        val detection = wifi()
        val result = assessAtHome(detection)
        assertEquals(BaselineStatus.BASELINE, result.status)
        assertEquals("home", result.placeId)
        assertNull(result.blockReason)
        assertTrue(result.suppressible)
        assertEquals("baseline at Home", result.tag)
    }

    @Test
    fun `no usable position means no baseline`() {
        val detection = wifi()
        val snapshot = snapshotWithBaseline(detection)
        assertSame(BaselineAssessment.NONE, PlaceBaselinePolicy.assessAt(detection, snapshot, null, null, NOW))
        assertSame(BaselineAssessment.NONE, PlaceBaselinePolicy.assessAt(detection, snapshot, HOME_LAT, null, NOW))
    }

    @Test
    fun `the same identity away from the place is not baseline`() {
        val detection = wifi()
        val result = PlaceBaselinePolicy.assessAt(detection, snapshotWithBaseline(detection), AWAY_LAT, AWAY_LON, NOW)
        assertSame(BaselineAssessment.NONE, result)
        assertFalse(result.suppressible)
    }

    @Test
    fun `baseline at home does not apply at work`() {
        val detection = wifi()
        val snapshot = snapshotWithBaseline(
            detection,
            extraPlaces = listOf(work),
            extraBaselines = mapOf("work" to PlaceBaseline(placeId = "work", daysPresent = 1))
        )
        val result = PlaceBaselinePolicy.assessAt(detection, snapshot, work.latitude, work.longitude, NOW)
        assertFalse(result.suppressible)
        assertEquals(BaselineStatus.NONE, result.status)
    }

    @Test
    fun `an identity still being learned is not suppressible`() {
        val detection = wifi()
        val entry = baselineEntry(keysOf(detection), firstSeen = NOW - 30 * DAY, sightings = 3, daysSeen = 2)
        val result = assessAtHome(detection, snapshotWithBaseline(detection, entry = entry))
        assertEquals(BaselineStatus.LEARNING, result.status)
        assertFalse(result.suppressible)
        assertNull(result.tag)
    }

    @Test
    fun `a detection without stable identity is never baseline`() {
        val reference = wifi()
        val snapshot = snapshotWithBaseline(reference)
        // Same SSID, no BSSID
        assertSame(BaselineAssessment.NONE, assessAtHome(wifi(bssid = null), snapshot))
        // Same SSID, different BSSID: what an evil twin looks like
        val twin = assessAtHome(wifi(bssid = "66:55:44:33:22:11", id = "twin"), snapshot)
        assertFalse(twin.suppressible)
        assertEquals(BaselineStatus.NEW_AT_PLACE, twin.status)
    }

    @Test
    fun `first appearance at a mature place is new, and not suppressible`() {
        val snapshot = BaselineSnapshot(places = listOf(home), baselines = mapOf("home" to matureBaseline()))
        val result = assessAtHome(wifi(), snapshot)
        assertEquals(BaselineStatus.NEW_AT_PLACE, result.status)
        assertEquals("new at Home", result.tag)
        assertFalse(result.suppressible)
    }

    @Test
    fun `first appearance at a place that is still learning is not tagged`() {
        val snapshot = BaselineSnapshot(
            places = listOf(home),
            baselines = mapOf("home" to PlaceBaseline(placeId = "home", daysPresent = 1))
        )
        assertSame(BaselineAssessment.NONE, assessAtHome(wifi(), snapshot))
        // A place nothing was ever learned at
        assertSame(BaselineAssessment.NONE, assessAtHome(wifi(), BaselineSnapshot(places = listOf(home))))
    }

    @Test
    fun `an identity marked not normal is never suppressible`() {
        val detection = wifi()
        val entry = baselineEntry(keysOf(detection), excluded = true)
        val result = assessAtHome(detection, snapshotWithBaseline(detection, entry = entry))
        assertEquals(BaselineStatus.EXCLUDED, result.status)
        assertFalse(result.suppressible)
    }

    // ==================== Never-suppress rules ====================

    @Test
    fun `critical severity is never suppressed`() {
        val detection = wifi(level = ThreatLevel.CRITICAL)
        val result = assessAtHome(detection)
        assertEquals(BaselineStatus.BASELINE, result.status)
        assertEquals(NeverSuppressReason.CRITICAL_SEVERITY, result.blockReason)
        assertFalse(result.suppressible)
    }

    @Test
    fun `every level below critical can be baseline`() {
        for (level in listOf(ThreatLevel.INFO, ThreatLevel.LOW, ThreatLevel.MEDIUM, ThreatLevel.HIGH)) {
            assertTrue("level $level", assessAtHome(wifi(level = level)).suppressible)
        }
    }

    @Test
    fun `a confirmed threat is never suppressed`() {
        val result = assessAtHome(wifi(confirmed = true))
        assertEquals(NeverSuppressReason.CONFIRMED_THREAT, result.blockReason)
        assertFalse(result.suppressible)
    }

    @Test
    fun `IMSI catcher and cellular anomalies are never suppressed`() {
        val cases = listOf(
            // A cell-site simulator reported over WiFi/BLE with a stable identity
            wifi(type = DeviceType.STINGRAY_IMSI),
            ble(type = DeviceType.STINGRAY_IMSI),
            // Cellular methods, whatever protocol or device type the row carries
            wifi(method = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE),
            wifi(method = DetectionMethod.CELL_RAPID_SWITCHING),
            wifi(method = DetectionMethod.SDM_NULL_CIPHER_DETECTED),
            wifi(method = DetectionMethod.SDM_SILENT_SMS_DETECTED)
        )
        for (detection in cases) {
            assertEquals(
                "${detection.deviceType}/${detection.detectionMethod}",
                NeverSuppressReason.CELLULAR_OR_IMSI,
                PlaceBaselinePolicy.neverSuppressReason(detection, seenElsewhere = false)
            )
            assertFalse(assessAtHome(detection).suppressible)
        }
    }

    @Test
    fun `every cellular and modem detection method is covered`() {
        val cellular = DetectionMethod.entries.filter { it.name.startsWith("CELL_") || it.name.startsWith("SDM_") }
        assertTrue(cellular.size >= 10)
        for (method in cellular) {
            assertEquals(
                method.name,
                NeverSuppressReason.CELLULAR_OR_IMSI,
                PlaceBaselinePolicy.neverSuppressReason(wifi(method = method), seenElsewhere = false)
            )
        }
    }

    @Test
    fun `cellular, satellite, GNSS and RF protocol detections are never suppressed`() {
        val cases = listOf(
            other(DetectionProtocol.CELLULAR, DeviceType.UNKNOWN_SURVEILLANCE, DetectionMethod.BEHAVIOR_ANALYSIS, ThreatLevel.LOW),
            other(DetectionProtocol.SATELLITE, DeviceType.SATELLITE_NTN, DetectionMethod.SAT_FORCED_HANDOFF, ThreatLevel.LOW),
            other(DetectionProtocol.GNSS, DeviceType.UNKNOWN_SURVEILLANCE, DetectionMethod.GNSS_SIGNAL_ANOMALY, ThreatLevel.LOW),
            other(DetectionProtocol.RF, DeviceType.RF_ANOMALY, DetectionMethod.RF_SPECTRUM_ANOMALY, ThreatLevel.LOW)
        )
        for (detection in cases) {
            val reason = PlaceBaselinePolicy.neverSuppressReason(detection, seenElsewhere = false)
            assertTrue("${detection.protocol} -> $reason", reason != null)
        }
    }

    @Test
    fun `forensics devices are never suppressed`() {
        for (type in listOf(DeviceType.CELLEBRITE_FORENSICS, DeviceType.GRAYKEY_DEVICE)) {
            val result = assessAtHome(wifi(type = type))
            assertEquals(type.name, NeverSuppressReason.FORENSICS_DEVICE, result.blockReason)
            assertFalse(result.suppressible)
        }
        val byMethod = assessAtHome(wifi(type = DeviceType.UNKNOWN_SURVEILLANCE, method = DetectionMethod.FORENSIC_DEVICE))
        assertEquals(NeverSuppressReason.FORENSICS_DEVICE, byMethod.blockReason)
    }

    @Test
    fun `covert surveillance and attack tools are never suppressed`() {
        val types = listOf(
            DeviceType.HIDDEN_CAMERA, DeviceType.HIDDEN_TRANSMITTER, DeviceType.GNSS_SPOOFER,
            DeviceType.GNSS_JAMMER, DeviceType.RF_JAMMER, DeviceType.PACKET_SNIFFER,
            DeviceType.WIFI_PINEAPPLE, DeviceType.MAN_IN_MIDDLE, DeviceType.ROGUE_AP,
            DeviceType.SURVEILLANCE_VAN, DeviceType.FLIPPER_ZERO_SPAM
        )
        for (type in types) {
            assertFalse(type.name, assessAtHome(wifi(type = type)).suppressible)
        }
    }

    @Test
    fun `behavioural detections are never suppressed`() {
        val methods = listOf(
            DetectionMethod.WIFI_EVIL_TWIN, DetectionMethod.WIFI_DEAUTH_ATTACK, DetectionMethod.WIFI_ROGUE_AP,
            DetectionMethod.WIFI_FOLLOWING, DetectionMethod.WIFI_KARMA_ATTACK, DetectionMethod.WIFI_SURVEILLANCE_VAN,
            DetectionMethod.TRACKER_FOLLOWING, DetectionMethod.BEHAVIOR_ANALYSIS, DetectionMethod.MITM_DETECTED,
            DetectionMethod.FLIPPER_BLE_SPAM, DetectionMethod.PACKET_CAPTURE
        )
        for (method in methods) {
            val result = assessAtHome(wifi(method = method))
            assertEquals(method.name, NeverSuppressReason.BEHAVIOURAL, result.blockReason)
            assertFalse(method.name, result.suppressible)
        }
    }

    @Test
    fun `an escalation is never suppressed`() {
        val detection = wifi()
        assertTrue(assessAtHome(detection).suppressible)
        val escalated = assessAtHome(detection, isEscalation = true)
        assertEquals(NeverSuppressReason.ESCALATION, escalated.blockReason)
        assertFalse(escalated.suppressible)
    }

    @Test
    fun `test mode detections are never suppressed`() {
        val detection = wifi(matchedPatterns = "[TEST_MODE]")
        assertEquals(
            NeverSuppressReason.TEST_MODE,
            PlaceBaselinePolicy.neverSuppressReason(detection, seenElsewhere = false)
        )
        // ...and they have no identity, so they are not even assessed
        assertSame(BaselineAssessment.NONE, assessAtHome(detection, snapshotWithBaseline(wifi())))
    }

    // ==================== Trackers ====================

    private val tile = ble(mac = "00:1A:7D:DA:71:13", type = DeviceType.TILE_TRACKER, method = DetectionMethod.TILE_DETECTED)

    @Test
    fun `a tracker that only ever appears at the place can be baseline`() {
        assertTrue(assessAtHome(tile).suppressible)
    }

    @Test
    fun `a tracker also seen away from the place is never suppressed`() {
        val away = keysOf(tile).associateWith { NOW - 2 * DAY }
        val result = assessAtHome(tile, snapshotWithBaseline(tile, away = away))
        assertEquals(BaselineStatus.BASELINE, result.status)
        assertEquals(NeverSuppressReason.TRACKER_SEEN_ELSEWHERE, result.blockReason)
        assertFalse(result.suppressible)
    }

    @Test
    fun `a tracker known at two places is moving with the user`() {
        val snapshot = snapshotWithBaseline(
            tile,
            extraPlaces = listOf(work),
            extraBaselines = mapOf("work" to matureBaseline("work", listOf(baselineEntry(keysOf(tile)))))
        )
        val atHome = assessAtHome(tile, snapshot)
        assertEquals(NeverSuppressReason.TRACKER_SEEN_ELSEWHERE, atHome.blockReason)
        val atWork = PlaceBaselinePolicy.assessAt(tile, snapshot, work.latitude, work.longitude, NOW)
        assertEquals(NeverSuppressReason.TRACKER_SEEN_ELSEWHERE, atWork.blockReason)
        assertFalse(atHome.suppressible || atWork.suppressible)
    }

    @Test
    fun `an away sighting is forgotten after the memory window`() {
        val away = keysOf(tile).associateWith { NOW - PlaceBaselinePolicy.AWAY_MEMORY_MS - HOUR }
        assertTrue(assessAtHome(tile, snapshotWithBaseline(tile, away = away)).suppressible)
    }

    @Test
    fun `the baseline of a deleted place does not count as elsewhere`() {
        val snapshot = snapshotWithBaseline(
            tile,
            extraBaselines = mapOf("gone" to matureBaseline("gone", listOf(baselineEntry(keysOf(tile)))))
        )
        assertTrue(assessAtHome(tile, snapshot).suppressible)
    }

    @Test
    fun `seen elsewhere only blocks trackers`() {
        val camera = wifi()
        val away = keysOf(camera).associateWith { NOW - DAY }
        // A fixed camera cannot be "away"; the map only ever holds tracker identities, and a
        // stray entry must not change the outcome for another device type
        assertTrue(assessAtHome(camera, snapshotWithBaseline(camera, away = away)).suppressible)
    }

    @Test
    fun `every tracker type is covered by the away rule`() {
        for (type in BaselineIdentity.trackerTypes) {
            val tracker = ble(mac = "00:1A:7D:DA:71:13", type = type)
            assertEquals(
                type.name,
                NeverSuppressReason.TRACKER_SEEN_ELSEWHERE,
                PlaceBaselinePolicy.neverSuppressReason(tracker, seenElsewhere = true)
            )
            assertNull(type.name, PlaceBaselinePolicy.neverSuppressReason(tracker, seenElsewhere = false))
        }
    }

    // ==================== describe (stored detections, UI) ====================

    @Test
    fun `describe tags a detection stored inside the place`() {
        val detection = wifi()
        val result = PlaceBaselinePolicy.describe(detection, snapshotWithBaseline(detection), NOW)
        assertTrue(result.suppressible)
        assertEquals("baseline at Home", result.tag)
    }

    @Test
    fun `describe does not tag a detection stored elsewhere`() {
        val detection = wifi(lat = AWAY_LAT, lon = AWAY_LON)
        assertSame(BaselineAssessment.NONE, PlaceBaselinePolicy.describe(detection, snapshotWithBaseline(detection), NOW))
    }

    @Test
    fun `describe finds a detection without coordinates by identity`() {
        val detection = wifi(lat = null, lon = null)
        assertEquals("baseline at Home", PlaceBaselinePolicy.describe(detection, snapshotWithBaseline(detection), NOW).tag)
    }

    @Test
    fun `describe finds a row by id when its stored identity differs`() {
        // The row keeps the first rotating address; the entry was learned from a later one
        val row = ble(mac = "7A:00:00:00:00:01", name = null, lat = null, lon = null, id = "row-1")
        val entry = baselineEntry(listOf("S:feedfacefeedface"), detectionIds = listOf("row-1"))
        val snapshot = BaselineSnapshot(
            places = listOf(home),
            baselines = mapOf("home" to matureBaseline(entries = listOf(entry)))
        )
        assertEquals(BaselineStatus.BASELINE, PlaceBaselinePolicy.describe(row, snapshot, NOW).status)
    }

    @Test
    fun `describe never invents a tag for an unknown device`() {
        val snapshot = BaselineSnapshot(places = listOf(home), baselines = mapOf("home" to matureBaseline()))
        // Unlike assessAt, an unknown stored row is not "new": it may predate the place
        assertSame(BaselineAssessment.NONE, PlaceBaselinePolicy.describe(wifi(), snapshot, NOW))
        assertSame(BaselineAssessment.NONE, PlaceBaselinePolicy.describe(wifi(), BaselineSnapshot(), NOW))
    }

    @Test
    fun `describe keeps the never-suppress rules`() {
        val critical = wifi(level = ThreatLevel.CRITICAL)
        val described = PlaceBaselinePolicy.describe(critical, snapshotWithBaseline(critical), NOW)
        assertEquals(BaselineStatus.BASELINE, described.status)
        assertFalse(described.suppressible)

        val confirmed = wifi(confirmed = true)
        assertFalse(PlaceBaselinePolicy.describe(confirmed, snapshotWithBaseline(confirmed), NOW).suppressible)
    }

    // ==================== Alert effect ====================

    private val suppressible = BaselineAssessment(BaselineStatus.BASELINE, "home", "Home", null)

    @Test
    fun `alert effect follows the user's setting`() {
        assertEquals(BaselineAlertEffect.NONE, PlaceBaselinePolicy.alertEffect(suppressible, BaselineAlertMode.OFF, ThreatLevel.LOW))
        assertEquals(BaselineAlertEffect.SILENT, PlaceBaselinePolicy.alertEffect(suppressible, BaselineAlertMode.SILENT, ThreatLevel.LOW))
        assertEquals(BaselineAlertEffect.SUPPRESS, PlaceBaselinePolicy.alertEffect(suppressible, BaselineAlertMode.SUPPRESS, ThreatLevel.LOW))
        assertEquals(BaselineAlertEffect.SUPPRESS, PlaceBaselinePolicy.alertEffect(suppressible, BaselineAlertMode.SUPPRESS, ThreatLevel.MEDIUM))
        assertEquals(BaselineAlertEffect.SUPPRESS, PlaceBaselinePolicy.alertEffect(suppressible, BaselineAlertMode.SUPPRESS, ThreatLevel.INFO))
    }

    @Test
    fun `a high alert is silenced at most, never dropped`() {
        assertEquals(BaselineAlertEffect.SILENT, PlaceBaselinePolicy.alertEffect(suppressible, BaselineAlertMode.SUPPRESS, ThreatLevel.HIGH))
        assertEquals(BaselineAlertEffect.SILENT, PlaceBaselinePolicy.alertEffect(suppressible, BaselineAlertMode.SILENT, ThreatLevel.HIGH))
    }

    @Test
    fun `a critical alert is never affected`() {
        for (mode in BaselineAlertMode.entries) {
            assertEquals(BaselineAlertEffect.NONE, PlaceBaselinePolicy.alertEffect(suppressible, mode, ThreatLevel.CRITICAL))
        }
    }

    @Test
    fun `only a suppressible assessment has an effect`() {
        val notSuppressible = listOf(
            BaselineAssessment.NONE,
            BaselineAssessment(BaselineStatus.LEARNING, "home", "Home"),
            BaselineAssessment(BaselineStatus.NEW_AT_PLACE, "home", "Home"),
            BaselineAssessment(BaselineStatus.EXCLUDED, "home", "Home"),
            BaselineAssessment(BaselineStatus.BASELINE, "home", "Home", NeverSuppressReason.CONFIRMED_THREAT),
            BaselineAssessment(BaselineStatus.BASELINE, null, null)
        )
        for (assessment in notSuppressible) {
            for (mode in BaselineAlertMode.entries) {
                for (level in ThreatLevel.entries) {
                    assertEquals(
                        "$assessment $mode $level",
                        BaselineAlertEffect.NONE,
                        PlaceBaselinePolicy.alertEffect(assessment, mode, level)
                    )
                }
            }
        }
    }

    @Test
    fun `the default alert mode is silent, not suppress`() {
        assertEquals(BaselineAlertMode.SILENT, PlaceBaselineSettings().alertMode)
        assertEquals(BaselineAlertMode.SILENT, BaselineAlertMode.fromName(null))
        assertEquals(BaselineAlertMode.SILENT, BaselineAlertMode.fromName("garbage"))
        assertEquals(BaselineAlertMode.SUPPRESS, BaselineAlertMode.fromName("SUPPRESS"))
        assertFalse(PlaceBaselineSettings().suggestPlaces)
    }
}
