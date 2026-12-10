package com.flockyou.data.cameras

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.cos
import kotlin.math.floor

/** 0.01 degree cells (about 1.1 km north-south), numbered row-major from the south-west. */
object KnownCameraGrid {
    const val CELL_DEGREES = 0.01
    const val ROWS = 18_000
    const val COLS = 36_000

    fun row(latitude: Double): Int = floor((latitude + 90.0) / CELL_DEGREES).toInt().coerceIn(0, ROWS - 1)
    fun col(longitude: Double): Int = floor((longitude + 180.0) / CELL_DEGREES).toInt().coerceIn(0, COLS - 1)
    fun key(row: Int, col: Int): Int = row * COLS + col
    fun cellOf(latitude: Double, longitude: Double): Int = key(row(latitude), col(longitude))
    fun centerLatitude(key: Int): Double = (key / COLS) * CELL_DEGREES - 90.0 + CELL_DEGREES / 2
    fun centerLongitude(key: Int): Double = (key % COLS) * CELL_DEGREES - 180.0 + CELL_DEGREES / 2
}

/** A group of cameras drawn as one marker; [camera] is set when the group is a single camera. */
data class KnownCameraCluster(
    val latitude: Double,
    val longitude: Double,
    val count: Int,
    val camera: KnownCamera? = null
)

/**
 * Bins points of a viewport into a [rows] x [cols] screen grid. West may be greater than
 * east when the viewport crosses the antimeridian.
 */
class KnownCameraBinner(
    private val south: Double,
    private val west: Double,
    north: Double,
    east: Double,
    private val rows: Int,
    private val cols: Int
) {
    private val latSpan = (north - south).coerceAtLeast(1e-9)
    private val lonSpan = (((east - west) % 360 + 360) % 360).let { if (it == 0.0) 360.0 else it }
    private val counts = IntArray(rows * cols)
    private val latSums = DoubleArray(rows * cols)
    private val lonOffsetSums = DoubleArray(rows * cols)
    private val singles = arrayOfNulls<KnownCamera>(rows * cols)

    fun add(latitude: Double, longitude: Double, weight: Int, camera: KnownCamera? = null) {
        if (weight <= 0 || latitude < south || latitude > south + latSpan) return
        val lonOffset = ((longitude - west) % 360 + 360) % 360
        if (lonOffset > lonSpan) return
        val r = ((latitude - south) / latSpan * rows).toInt().coerceIn(0, rows - 1)
        val c = (lonOffset / lonSpan * cols).toInt().coerceIn(0, cols - 1)
        val i = r * cols + c
        singles[i] = if (counts[i] == 0 && weight == 1) camera else null
        counts[i] += weight
        latSums[i] += latitude * weight
        lonOffsetSums[i] += lonOffset * weight
    }

    fun clusters(): List<KnownCameraCluster> {
        val out = ArrayList<KnownCameraCluster>()
        for (i in counts.indices) {
            val n = counts[i]
            if (n == 0) continue
            var lon = west + lonOffsetSums[i] / n
            if (lon > 180) lon -= 360
            out.add(KnownCameraCluster(latSums[i] / n, lon, n, singles[i]))
        }
        return out
    }
}

/**
 * App-private store of imported camera locations with a spatial grid index.
 *
 * One file: a header (dataset metadata), an index of occupied grid cells, then the camera
 * records grouped by cell. Only the index is kept in memory (20 bytes per occupied cell);
 * records are read per cell on demand and a small number of decoded cells is cached, so
 * radius and viewport queries touch a few kilobytes however large the dataset is.
 *
 * Not encrypted: the content is public map data. The file is replaced atomically, and
 * readers in another process notice the replacement through the file's size and timestamp.
 *
 * Pure java.io so it runs in unit tests.
 */
class KnownCameraFileStore(private val directory: File) {

    enum class ImportMode { REPLACE, MERGE }

    data class ImportResult(
        val info: KnownCameraDatasetInfo,
        val stats: KnownCameraParseStats,
        /** Cameras from this import that are now in the store (duplicates removed). */
        val added: Int
    )

    data class BoundsResult(val cameras: List<KnownCamera>, val truncated: Boolean)

    private class Index(
        val info: KnownCameraDatasetInfo,
        val keys: IntArray,
        val counts: IntArray,
        val offsets: LongArray,
        val lengths: IntArray,
        val dataStart: Long
    )

    private val file = File(directory, FILE_NAME)
    private val lock = Any()
    private var index: Index? = null
    private var stamp = Long.MIN_VALUE
    private val cellCache = object : LinkedHashMap<Int, Array<KnownCamera>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Array<KnownCamera>>?): Boolean =
            size > MAX_CACHED_CELLS
    }

    // ==================== Dataset operations ====================

    /** Metadata of the stored dataset, or null when nothing is imported. */
    fun info(): KnownCameraDatasetInfo? = synchronized(lock) { currentIndex()?.info }

    fun clear() = synchronized(lock) {
        file.delete()
        invalidate()
    }

    /**
     * Import a dataset. [parse] must feed every camera to the sink it is given (normally
     * [KnownCameraParser.parse]). Nothing is changed unless the whole import succeeds.
     *
     * [ImportMode.MERGE] keeps the stored cameras and adds the new ones; a camera present in
     * both (same source id, or same position when it has no id) takes the new values.
     */
    @Throws(IOException::class)
    fun importDataset(
        name: String,
        mode: ImportMode,
        now: Long,
        parse: (sink: (KnownCamera) -> Unit) -> KnownCameraParseStats
    ): ImportResult = synchronized(lock) {
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("Cannot create ${directory.name}")
        }
        val recordsTmp = File(directory, "$FILE_NAME.records.tmp")
        val outTmp = File(directory, "$FILE_NAME.tmp")
        try {
            val acc = RecordAccumulator(recordsTmp)
            val stats: KnownCameraParseStats
            val added: Int
            var sources = emptyList<KnownCameraSource>()
            try {
                stats = parse { acc.add(it) }
                added = acc.count
                if (mode == ImportMode.MERGE) {
                    currentIndex()?.let { previous ->
                        sources = previous.info.sources
                        forEachStoredCamera(previous) { acc.add(it) }
                    }
                }
            } finally {
                acc.close()
            }
            if (acc.count == 0) throw KnownCameraImportException("No camera locations found")

            val source = KnownCameraSource(
                name = KnownCameraTags.clean(name) ?: "Imported file",
                importedAt = now,
                format = stats.format,
                pointCount = added
            )
            val info = KnownCameraDatasetInfo(
                totalCount = acc.count,
                alprCount = acc.alprCount,
                updatedAt = now,
                sources = (sources + source).takeLast(MAX_SOURCES)
            )
            writeStore(acc, info, recordsTmp, outTmp)
            if (!outTmp.renameTo(file)) {
                // Some filesystems refuse to rename over an existing file
                file.delete()
                if (!outTmp.renameTo(file)) throw IOException("Cannot replace the camera dataset")
            }
            invalidate()
            ImportResult(info, stats, added)
        } finally {
            recordsTmp.delete()
            outTmp.delete()
        }
    }

    // ==================== Queries ====================

    /** Cameras within [radiusMeters] of the point, nearest first. */
    fun queryRadius(
        latitude: Double,
        longitude: Double,
        radiusMeters: Double,
        limit: Int = 500
    ): List<KnownCameraHit> {
        if (!KnownCameraTags.isValidCoordinate(latitude, longitude) || !radiusMeters.isFinite()) return emptyList()
        val radius = radiusMeters.coerceIn(1.0, MAX_QUERY_RADIUS_M)
        val dLat = radius / METERS_PER_DEGREE
        val south = (latitude - dLat).coerceAtLeast(-90.0)
        val north = (latitude + dLat).coerceAtMost(90.0)
        // Longitude window from the edge of the box nearest a pole, where a degree of
        // longitude is shortest. A circle that reaches a pole spans every longitude.
        val polewardEdge = maxOf(Math.abs(south), Math.abs(north))
        val dLon = if (polewardEdge >= 90.0) 360.0
        else radius / (METERS_PER_DEGREE * cos(Math.toRadians(polewardEdge)))
        val west = if (dLon >= 180) -180.0 else wrapLongitude(longitude - dLon)
        val east = if (dLon >= 180) 180.0 else wrapLongitude(longitude + dLon)

        val hits = ArrayList<KnownCameraHit>()
        readCells(south, west, north, east) { cameras ->
            for (camera in cameras) {
                val d = KnownCameraGeo.distanceMeters(latitude, longitude, camera.latitude, camera.longitude)
                if (d <= radius) hits.add(KnownCameraHit(camera, d))
            }
            true
        }
        hits.sortBy { it.distanceMeters }
        return if (hits.size > limit) hits.subList(0, limit).toList() else hits
    }

    /** Cameras inside a viewport (west may be greater than east across the antimeridian). */
    fun queryBounds(south: Double, west: Double, north: Double, east: Double, limit: Int = 2000): BoundsResult {
        val out = ArrayList<KnownCamera>()
        var truncated = false
        readCells(south, west, north, east) { cameras ->
            for (camera in cameras) {
                if (camera.latitude < south || camera.latitude > north) continue
                if (!longitudeInRange(camera.longitude, west, east)) continue
                if (out.size >= limit) {
                    truncated = true
                    return@readCells false
                }
                out.add(camera)
            }
            true
        }
        return BoundsResult(out, truncated)
    }

    /**
     * Camera counts of a (large) viewport binned into a [rows] x [cols] grid, from the index
     * alone: no camera record is read, so this is cheap even for a whole-country view.
     * Positions are grid cell centres weighted by count.
     */
    fun clusterCells(
        south: Double,
        west: Double,
        north: Double,
        east: Double,
        rows: Int,
        cols: Int
    ): List<KnownCameraCluster> {
        val binner = KnownCameraBinner(south, west, north, east, rows, cols)
        synchronized(lock) {
            val idx = currentIndex() ?: return emptyList()
            forEachCell(idx, south, west, north, east) { pos ->
                val key = idx.keys[pos]
                binner.add(
                    KnownCameraGrid.centerLatitude(key),
                    KnownCameraGrid.centerLongitude(key),
                    idx.counts[pos]
                )
                true
            }
        }
        return binner.clusters()
    }

    // ==================== Reading ====================

    private fun invalidate() {
        index = null
        stamp = Long.MIN_VALUE
        cellCache.clear()
    }

    /** The index of the file as it is now on disk; reloaded when another process replaced it. */
    private fun currentIndex(): Index? {
        if (!file.isFile) {
            if (index != null) invalidate()
            return null
        }
        val now = file.lastModified() * 31 + file.length()
        if (index == null || now != stamp) {
            cellCache.clear()
            index = try {
                readIndex()
            } catch (e: IOException) {
                null // truncated or corrupt: behaves as "no dataset"
            } catch (e: RuntimeException) {
                null
            }
            stamp = now
        }
        return index
    }

    private fun readIndex(): Index {
        val fileLength = file.length()
        DataInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { input ->
            if (input.readInt() != MAGIC) throw IOException("Not a camera store")
            if (input.readInt() != VERSION) throw IOException("Unsupported camera store version")
            val metaLength = input.readInt()
            if (metaLength < 0 || metaLength > MAX_META_BYTES) throw IOException("Bad metadata length")
            val meta = ByteArray(metaLength)
            input.readFully(meta)
            val total = input.readInt()
            val cellCount = input.readInt()
            if (total < 0 || cellCount < 0 || cellCount > total || total > MAX_STORED_POINTS) {
                throw IOException("Bad counts")
            }
            val keys = IntArray(cellCount)
            val counts = IntArray(cellCount)
            val lengths = IntArray(cellCount)
            val offsets = LongArray(cellCount)
            val dataStart = HEADER_FIXED_BYTES + metaLength + cellCount.toLong() * INDEX_ENTRY_BYTES
            var offset = dataStart
            var sum = 0L
            for (i in 0 until cellCount) {
                keys[i] = input.readInt()
                counts[i] = input.readInt()
                lengths[i] = input.readInt()
                if (counts[i] <= 0 || lengths[i] <= 0 || (i > 0 && keys[i] <= keys[i - 1])) {
                    throw IOException("Bad index entry")
                }
                offsets[i] = offset
                offset += lengths[i]
                sum += counts[i]
            }
            if (sum != total.toLong() || offset != fileLength) throw IOException("Index does not match file")
            val info = KnownCameraMetaCodec.decode(String(meta, Charsets.UTF_8))
                .copy(totalCount = total)
            return Index(info, keys, counts, offsets, lengths, dataStart)
        }
    }

    /**
     * Calls [action] with the cameras of every occupied cell touching the box until it
     * returns false.
     */
    private fun readCells(
        south: Double,
        west: Double,
        north: Double,
        east: Double,
        action: (Array<KnownCamera>) -> Boolean
    ) {
        synchronized(lock) {
            val idx = currentIndex() ?: return
            var raf: RandomAccessFile? = null
            try {
                forEachCell(idx, south, west, north, east) { pos ->
                    val key = idx.keys[pos]
                    val cached = cellCache[key]
                    val cameras = cached ?: run {
                        val f = raf ?: RandomAccessFile(file, "r").also { raf = it }
                        val bytes = ByteArray(idx.lengths[pos])
                        f.seek(idx.offsets[pos])
                        f.readFully(bytes)
                        decodeCell(bytes, idx.counts[pos]).also { cellCache[key] = it }
                    }
                    action(cameras)
                }
            } catch (e: IOException) {
                // The file changed underneath us (replaced by another process): drop the
                // index so the next query reloads it.
                invalidate()
            } finally {
                try {
                    raf?.close()
                } catch (e: IOException) {
                    // nothing to do
                }
            }
        }
    }

    /** Visits the index positions of occupied cells intersecting the box. */
    private inline fun forEachCell(
        idx: Index,
        south: Double,
        west: Double,
        north: Double,
        east: Double,
        action: (Int) -> Boolean
    ) {
        if (south > north || idx.keys.isEmpty()) return
        val rowLo = KnownCameraGrid.row(south)
        val rowHi = KnownCameraGrid.row(north)
        val colLo = KnownCameraGrid.col(west)
        val colHi = KnownCameraGrid.col(east)
        val wraps = west > east
        val colSpan = if (wraps) (KnownCameraGrid.COLS - colLo) + colHi + 1 else colHi - colLo + 1
        if (colSpan <= 0) return

        // Index positions of the row band (keys are sorted row-major)
        val from = lowerBound(idx.keys, KnownCameraGrid.key(rowLo, 0))
        val to = if (rowHi >= KnownCameraGrid.ROWS - 1) idx.keys.size
        else lowerBound(idx.keys, KnownCameraGrid.key(rowHi + 1, 0))

        val cellsInBox = (rowHi - rowLo + 1).toLong() * colSpan
        if (cellsInBox > (to - from)) {
            // Box larger than the data in its band: walk the band
            for (pos in from until to) {
                val c = idx.keys[pos] % KnownCameraGrid.COLS
                val inside = if (wraps) c >= colLo || c <= colHi else c in colLo..colHi
                if (inside && !action(pos)) return
            }
        } else {
            for (row in rowLo..rowHi) {
                for (k in 0 until colSpan) {
                    val col = (colLo + k) % KnownCameraGrid.COLS
                    val pos = java.util.Arrays.binarySearch(idx.keys, from, to, KnownCameraGrid.key(row, col))
                    if (pos >= 0 && !action(pos)) return
                }
            }
        }
    }

    private fun lowerBound(keys: IntArray, target: Int): Int {
        var lo = 0
        var hi = keys.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (keys[mid] < target) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun forEachStoredCamera(idx: Index, action: (KnownCamera) -> Unit) {
        DataInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { input ->
            var toSkip = idx.dataStart
            while (toSkip > 0) {
                val skipped = input.skip(toSkip)
                if (skipped <= 0) throw IOException("Cannot read the stored camera dataset")
                toSkip -= skipped
            }
            repeat(idx.info.totalCount) { action(readRecord(input)) }
        }
    }

    // ==================== Writing ====================

    /** Spools de-duplicated records to a temporary file, remembering only where each one is. */
    private class RecordAccumulator(file: File) {
        private val out = BufferedOutputStream(FileOutputStream(file), 64 * 1024)
        private val scratch = ByteArrayOutputStream(256)
        private val scratchData = DataOutputStream(scratch)
        private val seen = LongHashSet()
        private var position = 0L
        var cells = IntArray(4096)
            private set
        var offsets = LongArray(4096)
            private set
        var lengths = IntArray(4096)
            private set
        var count = 0
            private set
        var alprCount = 0
            private set

        fun add(camera: KnownCamera) {
            if (!seen.add(hash64(camera.key))) return
            if (count >= MAX_STORED_POINTS) {
                throw KnownCameraImportException("The dataset would exceed $MAX_STORED_POINTS camera locations")
            }
            if (count == cells.size) {
                val n = count * 2
                cells = cells.copyOf(n)
                offsets = offsets.copyOf(n)
                lengths = lengths.copyOf(n)
            }
            scratch.reset()
            writeRecord(scratchData, camera)
            scratchData.flush()
            cells[count] = KnownCameraGrid.cellOf(camera.latitude, camera.longitude)
            offsets[count] = position
            lengths[count] = scratch.size()
            scratch.writeTo(out)
            position += scratch.size()
            if (camera.type == KnownCameraType.ALPR) alprCount++
            count++
        }

        fun close() = out.close()
    }

    private fun writeStore(acc: RecordAccumulator, info: KnownCameraDatasetInfo, records: File, target: File) {
        val n = acc.count
        // Sort record numbers by cell without boxing: cell in the high half, number in the low
        val order = LongArray(n) { i -> (acc.cells[i].toLong() shl 32) or i.toLong() }
        order.sort()

        var cellCount = 0
        var previousCell = -1
        for (entry in order) {
            val cell = (entry ushr 32).toInt()
            if (cell != previousCell) {
                cellCount++
                previousCell = cell
            }
        }

        val meta = KnownCameraMetaCodec.encode(info).toByteArray(Charsets.UTF_8)
        FileOutputStream(target).use { fileOut ->
            val out = DataOutputStream(BufferedOutputStream(fileOut, 64 * 1024))
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            out.writeInt(meta.size)
            out.write(meta)
            out.writeInt(n)
            out.writeInt(cellCount)

            // Index: cell key, camera count, byte length (offsets follow from the lengths)
            var i = 0
            var maxLength = 0
            while (i < n) {
                val cell = (order[i] ushr 32).toInt()
                var count = 0
                var bytes = 0L
                while (i < n && (order[i] ushr 32).toInt() == cell) {
                    val length = acc.lengths[order[i].toInt()]
                    bytes += length
                    if (length > maxLength) maxLength = length
                    count++
                    i++
                }
                if (bytes > Int.MAX_VALUE) throw IOException("Grid cell too large")
                out.writeInt(cell)
                out.writeInt(count)
                out.writeInt(bytes.toInt())
            }

            // Records, grouped by cell
            val buffer = ByteArray(maxLength)
            RandomAccessFile(records, "r").use { raf ->
                for (entry in order) {
                    val record = entry.toInt()
                    raf.seek(acc.offsets[record])
                    raf.readFully(buffer, 0, acc.lengths[record])
                    out.write(buffer, 0, acc.lengths[record])
                }
            }
            out.flush()
            fileOut.fd.sync()
        }
    }

    companion object {
        const val FILE_NAME = "known_cameras.bin"

        /** Upper bound of the stored dataset (also after merging). */
        const val MAX_STORED_POINTS = KnownCameraParser.MAX_POINTS
        const val MAX_QUERY_RADIUS_M = 20_000.0

        private const val MAGIC = 0x46594B43 // "FYKC"
        private const val VERSION = 1
        private const val HEADER_FIXED_BYTES = 20L // magic, version, meta length, total, cell count
        private const val INDEX_ENTRY_BYTES = 12
        private const val MAX_META_BYTES = 256 * 1024
        private const val MAX_SOURCES = 20
        private const val MAX_CACHED_CELLS = 512
        private const val METERS_PER_DEGREE = 111_320.0

        internal fun wrapLongitude(longitude: Double): Double {
            var l = longitude
            while (l < -180) l += 360
            while (l > 180) l -= 360
            return l
        }

        internal fun longitudeInRange(longitude: Double, west: Double, east: Double): Boolean =
            if (west <= east) longitude in west..east else longitude >= west || longitude <= east

        private fun writeRecord(out: DataOutputStream, camera: KnownCamera) {
            out.writeInt(Math.round(camera.latitude * 1e7).toInt())
            out.writeInt(Math.round(camera.longitude * 1e7).toInt())
            out.writeByte(camera.type.ordinal)
            out.writeShort(camera.directionDeg ?: -1)
            out.writeUTF(camera.manufacturer.orEmpty().take(KnownCameraTags.MAX_TEXT_LENGTH))
            out.writeUTF(camera.operator.orEmpty().take(KnownCameraTags.MAX_TEXT_LENGTH))
            out.writeUTF(camera.sourceId.orEmpty().take(KnownCameraTags.MAX_TEXT_LENGTH))
        }

        private fun readRecord(input: DataInputStream): KnownCamera {
            val lat = input.readInt() / 1e7
            val lon = input.readInt() / 1e7
            val typeOrdinal = input.readByte().toInt()
            val direction = input.readShort().toInt()
            val manufacturer = input.readUTF()
            val operator = input.readUTF()
            val sourceId = input.readUTF()
            return KnownCamera(
                latitude = lat,
                longitude = lon,
                type = KnownCameraType.entries.getOrElse(typeOrdinal) { KnownCameraType.SURVEILLANCE },
                directionDeg = direction.takeIf { it in 0..359 },
                manufacturer = manufacturer.takeIf { it.isNotEmpty() },
                operator = operator.takeIf { it.isNotEmpty() },
                sourceId = sourceId.takeIf { it.isNotEmpty() }
            )
        }

        private fun decodeCell(bytes: ByteArray, count: Int): Array<KnownCamera> {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            val cameras = Array(count) { readRecord(input) }
            if (input.available() != 0) throw IOException("Cell length mismatch")
            return cameras
        }

        /** FNV-1a, 64 bit. */
        private fun hash64(text: String): Long {
            var h = -0x340d631b7bdddcdbL
            for (c in text) {
                h = h xor c.code.toLong()
                h *= 0x100000001b3L
            }
            return h
        }
    }

    /** Open-addressing set of longs (no boxing: one long per camera during an import). */
    private class LongHashSet {
        private var table = LongArray(1024)
        private var used = BooleanArray(1024)
        private var size = 0

        fun add(value: Long): Boolean {
            if ((size + 1) * 2 > table.size) grow()
            var i = slot(value, table.size)
            while (used[i]) {
                if (table[i] == value) return false
                i = (i + 1) and (table.size - 1)
            }
            used[i] = true
            table[i] = value
            size++
            return true
        }

        private fun slot(value: Long, capacity: Int): Int {
            val mixed = value xor (value ushr 32)
            return (mixed.toInt() * -0x61c88647 ushr 7) and (capacity - 1)
        }

        private fun grow() {
            val oldTable = table
            val oldUsed = used
            table = LongArray(oldTable.size * 2)
            used = BooleanArray(oldTable.size * 2)
            for (j in oldTable.indices) {
                if (!oldUsed[j]) continue
                var i = slot(oldTable[j], table.size)
                while (used[i]) i = (i + 1) and (table.size - 1)
                used[i] = true
                table[i] = oldTable[j]
            }
        }
    }
}
