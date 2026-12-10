package com.flockyou.sweep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IrFrameAnalyzerTest {

    private val w = 160
    private val h = 120

    /** Mutable synthetic frame; planar chroma unless [semiPlanar], optional row padding. */
    private class Canvas(
        val w: Int,
        val h: Int,
        background: Int,
        val yPad: Int = 0,
        val semiPlanar: Boolean = false
    ) {
        val yStride = w + yPad
        val uvPixelStride = if (semiPlanar) 2 else 1
        val uvStride = (w / 2) * uvPixelStride + (if (semiPlanar) 4 else 0)
        val y = ByteArray(yStride * h) { background.toByte() }
        val u = ByteArray(uvStride * (h / 2)) { 128.toByte() }
        val v = ByteArray(uvStride * (h / 2)) { 128.toByte() }

        fun set(x: Int, yy: Int, luma: Int, cb: Int = 128, cr: Int = 128) {
            if (x !in 0 until w || yy !in 0 until h) return
            y[yy * yStride + x] = luma.toByte()
            val c = (yy / 2) * uvStride + (x / 2) * uvPixelStride
            u[c] = cb.toByte()
            v[c] = cr.toByte()
        }

        fun disc(cx: Int, cy: Int, r: Int, luma: Int, cb: Int = 128, cr: Int = 128) {
            for (yy in cy - r..cy + r) for (x in cx - r..cx + r) {
                if ((x - cx) * (x - cx) + (yy - cy) * (yy - cy) <= r * r) set(x, yy, luma, cb, cr)
            }
        }

        fun rect(x0: Int, y0: Int, rw: Int, rh: Int, luma: Int) {
            for (yy in y0 until y0 + rh) for (x in x0 until x0 + rw) set(x, yy, luma)
        }

        fun frame() = YuvFrame(w, h, y, yStride, u, v, uvStride, uvPixelStride)
    }

    private fun analyze(canvas: Canvas) = IrFrameAnalyzer().analyze(canvas.frame())

    @Test
    fun `dark empty frame has no spots`() {
        val result = analyze(Canvas(w, h, 12))
        assertTrue(result.sceneDarkEnough)
        assertFalse(result.sceneWashedOut)
        assertEquals(12, result.meanLuma)
        assertTrue(result.spots.isEmpty())
        assertEquals(0, result.rejectedShape)
        assertEquals(0, result.rejectedColoured)
    }

    @Test
    fun `saturated white point in the dark is found at its position`() {
        val canvas = Canvas(w, h, 12)
        canvas.disc(40, 90, 3, 252)
        val result = analyze(canvas)
        assertEquals(1, result.spots.size)
        val spot = result.spots[0]
        assertEquals(IrTint.NEUTRAL, spot.tint)
        assertEquals(40.5f / w, spot.x, 0.01f)
        assertEquals(90.5f / h, spot.y, 0.01f)
        assertEquals(252, spot.peakLuma)
        assertTrue(spot.score > 0.5f)
    }

    @Test
    fun `violet and pink points are found and tagged violet`() {
        val canvas = Canvas(w, h, 12)
        canvas.disc(30, 30, 3, 240, cb = 200, cr = 150) // violet
        canvas.disc(120, 80, 2, 235, cb = 135, cr = 176) // pink
        val result = analyze(canvas)
        assertEquals(2, result.spots.size)
        assertTrue(result.spots.all { it.tint == IrTint.VIOLET })
    }

    @Test
    fun `visible colour indicator LEDs are rejected`() {
        val canvas = Canvas(w, h, 12)
        canvas.disc(30, 30, 3, 240, cb = 90, cr = 240) // red
        canvas.disc(80, 30, 3, 240, cb = 60, cr = 50) // green
        canvas.disc(130, 30, 3, 240, cb = 230, cr = 100) // blue
        canvas.disc(80, 90, 3, 240, cb = 60, cr = 160) // amber
        val result = analyze(canvas)
        assertTrue(result.spots.isEmpty())
        assertEquals(4, result.rejectedColoured)
    }

    @Test
    fun `large bright areas and streaks are rejected as not point sources`() {
        val canvas = Canvas(w, h, 12)
        canvas.disc(50, 60, 20, 255) // lamp
        canvas.rect(100, 20, 40, 2, 255) // streak / reflection
        val result = analyze(canvas)
        assertTrue(result.spots.isEmpty())
        assertEquals(2, result.rejectedShape)
    }

    @Test
    fun `single hot pixels and dim blobs are ignored`() {
        val canvas = Canvas(w, h, 12)
        canvas.set(20, 20, 255) // hot pixel
        canvas.disc(100, 60, 3, 205) // bright but not saturated
        val result = analyze(canvas)
        assertTrue(result.spots.isEmpty())
        assertEquals(0, result.rejectedShape)
    }

    @Test
    fun `two pixel point is enough`() {
        val canvas = Canvas(w, h, 12)
        canvas.set(60, 60, 255)
        canvas.set(61, 60, 250)
        assertEquals(1, analyze(canvas).spots.size)
    }

    @Test
    fun `bright room is reported as not dark enough`() {
        val canvas = Canvas(w, h, 150)
        canvas.disc(40, 40, 3, 255)
        val result = analyze(canvas)
        assertFalse(result.sceneDarkEnough)
        assertFalse(result.sceneWashedOut)
        // Still listed so the user sees something, but the UI warns.
        assertEquals(1, result.spots.size)
    }

    @Test
    fun `washed out frame reports nothing`() {
        val result = analyze(Canvas(w, h, 250))
        assertTrue(result.sceneWashedOut)
        assertFalse(result.sceneDarkEnough)
        assertTrue(result.spots.isEmpty())
    }

    @Test
    fun `row padding and semi-planar chroma give the same answer`() {
        fun build(yPad: Int, semi: Boolean): IrFrameResult {
            val canvas = Canvas(w, h, 12, yPad, semi)
            canvas.disc(40, 90, 3, 252)
            canvas.disc(110, 30, 3, 240, cb = 200, cr = 150)
            canvas.disc(80, 60, 3, 240, cb = 90, cr = 240)
            return analyze(canvas)
        }
        val plain = build(0, false)
        val padded = build(16, true)
        assertEquals(2, plain.spots.size)
        assertEquals(plain.spots, padded.spots)
        assertEquals(1, padded.rejectedColoured)
    }

    @Test
    fun `spots are capped and ordered by score`() {
        val canvas = Canvas(w, h, 12)
        for (i in 0 until 12) canvas.disc(10 + i * 12, 60, 2, 230 + i * 2)
        val result = IrFrameAnalyzer(IrAnalyzerConfig(maxSpots = 5)).analyze(canvas.frame())
        assertEquals(5, result.spots.size)
        assertEquals(result.spots.sortedByDescending { it.score }, result.spots)
        assertEquals(252, result.spots[0].peakLuma)
    }

    @Test
    fun `analyzer instance can be reused across frames`() {
        val analyzer = IrFrameAnalyzer()
        val first = Canvas(w, h, 12).also { it.disc(40, 40, 3, 252) }
        val second = Canvas(w, h, 12)
        assertEquals(1, analyzer.analyze(first.frame()).spots.size)
        assertEquals(0, analyzer.analyze(second.frame()).spots.size)
        assertEquals(1, analyzer.analyze(first.frame()).spots.size)
    }

    @Test
    fun `tint classification`() {
        assertEquals(IrTint.NEUTRAL, IrFrameAnalyzer.classifyTint(128, 128))
        assertEquals(IrTint.NEUTRAL, IrFrameAnalyzer.classifyTint(140, 118))
        assertEquals(IrTint.VIOLET, IrFrameAnalyzer.classifyTint(212, 235)) // magenta
        assertEquals(IrTint.VIOLET, IrFrameAnalyzer.classifyTint(204, 149)) // violet
        assertEquals(IrTint.VIOLET, IrFrameAnalyzer.classifyTint(135, 176)) // pink
        assertEquals(IrTint.COLOURED, IrFrameAnalyzer.classifyTint(90, 240)) // red
        assertEquals(IrTint.COLOURED, IrFrameAnalyzer.classifyTint(54, 34)) // green
        assertEquals(IrTint.COLOURED, IrFrameAnalyzer.classifyTint(255, 107)) // blue
        assertEquals(IrTint.COLOURED, IrFrameAnalyzer.classifyTint(97, 150)) // warm white / amber
    }

    // ---- tracker ----

    private fun spot(x: Float, y: Float) = IrSpot(x, y, 0.01f, 10, 250, IrTint.NEUTRAL, 0.8f)

    @Test
    fun `tracker reports a spot only after it persists`() {
        val tracker = IrSpotTracker()
        assertTrue(tracker.update(listOf(spot(0.5f, 0.5f))).isEmpty())
        assertTrue(tracker.update(listOf(spot(0.5f, 0.5f))).isEmpty())
        assertEquals(1, tracker.update(listOf(spot(0.5f, 0.5f))).size)
    }

    @Test
    fun `tracker drops one-frame flicker`() {
        val tracker = IrSpotTracker()
        for (i in 0 until 20) {
            // A different random-looking position each frame.
            val out = tracker.update(listOf(spot((i * 37 % 100) / 100f, (i * 61 % 100) / 100f)))
            assertTrue("frame $i", out.isEmpty())
        }
    }

    @Test
    fun `tracker follows a slowly moving spot and tolerates short dropouts`() {
        val tracker = IrSpotTracker()
        var out = emptyList<IrSpot>()
        for (i in 0 until 10) out = tracker.update(listOf(spot(0.2f + i * 0.03f, 0.5f)))
        assertEquals(1, out.size)
        assertEquals(0.47f, out[0].x, 0.001f)
        // Two missed frames: still reported.
        assertEquals(1, tracker.update(emptyList()).size)
        assertEquals(1, tracker.update(emptyList()).size)
        // Third miss: gone.
        assertTrue(tracker.update(emptyList()).isEmpty())
    }

    @Test
    fun `tracker keeps two nearby spots apart and resets`() {
        val tracker = IrSpotTracker()
        var out = emptyList<IrSpot>()
        repeat(3) { out = tracker.update(listOf(spot(0.3f, 0.3f), spot(0.7f, 0.7f))) }
        assertEquals(2, out.size)
        tracker.reset()
        assertTrue(tracker.update(listOf(spot(0.3f, 0.3f))).isEmpty())
    }

    // ---- geometry ----

    @Test
    fun `upright rotation for back and front cameras`() {
        assertEquals(90, IrFrameGeometry.uprightRotation(90, 0, frontFacing = false))
        assertEquals(0, IrFrameGeometry.uprightRotation(90, 90, frontFacing = false))
        assertEquals(180, IrFrameGeometry.uprightRotation(90, 270, frontFacing = false))
        assertEquals(270, IrFrameGeometry.uprightRotation(270, 0, frontFacing = true))
        assertEquals(0, IrFrameGeometry.uprightRotation(270, 90, frontFacing = true))
        assertEquals(180, IrFrameGeometry.uprightRotation(270, 270, frontFacing = true))
    }

    @Test
    fun `points map through rotation and mirror`() {
        fun check(expectedX: Float, expectedY: Float, rotation: Int, mirror: Boolean) {
            val (x, y) = IrFrameGeometry.mapPoint(0.2f, 0.1f, rotation, mirror)
            assertEquals(expectedX, x, 1e-6f)
            assertEquals(expectedY, y, 1e-6f)
        }
        check(0.2f, 0.1f, 0, false)
        check(0.9f, 0.2f, 90, false)
        check(0.8f, 0.9f, 180, false)
        check(0.1f, 0.8f, 270, false)
        check(0.8f, 0.1f, 0, true)
        check(0.1f, 0.2f, 90, true)
    }

    @Test
    fun `argb conversion rotates and mirrors consistently with point mapping`() {
        // 4x2 frame, each pixel a distinct grey.
        val fw = 4
        val fh = 2
        val y = ByteArray(fw * fh) { (it * 20 + 10).toByte() }
        val u = ByteArray(2) { 128.toByte() }
        val v = ByteArray(2) { 128.toByte() }
        val frame = YuvFrame(fw, fh, y, fw, u, v, 2, 1)
        fun grey(value: Int) = (0xFF shl 24) or (value shl 16) or (value shl 8) or value

        val plain = IntArray(8)
        IrFrameGeometry.toArgb(frame, 0, false, plain)
        assertEquals(grey(10), plain[0])
        assertEquals(grey(150), plain[7])

        for (rotation in intArrayOf(0, 90, 180, 270)) for (mirror in booleanArrayOf(false, true)) {
            val outW = IrFrameGeometry.outputWidth(frame, rotation)
            val outH = IrFrameGeometry.outputHeight(frame, rotation)
            val out = IntArray(outW * outH)
            IrFrameGeometry.toArgb(frame, rotation, mirror, out)
            for (row in 0 until fh) for (col in 0 until fw) {
                val (nx, ny) = IrFrameGeometry.mapPoint((col + 0.5f) / fw, (row + 0.5f) / fh, rotation, mirror)
                val dx = (nx * outW).toInt()
                val dy = (ny * outH).toInt()
                assertEquals("rot $rotation mirror $mirror ($col,$row)", grey((row * fw + col) * 20 + 10), out[dy * outW + dx])
            }
        }
    }

    @Test
    fun `argb conversion renders colour`() {
        val frame = YuvFrame(2, 2, ByteArray(4) { 81.toByte() }, 2, byteArrayOf(90), byteArrayOf(240.toByte()), 1, 1)
        val out = IntArray(4)
        IrFrameGeometry.toArgb(frame, 0, false, out)
        val r = (out[0] shr 16) and 0xFF
        val g = (out[0] shr 8) and 0xFF
        val b = out[0] and 0xFF
        assertTrue("r=$r g=$g b=$b", r > 220 && g < 30 && b < 30)
    }

    @Test
    fun `spot radius is rescaled after a quarter turn`() {
        val spot = IrSpot(0.25f, 0.5f, 0.05f, 10, 250, IrTint.NEUTRAL, 0.5f)
        val turned = IrFrameGeometry.mapSpot(spot, 90, false, 640, 480)
        assertEquals(0.5f, turned.x, 1e-6f)
        assertEquals(0.25f, turned.y, 1e-6f)
        assertEquals(0.05f * 640 / 480, turned.radius, 1e-6f)
        assertEquals(0.05f, IrFrameGeometry.mapSpot(spot, 180, true, 640, 480).radius, 1e-6f)
    }
}
