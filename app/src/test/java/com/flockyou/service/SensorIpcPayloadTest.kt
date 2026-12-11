package com.flockyou.service

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.cellinfo.CellInfoReport
import com.flockyou.shannon.ShannonAnomaly
import com.flockyou.shannon.ShannonAnomalyType
import com.flockyou.shannon.ShannonDiagStatistics
import com.flockyou.shannon.ShannonSeverity
import com.google.gson.reflect.TypeToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type

/**
 * The sensor-page IPC payloads (cell info report, Shannon statistics / anomalies, WiFi / RF /
 * ultrasonic events) survive the service -> UI JSON round trip through the same Gson instance
 * and encoders the broadcaster uses, and bounded lists keep the newest items.
 */
class SensorIpcPayloadTest {

    private val gson = ScanningServiceIpc.gson

    // ---------- Snapshots ----------

    @Test
    fun `fully populated Shannon statistics round trip`() {
        val stats = ShannonDiagStatistics(
            framesDecoded = 12_345L,
            bytesProcessed = 9_876_543L,
            framesCorrupt = 17L,
            anomalyCount = 3,
            isActive = true,
            sessionStarted = true,
            lteNasPdus = 400L,
            nrNasPdus = 50L,
            gsmUmtsPdus = 6L,
            eventsParsed = 77L
        )
        val json = SensorIpcPayloads.shannonStatisticsJson(stats)
        assertEquals(stats, gson.fromJson(json, ShannonDiagStatistics::class.java))
    }

    @Test
    fun `missing snapshots encode as JSON null and clear the client copy`() {
        assertEquals("null", SensorIpcPayloads.shannonStatisticsJson(null))
        assertNull(gson.fromJson(SensorIpcPayloads.shannonStatisticsJson(null), ShannonDiagStatistics::class.java))
        assertEquals("null", SensorIpcPayloads.cellInfoReportJson(null))
        assertNull(gson.fromJson(SensorIpcPayloads.cellInfoReportJson(null), CellInfoReport::class.java))
    }

    @Test
    fun `fully populated cell info report round trips`() {
        // Every field (recursively, including list / map elements) gets a non-default value,
        // so a field Gson cannot carry shows up as an inequality here.
        val report = Populator().instance(CellInfoReport::class.java)
        val json = SensorIpcPayloads.cellInfoReportJson(report)
        val back = gson.fromJson(json, CellInfoReport::class.java)
        assertNotNull(back)
        assertEquals(report, back)
        assertEquals(json, gson.toJson(back))
    }

    // ---------- Lists ----------

    @Test
    fun `Shannon anomalies round trip`() {
        val anomalies = listOf(
            ShannonAnomaly(
                id = "a2", timestamp = 2_000L, type = ShannonAnomalyType.NULL_CIPHER,
                severity = ShannonSeverity.CRITICAL, confidence = 0.9f, description = "EEA0",
                details = mapOf("cipher" to "EEA0", "plmn" to "001-01")
            ),
            ShannonAnomaly(
                id = "a1", timestamp = 1_000L, type = ShannonAnomalyType.IMSI_PAGING,
                severity = ShannonSeverity.HIGH, confidence = 0.5f, description = "Identity request"
            )
        )
        val json = SensorIpcPayloads.newestFirstListJson(anomalies, truncated = false)
        val type = object : TypeToken<List<ShannonAnomaly>>() {}.type
        assertEquals(anomalies, gson.fromJson<List<ShannonAnomaly>>(json, type))
    }

    private fun wifiEvents(count: Int, descriptionLength: Int = 10): List<RogueWifiMonitor.WifiEvent> =
        // Newest first, as RogueWifiMonitor publishes them
        (count downTo 1).map { i ->
            RogueWifiMonitor.WifiEvent(
                id = "e$i", timestamp = i * 1_000L,
                type = RogueWifiMonitor.WifiEventType.values().first(),
                title = "t$i", description = "d".repeat(descriptionLength),
                ssid = "net$i", bssid = "aa:bb:cc:dd:ee:%02x".format(i % 256), rssi = -40 - (i % 50),
                isAnomaly = i % 2 == 0, threatLevel = ThreatLevel.MEDIUM,
                latitude = 1.5, longitude = 2.5
            )
        }

    private fun decodeWifi(json: String): List<RogueWifiMonitor.WifiEvent> =
        gson.fromJson(json, object : TypeToken<List<RogueWifiMonitor.WifiEvent>>() {}.type)

    @Test
    fun `events round trip whole when short`() {
        val events = wifiEvents(5)
        assertEquals(events, decodeWifi(SensorIpcPayloads.newestFirstListJson(events, truncated = false)))
    }

    @Test
    fun `bounded events keep the newest items in newest-first order`() {
        val events = wifiEvents(IpcPayloadLimits.MAX_LIST_ITEMS + 50)
        val out = decodeWifi(SensorIpcPayloads.newestFirstListJson(events, truncated = false))
        assertEquals(IpcPayloadLimits.MAX_LIST_ITEMS, out.size)
        assertEquals(events.take(IpcPayloadLimits.MAX_LIST_ITEMS), out)
        assertEquals(events.maxOf { it.timestamp }, out.first().timestamp)
    }

    @Test
    fun `truncated payload keeps only the newest few`() {
        val events = wifiEvents(60)
        val out = decodeWifi(SensorIpcPayloads.newestFirstListJson(events, truncated = true))
        assertEquals(IpcPayloadLimits.TRUNCATED_LIST_ITEMS, out.size)
        assertEquals(events.take(IpcPayloadLimits.TRUNCATED_LIST_ITEMS), out)
    }

    @Test
    fun `oversized payload is halved and still keeps the newest`() {
        // ~5 KB per event: 100 events would be far over MAX_JSON_CHARS
        val events = wifiEvents(100, descriptionLength = 5_000)
        val json = SensorIpcPayloads.newestFirstListJson(events, truncated = false)
        assertTrue(json.length <= IpcPayloadLimits.MAX_JSON_CHARS)
        val out = decodeWifi(json)
        assertTrue(out.isNotEmpty())
        assertEquals(events.take(out.size), out)
    }

    @Test
    fun `rf and ultrasonic events round trip`() {
        val rf = listOf(
            RfSignalAnalyzer.RfEvent(
                id = "r1", timestamp = 5L, type = RfSignalAnalyzer.RfEventType.values().first(),
                title = "jam", description = "desc", isAnomaly = true, threatLevel = ThreatLevel.HIGH,
                latitude = 3.0, longitude = 4.0
            )
        )
        val rfBack: List<RfSignalAnalyzer.RfEvent> = gson.fromJson(
            SensorIpcPayloads.newestFirstListJson(rf, truncated = false),
            object : TypeToken<List<RfSignalAnalyzer.RfEvent>>() {}.type
        )
        assertEquals(rf, rfBack)

        val us = listOf(
            UltrasonicDetector.UltrasonicEvent(
                id = "u1", timestamp = 6L, type = UltrasonicDetector.UltrasonicEventType.values().first(),
                title = "beacon", description = "18.5 kHz", frequency = 18_500, isAnomaly = true,
                threatLevel = ThreatLevel.LOW, latitude = 5.0, longitude = 6.0
            )
        )
        val usBack: List<UltrasonicDetector.UltrasonicEvent> = gson.fromJson(
            SensorIpcPayloads.newestFirstListJson(us, truncated = false),
            object : TypeToken<List<UltrasonicDetector.UltrasonicEvent>>() {}.type
        )
        assertEquals(us, usBack)
    }

    @Test
    fun `gnss monitor status survives the IPC string`() {
        val statuses = listOf(
            SubsystemStatus.Idle, SubsystemStatus.Active, SubsystemStatus.Disabled,
            SubsystemStatus.PermissionDenied("ACCESS_FINE_LOCATION"),
            SubsystemStatus.Error(-2, "boom"), SubsystemStatus.Paused("idle")
        )
        for (s in statuses) assertEquals(s, SubsystemStatus.fromIpcString(s.toIpcString()))
    }

    /**
     * Builds an instance of a Gson-serialisable class with every field set to a non-default
     * value, without knowing its constructor (objects are allocated the way Gson does).
     */
    private inner class Populator {
        private var counter = 0

        fun <T> instance(clazz: Class<T>, depth: Int = 0): T {
            val obj = gson.fromJson("{}", clazz)
            if (depth > 6) return obj
            var c: Class<*>? = clazz
            while (c != null && c != Any::class.java) {
                for (f in c.declaredFields) fill(obj as Any, f, depth)
                c = c.superclass
            }
            return obj
        }

        private fun fill(obj: Any, f: Field, depth: Int) {
            if (Modifier.isStatic(f.modifiers) || Modifier.isTransient(f.modifiers) || f.isSynthetic) return
            f.isAccessible = true
            value(f.genericType, depth)?.let { f.set(obj, it) }
        }

        private fun value(type: Type, depth: Int): Any? {
            val n = ++counter
            val raw: Class<*> = when (type) {
                is Class<*> -> type
                is ParameterizedType -> type.rawType as Class<*>
                else -> return null
            }
            return when {
                raw == String::class.java -> "v$n"
                raw == Int::class.javaPrimitiveType || raw == Int::class.javaObjectType -> n
                raw == Long::class.javaPrimitiveType || raw == Long::class.javaObjectType -> n * 1_000L
                raw == Double::class.javaPrimitiveType || raw == Double::class.javaObjectType -> n + 0.5
                raw == Float::class.javaPrimitiveType || raw == Float::class.javaObjectType -> n + 0.25f
                raw == Boolean::class.javaPrimitiveType || raw == Boolean::class.javaObjectType -> true
                raw == Short::class.javaPrimitiveType || raw == Short::class.javaObjectType -> n.toShort()
                raw == Byte::class.javaPrimitiveType || raw == Byte::class.javaObjectType -> n.toByte()
                raw.isEnum -> raw.enumConstants.let { it[n % it.size] }
                List::class.java.isAssignableFrom(raw) || Collection::class.java.isAssignableFrom(raw) -> {
                    val arg = (type as? ParameterizedType)?.actualTypeArguments?.firstOrNull() ?: return emptyList<Any>()
                    listOfNotNull(value(unwrap(arg), depth + 1), value(unwrap(arg), depth + 1))
                }
                Map::class.java.isAssignableFrom(raw) -> {
                    val args = (type as? ParameterizedType)?.actualTypeArguments ?: return emptyMap<Any, Any>()
                    val k = value(unwrap(args[0]), depth + 1) ?: return emptyMap<Any, Any>()
                    val v = value(unwrap(args[1]), depth + 1) ?: return emptyMap<Any, Any>()
                    mapOf(k to v)
                }
                raw.isArray || raw.isInterface || Modifier.isAbstract(raw.modifiers) -> null
                raw.name.startsWith("java.") || raw.name.startsWith("kotlin.") -> null
                else -> instance(raw, depth + 1)
            }
        }

        private fun unwrap(t: Type): Type =
            if (t is java.lang.reflect.WildcardType) t.upperBounds.firstOrNull() ?: Any::class.java else t
    }
}
