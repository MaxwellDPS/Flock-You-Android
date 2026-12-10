package com.flockyou.sweep

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * One camera frame in YUV 4:2:0 layout (the planes of an `ImageFormat.YUV_420_888` image,
 * copied out). Chroma is subsampled 2x2; [uvPixelStride] is 1 for planar and 2 for
 * semi-planar buffers.
 */
class YuvFrame(
    val width: Int,
    val height: Int,
    val y: ByteArray,
    val yRowStride: Int,
    val u: ByteArray,
    val v: ByteArray,
    val uvRowStride: Int,
    val uvPixelStride: Int
)

data class IrAnalyzerConfig(
    /** Mean luma above which the room is too bright for the tool to be meaningful. */
    val darkSceneMaxMeanLuma: Int = 70,
    /** Pixels at least this bright (and well above the scene mean) form blobs. */
    val brightLuma: Int = 190,
    val brightAboveMean: Int = 70,
    /** A blob must contain a pixel at least this bright (sensor saturation). */
    val saturatedLuma: Int = 225,
    /** Smallest blob in pixels; rejects single hot pixels and sensor noise. */
    val minAreaPx: Int = 2,
    /** Largest blob as a fraction of the frame; bigger ones are lamps, screens, windows. */
    val maxAreaFraction: Float = 0.004f,
    val maxAspectRatio: Float = 2.5f,
    /** Blob pixels / bounding box area; rejects streaks and ragged reflections. */
    val minFill: Float = 0.45f,
    /** If more than this fraction of the frame is bright, nothing is reported. */
    val maxBrightFraction: Float = 0.2f,
    val maxSpots: Int = 8,
    val maxBlobs: Int = 400
)

/** How the blob looks to the camera. Near-infrared LEDs show up white or pink-violet. */
enum class IrTint { NEUTRAL, VIOLET, COLOURED }

data class IrSpot(
    /** Centre, normalised 0..1 in frame coordinates. */
    val x: Float,
    val y: Float,
    /** Radius normalised by the frame width. */
    val radius: Float,
    val areaPx: Int,
    val peakLuma: Int,
    val tint: IrTint,
    /** 0..1, higher is a brighter, smaller, higher-contrast point. */
    val score: Float
)

data class IrFrameResult(
    val meanLuma: Int,
    val sceneDarkEnough: Boolean,
    /** True when so much of the frame is bright that point sources cannot be told apart. */
    val sceneWashedOut: Boolean,
    val spots: List<IrSpot>,
    /** Bright blobs rejected as too large or not compact (lamps, screens, reflections). */
    val rejectedShape: Int,
    /** Small bright points rejected for a clearly visible-light colour (red, green, blue, amber). */
    val rejectedColoured: Int
)

/**
 * Finds small saturated white/violet point sources in a dark frame: what the night-vision
 * LEDs of a hidden camera look like through a phone camera whose infrared filter leaks.
 *
 * Deterministic and free of Android types. An instance keeps scratch buffers, so use one
 * instance per thread.
 */
class IrFrameAnalyzer(private val config: IrAnalyzerConfig = IrAnalyzerConfig()) {

    private var visited = ByteArray(0)
    private var stack = IntArray(0)

    fun analyze(frame: YuvFrame): IrFrameResult {
        val w = frame.width
        val h = frame.height
        val pixels = w * h
        if (w <= 0 || h <= 0) return IrFrameResult(0, false, false, emptyList(), 0, 0)
        if (visited.size < pixels) {
            visited = ByteArray(pixels)
            stack = IntArray(pixels)
        } else {
            java.util.Arrays.fill(visited, 0, pixels, 0)
        }

        var sum = 0L
        for (row in 0 until h) {
            val base = row * frame.yRowStride
            for (col in 0 until w) sum += frame.y[base + col].toInt() and 0xFF
        }
        val mean = (sum / pixels).toInt()
        val threshold = min(245, max(config.brightLuma, mean + config.brightAboveMean))

        var bright = 0
        for (row in 0 until h) {
            val base = row * frame.yRowStride
            for (col in 0 until w) {
                if ((frame.y[base + col].toInt() and 0xFF) >= threshold) bright++
            }
        }
        val dark = mean <= config.darkSceneMaxMeanLuma
        if (bright > pixels * config.maxBrightFraction) {
            return IrFrameResult(mean, dark, true, emptyList(), 0, 0)
        }

        val maxArea = max(config.minAreaPx, (pixels * config.maxAreaFraction).toInt())
        val spots = ArrayList<IrSpot>()
        var rejectedShape = 0
        var rejectedColoured = 0
        var blobs = 0

        for (row in 0 until h) {
            for (col in 0 until w) {
                val index = row * w + col
                if (visited[index].toInt() != 0) continue
                if ((frame.y[row * frame.yRowStride + col].toInt() and 0xFF) < threshold) continue
                if (blobs >= config.maxBlobs) break
                blobs++

                // Flood fill (8-connected) collecting blob statistics.
                var top = 0
                stack[top++] = index
                visited[index] = 1
                var area = 0
                var peak = 0
                var sumX = 0L
                var sumY = 0L
                var sumU = 0L
                var sumV = 0L
                var minX = col
                var maxX = col
                var minY = row
                var maxY = row
                while (top > 0) {
                    val p = stack[--top]
                    val px = p % w
                    val py = p / w
                    val luma = frame.y[py * frame.yRowStride + px].toInt() and 0xFF
                    area++
                    if (luma > peak) peak = luma
                    sumX += px
                    sumY += py
                    val c = (py / 2) * frame.uvRowStride + (px / 2) * frame.uvPixelStride
                    if (c < frame.u.size && c < frame.v.size) {
                        sumU += frame.u[c].toInt() and 0xFF
                        sumV += frame.v[c].toInt() and 0xFF
                    } else {
                        sumU += 128
                        sumV += 128
                    }
                    if (px < minX) minX = px
                    if (px > maxX) maxX = px
                    if (py < minY) minY = py
                    if (py > maxY) maxY = py
                    for (ny in max(0, py - 1)..min(h - 1, py + 1)) {
                        for (nx in max(0, px - 1)..min(w - 1, px + 1)) {
                            val n = ny * w + nx
                            if (visited[n].toInt() != 0) continue
                            if ((frame.y[ny * frame.yRowStride + nx].toInt() and 0xFF) < threshold) continue
                            visited[n] = 1
                            stack[top++] = n
                        }
                    }
                }

                if (peak < config.saturatedLuma || area < config.minAreaPx) continue
                val boxW = maxX - minX + 1
                val boxH = maxY - minY + 1
                val aspect = max(boxW, boxH).toFloat() / min(boxW, boxH)
                val fill = area.toFloat() / (boxW * boxH)
                if (area > maxArea || aspect > config.maxAspectRatio || fill < config.minFill) {
                    rejectedShape++
                    continue
                }
                val tint = classifyTint((sumU / area).toInt(), (sumV / area).toInt())
                if (tint == IrTint.COLOURED) {
                    rejectedColoured++
                    continue
                }
                val peakScore = ((peak - config.saturatedLuma) / (255f - config.saturatedLuma)).coerceIn(0f, 1f)
                val contrastScore = ((peak - mean) / 255f).coerceIn(0f, 1f)
                val sizeScore = 1f - (area.toFloat() / maxArea).coerceIn(0f, 1f)
                spots.add(
                    IrSpot(
                        x = (sumX.toFloat() / area + 0.5f) / w,
                        y = (sumY.toFloat() / area + 0.5f) / h,
                        radius = max(boxW, boxH) / 2f / w,
                        areaPx = area,
                        peakLuma = peak,
                        tint = tint,
                        score = 0.4f * peakScore + 0.4f * contrastScore + 0.2f * sizeScore
                    )
                )
            }
        }

        val best = spots.sortedByDescending { it.score }.take(config.maxSpots)
        return IrFrameResult(mean, dark, false, best, rejectedShape, rejectedColoured)
    }

    companion object {
        /**
         * Classify mean chroma (Cb = [u], Cr = [v], 0..255, 128 = grey).
         *
         * Near-infrared reaches all colour channels of the sensor, most strongly red and
         * blue, so IR LEDs render white (when saturated) or pink to violet. Visible
         * indicator LEDs keep a strong hue: red/amber/green have low Cb, blue/cyan low Cr.
         */
        fun classifyTint(u: Int, v: Int): IrTint {
            val du = u - 128
            val dv = v - 128
            if (abs(du) <= 14 && abs(dv) <= 14) return IrTint.NEUTRAL
            if (dv >= 8 && du >= -10) return IrTint.VIOLET
            if (du > 14 && dv >= 0) return IrTint.VIOLET
            return IrTint.COLOURED
        }
    }
}

/**
 * Keeps only spots that persist over several frames, which removes one-frame sensor noise
 * and specular flicker. Positions are matched loosely so a slow sweep still tracks.
 */
class IrSpotTracker(
    private val minHits: Int = 3,
    private val maxMisses: Int = 2,
    private val matchDistance: Float = 0.1f
) {
    private class Track(var spot: IrSpot, var hits: Int, var misses: Int)

    private val tracks = ArrayList<Track>()

    fun reset() = tracks.clear()

    /** Feed the spots of the next frame; returns the spots seen in at least [minHits] frames. */
    fun update(spots: List<IrSpot>): List<IrSpot> {
        val matched = BooleanArray(tracks.size)
        val fresh = ArrayList<Track>()
        for (spot in spots) {
            var bestIndex = -1
            var bestDistance = matchDistance
            for (i in tracks.indices) {
                if (matched[i]) continue
                val d = hypot(tracks[i].spot.x - spot.x, tracks[i].spot.y - spot.y)
                if (d <= bestDistance) {
                    bestDistance = d
                    bestIndex = i
                }
            }
            if (bestIndex >= 0) {
                matched[bestIndex] = true
                val track = tracks[bestIndex]
                track.spot = spot
                track.hits = min(track.hits + 1, minHits + maxMisses)
                track.misses = 0
            } else {
                fresh.add(Track(spot, 1, 0))
            }
        }
        for (i in tracks.indices.reversed()) {
            if (matched[i]) continue
            val track = tracks[i]
            track.misses++
            if (track.misses > maxMisses) tracks.removeAt(i)
        }
        tracks.addAll(fresh)
        return tracks.filter { it.hits >= minHits }.map { it.spot }
    }
}

/** Geometry and colour conversion for showing analysed frames upright. */
object IrFrameGeometry {

    /**
     * Clockwise rotation (0/90/180/270) that turns a sensor frame upright for the current
     * display rotation. Front cameras rotate the other way round.
     */
    fun uprightRotation(sensorOrientation: Int, displayRotationDegrees: Int, frontFacing: Boolean): Int {
        val raw = if (frontFacing) sensorOrientation + displayRotationDegrees
        else sensorOrientation - displayRotationDegrees
        return ((raw % 360) + 360) % 360 / 90 * 90
    }

    /** Map a normalised frame point through a clockwise [rotation] and optional mirror. */
    fun mapPoint(x: Float, y: Float, rotation: Int, mirror: Boolean): Pair<Float, Float> {
        val (rx, ry) = when (rotation) {
            90 -> (1f - y) to x
            180 -> (1f - x) to (1f - y)
            270 -> y to (1f - x)
            else -> x to y
        }
        return (if (mirror) 1f - rx else rx) to ry
    }

    fun mapSpot(spot: IrSpot, rotation: Int, mirror: Boolean, frameWidth: Int, frameHeight: Int): IrSpot {
        val (x, y) = mapPoint(spot.x, spot.y, rotation, mirror)
        // Radius is normalised by width; after a quarter turn the output width is the frame height.
        val radius = if (rotation == 90 || rotation == 270) spot.radius * frameWidth / frameHeight else spot.radius
        return spot.copy(x = x, y = y, radius = radius)
    }

    fun outputWidth(frame: YuvFrame, rotation: Int): Int =
        if (rotation == 90 || rotation == 270) frame.height else frame.width

    fun outputHeight(frame: YuvFrame, rotation: Int): Int =
        if (rotation == 90 || rotation == 270) frame.width else frame.height

    /**
     * Convert [frame] to ARGB (BT.601 full range) into [out], rotated clockwise by
     * [rotation] and optionally mirrored. [out] must hold width x height ints.
     */
    fun toArgb(frame: YuvFrame, rotation: Int, mirror: Boolean, out: IntArray) {
        val w = frame.width
        val h = frame.height
        val outW = outputWidth(frame, rotation)
        for (row in 0 until h) {
            val yBase = row * frame.yRowStride
            val cBase = (row / 2) * frame.uvRowStride
            for (col in 0 until w) {
                val luma = frame.y[yBase + col].toInt() and 0xFF
                val c = cBase + (col / 2) * frame.uvPixelStride
                var cb = 0
                var cr = 0
                if (c < frame.u.size && c < frame.v.size) {
                    cb = (frame.u[c].toInt() and 0xFF) - 128
                    cr = (frame.v[c].toInt() and 0xFF) - 128
                }
                val r = (luma + ((1436 * cr) shr 10)).coerceIn(0, 255)
                val g = (luma - ((352 * cb + 731 * cr) shr 10)).coerceIn(0, 255)
                val b = (luma + ((1815 * cb) shr 10)).coerceIn(0, 255)
                var dx: Int
                val dy: Int
                when (rotation) {
                    90 -> { dx = h - 1 - row; dy = col }
                    180 -> { dx = w - 1 - col; dy = h - 1 - row }
                    270 -> { dx = row; dy = w - 1 - col }
                    else -> { dx = col; dy = row }
                }
                if (mirror) dx = outW - 1 - dx
                out[dy * outW + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }
}
