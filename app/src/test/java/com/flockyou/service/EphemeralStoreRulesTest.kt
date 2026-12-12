package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.screens.DetectionStore
import com.flockyou.ui.screens.DetectionStoreRouter
import com.flockyou.ui.screens.memoryCapNote
import com.flockyou.ui.screens.memoryDetectionsLostMessage
import com.flockyou.ui.screens.mergeDetectionStores
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rules around the in-memory detection list: user edits, client eviction, the wire form of a
 * row, which store the UI shows and edits, and the messages about it. Invented data only.
 */
class EphemeralStoreRulesTest {

    private fun detection(
        id: String = "row",
        level: ThreatLevel = ThreatLevel.MEDIUM,
        seen: Int = 1,
        lastSeen: Long = 5_000L,
        note: String? = null,
        rawData: String? = null
    ) = Detection(
        id = id,
        timestamp = 1_000L,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.AIRTAG_DETECTED,
        deviceType = DeviceType.AIRTAG,
        macAddress = "02:00:00:00:00:0A",
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        seenCount = seen,
        lastSeenTimestamp = lastSeen,
        userNote = note,
        rawData = rawData
    )

    // ---- user edit ----

    @Test
    fun `an edit made on an older copy does not undo what the service saw since`() {
        val uiCopy = detection(level = ThreatLevel.MEDIUM, seen = 3, lastSeen = 5_000L)
        val serviceRow = uiCopy.copy(threatLevel = ThreatLevel.HIGH, threatScore = 80, seenCount = 9, lastSeenTimestamp = 9_000L)
        val edited = uiCopy.copy(userNote = "parked outside", fpCategory = "USER_REVIEWED", fpReason = "reviewed", analyzedAt = 7_000L)

        val merged = mergeUserEdit(serviceRow, edited)
        assertEquals(ThreatLevel.HIGH, merged.threatLevel)
        assertEquals(80, merged.threatScore)
        assertEquals(9, merged.seenCount)
        assertEquals(9_000L, merged.lastSeenTimestamp)
        assertEquals("parked outside", merged.userNote)
        assertEquals("USER_REVIEWED", merged.fpCategory)
        assertEquals(7_000L, merged.analyzedAt)
    }

    @Test
    fun `an edit can clear a note and a mark`() {
        val serviceRow = detection(note = "old").copy(fpScore = 0.9f, fpCategory = "USER_MARKED_FP", confirmedThreat = true)
        val merged = mergeUserEdit(serviceRow, detection())
        assertNull(merged.userNote)
        assertNull(merged.fpScore)
        assertNull(merged.fpCategory)
        assertFalse(merged.confirmedThreat)
    }

    // ---- eviction ----

    @Test
    fun `a client is dropped only when its process is gone`() {
        assertTrue(IpcClientEviction.shouldEvict(deadObjectException = true, binderAlive = false))
        // Buffer of a frozen process full: reported like a dead process, but the binder lives
        assertFalse(IpcClientEviction.shouldEvict(deadObjectException = true, binderAlive = true))
        assertFalse(IpcClientEviction.shouldEvict(deadObjectException = false, binderAlive = true))
        assertFalse(IpcClientEviction.shouldEvict(deadObjectException = false, binderAlive = false))
    }

    // ---- wire ----

    @Test
    fun `a row is sent whole, and without its raw data when it is longer than a chunk may be`() {
        val normal = detection(rawData = "00ff".repeat(100))
        assertTrue(EphemeralSyncWire.encodeRow(normal).contains("00ff00ff"))

        val huge = detection(rawData = "ab".repeat(EphemeralSync.MAX_ROW_CHARS))
        val encoded = EphemeralSyncWire.encodeRow(huge)
        assertTrue(encoded.length <= EphemeralSync.MAX_ROW_CHARS)
        val back = ScanningServiceIpc.gson.fromJson(encoded, Detection::class.java)
        assertEquals(huge.copy(rawData = null), back)
    }

    @Test
    fun `the signature of a row changes with a sighting and with an edit`() {
        val row = detection()
        val base = EphemeralSyncWire.signature(row)
        assertEquals(base, EphemeralSyncWire.signature(row.copy()))
        assertTrue(base != EphemeralSyncWire.signature(row.copy(seenCount = 2)))
        assertTrue(base != EphemeralSyncWire.signature(row.copy(lastSeenTimestamp = 6_000L)))
        assertTrue(base != EphemeralSyncWire.signature(row.copy(userNote = "n")))
    }

    @Test
    fun `nine hundred real rows cross in bounded chunks and come back identical`() {
        val rows = (900 downTo 1).map { detection(id = "row-$it", seen = it, rawData = "0a".repeat(200)) }
        val planner = EphemeralSyncPlanner<Detection>(1L, { it.id }, EphemeralSyncWire::signature, EphemeralSyncWire::encodeRow)
        val assembler = EphemeralSyncAssembler<Detection> { it.id }
        val chunks = planner.plan(rows)!!
        var last: EphemeralSyncAssembler.Result<Detection> = EphemeralSyncAssembler.Result.Ignored
        for (chunk in chunks) {
            val json = chunk.rows.joinToString(",", "[", "]")
            assertTrue("chunk of ${json.length} characters", json.length <= EphemeralSync.MAX_CHUNK_CHARS + 2)
            val parsed = ScanningServiceIpc.gson.fromJson(json, Array<Detection>::class.java).toList()
            last = assembler.accept(chunk.mapRows { parsed[chunk.rows.indexOf(it)] })
        }
        assertEquals(EphemeralSyncAssembler.Result.Applied(rows, 0), last)
    }

    // ---- which store ----

    @Test
    fun `rows held in memory are shown in front of the stored ones, each once`() {
        val stored = listOf(detection("a"), detection("b"))
        assertSame(stored, mergeDetectionStores(stored, emptyList()))
        val memory = listOf(detection("m"), detection("b", seen = 5))
        assertEquals(listOf("m", "b", "a"), mergeDetectionStores(stored, memory).map { it.id })
        assertEquals(5, mergeDetectionStores(stored, memory).first { it.id == "b" }.seenCount)
    }

    private class FakeStore(vararg rows: Detection) : DetectionStore {
        val rows = rows.associateBy { it.id }.toMutableMap()
        override suspend fun get(id: String) = rows[id]
        override suspend fun update(detection: Detection): Boolean { rows[detection.id] = detection; return true }
        override suspend fun delete(detection: Detection): Boolean = rows.remove(detection.id) != null
    }

    @Test
    fun `with the mode off a row held in memory is still edited where it is`() = runBlocking {
        val room = FakeStore(detection("stored"))
        val memory = FakeStore(detection("held"))
        val router = DetectionStoreRouter(isEphemeral = { false }, room = room, ephemeral = memory)

        router.update(detection("held", note = "n"))
        assertEquals("n", memory.rows["held"]?.userNote)
        assertNull(room.rows["held"])

        router.update(detection("stored", note = "s"))
        assertEquals("s", room.rows["stored"]?.userNote)
        assertTrue(router.delete(detection("held")))
        assertTrue(memory.rows.isEmpty())
    }

    // ---- messages ----

    @Test
    fun `the cap note says how many are shown and how many were dropped`() {
        assertNull(memoryCapNote(held = 900, dropped = 0))
        val note = memoryCapNote(held = 9_901, dropped = 99)!!
        assertTrue(note.startsWith("Showing 9,901 of 10,000 detections"))
        assertTrue(note.contains("99 not seen"))
    }

    @Test
    fun `losing the service's memory is said with the number of rows`() {
        assertTrue(memoryDetectionsLostMessage(1).contains("1 detection kept in memory only was lost"))
        assertTrue(memoryDetectionsLostMessage(412).contains("412 detections kept in memory only were lost"))
    }
}
