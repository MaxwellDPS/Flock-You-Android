package com.flockyou.data.cameras

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class KnownCameraFileStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store(dir: File = tmp.root) = KnownCameraFileStore(dir)

    private fun alpr(lat: Double, lon: Double, id: String? = null, direction: Int? = null) =
        KnownCamera(lat, lon, KnownCameraType.ALPR, direction, "Flock Safety", "Test PD", id)

    private fun KnownCameraFileStore.put(
        cameras: List<KnownCamera>,
        mode: KnownCameraFileStore.ImportMode = KnownCameraFileStore.ImportMode.REPLACE,
        name: String = "test.geojson",
        now: Long = 1_000L
    ) = importDataset(name, mode, now) { sink ->
        cameras.forEach(sink)
        KnownCameraParseStats("GeoJSON", cameras.size, 0)
    }

    // ==================== Round trip and metadata ====================

    @Test
    fun `empty store has no data`() {
        val s = store()
        assertNull(s.info())
        assertTrue(s.queryRadius(10.0, 10.0, 500.0).isEmpty())
        assertTrue(s.queryBounds(-90.0, -180.0, 90.0, 180.0).cameras.isEmpty())
        assertTrue(s.clusterCells(-90.0, -180.0, 90.0, 180.0, 4, 4).isEmpty())
    }

    @Test
    fun `cameras survive a round trip with all fields`() {
        val s = store()
        val generic = KnownCamera(37.21, -93.28, KnownCameraType.SURVEILLANCE)
        s.put(listOf(alpr(37.2090, -93.2923, "node/1", 90), generic), now = 42L)

        val info = s.info()!!
        assertEquals(2, info.totalCount)
        assertEquals(1, info.alprCount)
        assertEquals(42L, info.updatedAt)
        assertEquals(listOf(KnownCameraSource("test.geojson", 42L, "GeoJSON", 2)), info.sources)

        val all = s.queryBounds(37.0, -94.0, 38.0, -93.0).cameras.sortedBy { it.longitude }
        assertEquals(2, all.size)
        assertEquals(alpr(37.2090, -93.2923, "node/1", 90), all[0])
        assertEquals(generic, all[1])
    }

    @Test
    fun `a second store instance reads what the first wrote`() {
        store().put(listOf(alpr(10.0, 10.0, "a")))
        // Another process: a new instance over the same directory
        assertEquals(1, store().info()!!.totalCount)
        assertEquals(1, store().queryRadius(10.0, 10.0, 50.0).size)
    }

    @Test
    fun `an instance notices a dataset replaced behind its back`() {
        val reader = store()
        val writer = store()
        writer.put(listOf(alpr(10.0, 10.0, "a")))
        assertEquals(1, reader.queryRadius(10.0, 10.0, 50.0).size)

        writer.put(listOf(alpr(20.0, 20.0, "b"), alpr(20.0005, 20.0, "c")), now = 2_000L)
        assertTrue(reader.queryRadius(10.0, 10.0, 50.0).isEmpty())
        assertEquals(2, reader.queryRadius(20.0, 20.0, 200.0).size)

        writer.clear()
        assertNull(reader.info())
        assertTrue(reader.queryRadius(20.0, 20.0, 200.0).isEmpty())
    }

    // ==================== Replace / merge / clear ====================

    @Test
    fun `replace drops the previous dataset`() {
        val s = store()
        s.put(listOf(alpr(10.0, 10.0, "a"), alpr(11.0, 11.0, "b")))
        s.put(listOf(alpr(12.0, 12.0, "c")), name = "new.csv", now = 2_000L)

        val info = s.info()!!
        assertEquals(1, info.totalCount)
        assertEquals(listOf("new.csv"), info.sources.map { it.name })
        assertTrue(s.queryRadius(10.0, 10.0, 100.0).isEmpty())
    }

    @Test
    fun `merge keeps existing cameras, updates shared ones and records both sources`() {
        val s = store()
        s.put(listOf(alpr(10.0, 10.0, "a"), alpr(11.0, 11.0, "b")), name = "first.json")
        val updatedB = alpr(11.0, 11.0, "b", direction = 180)
        val result = s.put(
            listOf(updatedB, alpr(12.0, 12.0, "c")),
            mode = KnownCameraFileStore.ImportMode.MERGE,
            name = "second.json",
            now = 2_000L
        )

        assertEquals(2, result.added)
        val info = s.info()!!
        assertEquals(3, info.totalCount)
        assertEquals(listOf("first.json", "second.json"), info.sources.map { it.name })
        // The newer import wins for the camera present in both
        assertEquals(180, s.queryRadius(11.0, 11.0, 50.0).single().camera.directionDeg)
        assertEquals(1, s.queryRadius(10.0, 10.0, 50.0).size)
        assertEquals(1, s.queryRadius(12.0, 12.0, 50.0).size)
    }

    @Test
    fun `duplicates inside one file are stored once`() {
        val s = store()
        val result = s.put(
            listOf(
                alpr(10.0, 10.0, "a"), alpr(10.0, 10.0, "a"),
                // No id: same position is the same camera
                KnownCamera(11.0, 11.0, KnownCameraType.ALPR), KnownCamera(11.0, 11.0, KnownCameraType.ALPR)
            )
        )
        assertEquals(2, result.added)
        assertEquals(2, s.info()!!.totalCount)
    }

    @Test
    fun `merge into an empty store behaves like replace`() {
        val s = store()
        s.put(listOf(alpr(10.0, 10.0, "a")), mode = KnownCameraFileStore.ImportMode.MERGE)
        assertEquals(1, s.info()!!.totalCount)
    }

    @Test
    fun `clear removes the dataset`() {
        val s = store()
        s.put(listOf(alpr(10.0, 10.0, "a")))
        s.clear()
        assertNull(s.info())
        assertTrue(s.queryRadius(10.0, 10.0, 100.0).isEmpty())
        assertFalse(File(tmp.root, KnownCameraFileStore.FILE_NAME).exists())
    }

    @Test
    fun `a failed import leaves the stored dataset untouched and no temp files`() {
        val s = store()
        s.put(listOf(alpr(10.0, 10.0, "a")))
        try {
            s.importDataset("bad.json", KnownCameraFileStore.ImportMode.REPLACE, 5_000L) { sink ->
                sink(alpr(50.0, 50.0, "x"))
                throw KnownCameraImportException("Malformed JSON")
            }
            fail("expected failure")
        } catch (e: KnownCameraImportException) {
            // expected
        }
        assertEquals(1, s.info()!!.totalCount)
        assertEquals(1, s.queryRadius(10.0, 10.0, 50.0).size)
        assertTrue(s.queryRadius(50.0, 50.0, 50.0).isEmpty())
        assertEquals(listOf(KnownCameraFileStore.FILE_NAME), tmp.root.list()!!.toList())
    }

    @Test
    fun `a corrupt store file reads as no dataset instead of crashing`() {
        val s = store()
        s.put((0 until 50).map { alpr(10.0 + it * 0.02, 10.0, "n$it") })
        val file = File(tmp.root, KnownCameraFileStore.FILE_NAME)

        // Truncated
        RandomAccessFile(file, "rw").use { it.setLength(file.length() - 7) }
        assertNull(store().info())
        assertTrue(store().queryRadius(10.0, 10.0, 500.0).isEmpty())

        // Garbage
        file.writeBytes(ByteArray(300) { 0x5A })
        assertNull(store().info())

        // And a new import recovers
        s.put(listOf(alpr(10.0, 10.0, "a")), now = 9_000L)
        assertNotNull(s.info())
    }

    // ==================== Grid index queries ====================

    @Test
    fun `radius query returns only cameras inside the radius, nearest first`() {
        val s = store()
        // ~111 m per 0.001 degree of latitude
        s.put(
            listOf(
                alpr(40.0000, -75.0, "at"),
                alpr(40.0010, -75.0, "111m"),
                alpr(40.0030, -75.0, "333m"),
                alpr(40.0200, -75.0, "2.2km"),
                alpr(41.0, -75.0, "far")
            )
        )
        val hits = s.queryRadius(40.0, -75.0, 400.0)
        assertEquals(listOf("at", "111m", "333m"), hits.map { it.camera.sourceId })
        assertEquals(0.0, hits[0].distanceMeters, 0.5)
        assertEquals(111.2, hits[1].distanceMeters, 1.0)

        assertEquals(listOf("at"), s.queryRadius(40.0, -75.0, 100.0).map { it.camera.sourceId })
        assertEquals(4, s.queryRadius(40.0, -75.0, 5_000.0).size)
    }

    @Test
    fun `radius query finds cameras across grid cell boundaries`() {
        val s = store()
        // Either side of the 0.01 degree cell edges in both axes
        s.put(
            listOf(
                alpr(40.0099, -75.0001, "sw-side"),
                alpr(40.0101, -74.9999, "ne-side"),
                alpr(40.0099, -74.9999, "se-side"),
                alpr(40.0101, -75.0001, "nw-side")
            )
        )
        assertEquals(4, s.queryRadius(40.0100, -75.0000, 60.0).size)
    }

    @Test
    fun `radius query works across the antimeridian and near the pole`() {
        val s = store()
        s.put(
            listOf(
                alpr(10.0, 179.9995, "east-of-line"),
                alpr(10.0, -179.9995, "west-of-line"),
                alpr(89.9990, 45.0, "pole-a"),
                alpr(89.9990, -135.0, "pole-b")
            )
        )
        assertEquals(2, s.queryRadius(10.0, 179.9999, 300.0).size)
        assertEquals(2, s.queryRadius(10.0, -179.9999, 300.0).size)
        // The two polar cameras are ~220 m apart through the pole but 180 degrees of longitude apart
        assertEquals(2, s.queryRadius(89.9995, 45.0, 500.0).size)
    }

    @Test
    fun `invalid query arguments return nothing`() {
        val s = store()
        s.put(listOf(alpr(10.0, 10.0, "a")))
        assertTrue(s.queryRadius(Double.NaN, 10.0, 100.0).isEmpty())
        assertTrue(s.queryRadius(10.0, 10.0, Double.NaN).isEmpty())
        assertTrue(s.queryRadius(95.0, 10.0, 100.0).isEmpty())
    }

    @Test
    fun `bounds query filters exactly and reports truncation`() {
        val s = store()
        s.put((0 until 100).map { alpr(40.0 + it * 0.001, -75.0 + it * 0.001, "n$it") })

        val inBox = s.queryBounds(40.0195, -74.9805, 40.0305, -74.9695)
        assertEquals((20..30).map { "n$it" }.toSet(), inBox.cameras.map { it.sourceId }.toSet())
        assertFalse(inBox.truncated)

        val limited = s.queryBounds(39.0, -76.0, 41.0, -74.0, limit = 10)
        assertEquals(10, limited.cameras.size)
        assertTrue(limited.truncated)

        // Viewport crossing the antimeridian (west > east) excludes everything here
        assertTrue(s.queryBounds(39.0, 170.0, 41.0, -170.0).cameras.isEmpty())
    }

    @Test
    fun `cluster counts from the index add up and stay inside the viewport`() {
        val s = store()
        val cameras = ArrayList<KnownCamera>()
        // 60 around Minneapolis, 40 around St. Louis, 5 in London
        repeat(60) { cameras.add(alpr(44.97 + it * 0.002, -93.26 - it * 0.002, "m$it")) }
        repeat(40) { cameras.add(alpr(38.62 + it * 0.002, -90.19 + it * 0.002, "s$it")) }
        repeat(5) { cameras.add(alpr(51.50 + it * 0.002, -0.12, "l$it")) }
        s.put(cameras)

        val usa = s.clusterCells(24.0, -125.0, 50.0, -66.0, rows = 8, cols = 8)
        assertEquals(100, usa.sumOf { it.count })
        assertTrue(usa.size in 2..6)
        assertTrue(usa.all { it.latitude in 24.0..50.0 && it.longitude in -125.0..-66.0 })
        assertTrue(usa.all { it.camera == null })

        val world = s.clusterCells(-85.0, -180.0, 85.0, 180.0, rows = 4, cols = 4)
        assertEquals(105, world.sumOf { it.count })
    }

    @Test
    fun `binner keeps a lone camera and merges neighbours`() {
        val binner = KnownCameraBinner(south = 0.0, west = 0.0, north = 10.0, east = 10.0, rows = 2, cols = 2)
        val lone = alpr(1.0, 1.0, "lone")
        binner.add(1.0, 1.0, 1, lone)
        binner.add(8.0, 8.0, 1, alpr(8.0, 8.0, "a"))
        binner.add(9.0, 9.0, 1, alpr(9.0, 9.0, "b"))
        binner.add(20.0, 20.0, 1, alpr(20.0, 20.0, "outside"))

        val clusters = binner.clusters().sortedBy { it.count }
        assertEquals(2, clusters.size)
        assertEquals(lone, clusters[0].camera)
        assertEquals(2, clusters[1].count)
        assertNull(clusters[1].camera)
        assertEquals(8.5, clusters[1].latitude, 1e-9)
        assertEquals(8.5, clusters[1].longitude, 1e-9)
    }

    @Test
    fun `binner handles a viewport across the antimeridian`() {
        val binner = KnownCameraBinner(south = 0.0, west = 170.0, north = 10.0, east = -170.0, rows = 1, cols = 1)
        binner.add(5.0, 179.0, 1)
        binner.add(5.0, -179.0, 1)
        binner.add(5.0, 0.0, 1) // other side of the world
        val cluster = binner.clusters().single()
        assertEquals(2, cluster.count)
        assertEquals(180.0, Math.abs(cluster.longitude), 1e-9)
    }

    @Test
    fun `large dataset is indexed and queried correctly`() {
        // 120k points on a lattice over ~3.5 x 3.5 degrees: larger than a national ALPR export
        val s = store()
        val n = 120_000
        val side = 347 // 347 * 347 > 120k
        val result = s.importDataset("big", KnownCameraFileStore.ImportMode.REPLACE, 1L) { sink ->
            for (i in 0 until n) {
                sink(alpr(30.0 + (i / side) * 0.01, -100.0 + (i % side) * 0.01, "n$i"))
            }
            KnownCameraParseStats("test", n, 0)
        }
        assertEquals(n, result.added)
        assertEquals(n, s.info()!!.totalCount)

        // Lattice spacing is 0.01 degree (~1.1 km north-south, ~0.96 km east-west at 30 N):
        // a 600 m radius around a lattice point holds exactly that point.
        val one = s.queryRadius(30.50, -99.50, 600.0)
        assertEquals(1, one.size)
        assertEquals("n${50 * side + 50}", one[0].camera.sourceId)

        // 1.2 km: the point and its four direct neighbours
        assertEquals(5, s.queryRadius(30.50, -99.50, 1_200.0).size)

        assertEquals(n, s.clusterCells(29.0, -101.0, 35.0, -95.0, 16, 16).sumOf { it.count })
    }
}
