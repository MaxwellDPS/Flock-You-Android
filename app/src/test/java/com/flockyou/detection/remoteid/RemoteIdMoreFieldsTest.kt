package com.flockyou.detection.remoteid

import com.flockyou.detection.remoteid.RemoteIdTestVectors as V
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Accuracy, classification, operating area, further IDs and authentication of a Remote ID broadcast. */
class RemoteIdMoreFieldsTest {

    private val t0 = 1_700_000_000_000L
    private val address = "AA:BB:CC:00:00:01"

    /** Authentication page 0, built from the ODID_Auth_encoded_page_zero layout. */
    private fun authPageZero(authType: Int, lastPage: Int, length: Int, rawTimestamp: Long): ByteArray =
        ByteArray(25).also {
            it[0] = ((2 shl 4) or V.VERSION).toByte()
            it[1] = (authType shl 4).toByte()
            it[2] = lastPage.toByte()
            it[3] = length.toByte()
            for (i in 0..3) it[4 + i] = ((rawTimestamp shr (8 * i)) and 0xFF).toByte()
        }

    private fun authPage(authType: Int, page: Int): ByteArray = ByteArray(25).also {
        it[0] = ((2 shl 4) or V.VERSION).toByte()
        it[1] = ((authType shl 4) or page).toByte()
        it[2] = 0x7F // data, which on page 0 would be the last page index
    }

    private fun parse(bytes: ByteArray) = RemoteIdParser.parseSingle(bytes)!!

    @Test
    fun `location carries all four accuracy codes and the timestamp accuracy`() {
        val m = parse(V.sampleLocation()) as RemoteIdMessage.Location
        assertEquals(10, m.horizontalAccuracyCode)
        assertEquals(4, m.verticalAccuracyCode)
        assertEquals(3, m.baroAccuracyCode)
        assertEquals(2, m.speedAccuracyCode)
        assertEquals(1, m.timestampAccuracyTenths)
        assertEquals(0x1234, m.timestampTenths)

        val unknown = V.sampleLocation().also { it[20] = 0; it[23] = 0 }
        val u = parse(unknown) as RemoteIdMessage.Location
        assertEquals(0, u.speedAccuracyCode)
        assertNull(u.timestampAccuracyTenths)
    }

    @Test
    fun `authentication page zero gives pages length and time, later pages do not`() {
        val zero = parse(authPageZero(authType = 3, lastPage = 2, length = 63, rawTimestamp = 200_000_000L))
            as RemoteIdMessage.Authentication
        assertEquals(3, zero.authType)
        assertEquals(0, zero.pageNumber)
        assertEquals(2, zero.lastPageIndex)
        assertEquals(63, zero.lengthBytes)
        assertEquals(1546300800L + 200_000_000L, zero.timestampEpochSeconds)

        val later = parse(authPage(authType = 3, page = 1)) as RemoteIdMessage.Authentication
        assertEquals(1, later.pageNumber)
        assertNull(later.lastPageIndex)
        assertNull(later.lengthBytes)

        // More data than the stated pages can hold (17 + 23 per further page), or a page index over 15
        val tooLong = parse(authPageZero(1, lastPage = 0, length = 18, rawTimestamp = 0)) as RemoteIdMessage.Authentication
        assertNull(tooLong.lengthBytes)
        assertNull(tooLong.timestampEpochSeconds)
        val tooManyPages = parse(authPageZero(1, lastPage = 16, length = 10, rawTimestamp = 0)) as RemoteIdMessage.Authentication
        assertNull(tooManyPages.lastPageIndex)
    }

    @Test
    fun `code wording follows the reference enums and leaves reserved codes out`() {
        assertEquals("within 10 m", RemoteIdCodes.horizontalAccuracy(10))
        assertEquals("within 18.5 km", RemoteIdCodes.horizontalAccuracy(1))
        assertEquals("within 1 m", RemoteIdCodes.horizontalAccuracy(12))
        assertNull(RemoteIdCodes.horizontalAccuracy(0))
        assertNull(RemoteIdCodes.horizontalAccuracy(13))
        assertEquals("within 10 m", RemoteIdCodes.verticalAccuracy(4))
        assertNull(RemoteIdCodes.verticalAccuracy(7))
        assertEquals("within 3 m/s", RemoteIdCodes.speedAccuracy(2))
        assertNull(RemoteIdCodes.speedAccuracy(5))
        assertEquals("within 0.1 s", RemoteIdCodes.timestampAccuracy(1))
        assertEquals("within 1.5 s", RemoteIdCodes.timestampAccuracy(15))
        assertNull(RemoteIdCodes.timestampAccuracy(0))
        assertEquals("07:46.0 past the hour (UTC)", RemoteIdCodes.timeInHour(4660))
        assertNull(RemoteIdCodes.timeInHour(36001))
        assertEquals("Specific", RemoteIdCodes.euCategory(2))
        assertNull(RemoteIdCodes.euCategory(0))
        assertEquals("C0", RemoteIdCodes.euClass(1))
        assertEquals("C6", RemoteIdCodes.euClass(7))
        assertNull(RemoteIdCodes.euClass(8))
        assertEquals("Message set signature", RemoteIdCodes.authType(3))
        assertNull(RemoteIdCodes.authType(0))
        assertNull(RemoteIdCodes.authType(6))
        assertEquals("Emergency description", RemoteIdCodes.descriptionType(1))
        assertNull(RemoteIdCodes.descriptionType(3))
    }

    @Test
    fun `the snapshot keeps the further fields and survives storage`() {
        val tracker = RemoteIdTracker()
        val session = RemoteIdParser.parseSingle(V.basicId(4, 2, "SESSION1"))!!
        val messages = listOf(
            parse(V.sampleBasicId()), session, parse(V.sampleLocation()), parse(V.sampleSystem()),
            parse(V.operatorId("FIN87astrdge12k8")), parse(V.selfId("Roof survey").also { it[1] = 1 }),
            parse(authPageZero(3, lastPage = 2, length = 63, rawTimestamp = 200_000_000L)),
            parse(authPage(3, 1))
        )
        val snapshot = tracker.onFrame(RemoteIdTransport.BLUETOOTH_EXTENDED, address, -60, messages, now = t0)!!.snapshot

        assertEquals(V.SERIAL, snapshot.uasId)
        assertEquals(2, snapshot.allIds.size)
        assertEquals(1, snapshot.otherIds.size)
        assertEquals(RemoteIdIdType.SPECIFIC_SESSION, snapshot.otherIds[0].first)
        assertEquals(10, snapshot.horizontalAccuracyCode)
        assertEquals(4, snapshot.verticalAccuracyCode)
        assertEquals(3, snapshot.baroAccuracyCode)
        assertEquals(2, snapshot.speedAccuracyCode)
        assertEquals(0x1234, snapshot.droneTimestampTenths)
        assertEquals(1546300800L + 200_000_000L, snapshot.systemTimestampEpochSeconds)
        assertEquals("Specific, class C4", snapshot.euClassification)
        assertEquals(1, snapshot.areaCount)
        assertEquals(50, snapshot.areaRadiusM)
        assertEquals(120.0, snapshot.areaCeilingM!!, 1e-9)
        assertEquals(1, snapshot.selfIdType)
        assertEquals(0, snapshot.operatorIdType)
        assertEquals("Message set signature, 3 pages, 63 bytes", snapshot.authSummary)
        assertEquals(1546300800L + 200_000_000L, snapshot.authTimestampEpochSeconds)
        assertTrue(snapshot.describeLines().any { it == "Authentication message: Message set signature, 3 pages, 63 bytes (not verified)" })

        val stored = RemoteIdSnapshot.fromRawData(RemoteIdSnapshot.RAW_DATA_PREFIX + com.google.gson.Gson().toJson(snapshot))!!
        assertEquals(snapshot, stored)
    }

    @Test
    fun `a row stored by an older version reads back with nothing invented`() {
        val old = RemoteIdSnapshot.fromRawData(RemoteIdSnapshot.RAW_DATA_PREFIX + """{"uasId":"X1","transports":["WIFI_BEACON"]}""")!!
        assertTrue(old.allIds.isEmpty())
        assertTrue(old.otherIds.isEmpty())
        assertNull(old.horizontalAccuracyCode)
        assertNull(old.euClassification)
        assertNull(old.authSummary)
    }

    @Test
    fun `an undeclared classification and a drone without authentication show nothing`() {
        val snapshot = RemoteIdSnapshot(classificationType = 0, categoryEu = 2, classEu = 5, authType = 0)
        assertNull(snapshot.euClassification)
        assertNull(snapshot.authSummary)
    }
}
