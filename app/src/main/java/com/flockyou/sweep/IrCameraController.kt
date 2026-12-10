package com.flockyou.sweep

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.core.content.ContextCompat
import kotlin.math.abs

/** One analysed frame, already rotated upright for display. */
class IrCameraFrame(
    /** In-memory preview image. Reused every other frame; never written anywhere. */
    val bitmap: Bitmap,
    val result: IrFrameResult,
    /** Persistent spots in the coordinates of [bitmap] (normalised 0..1). */
    val spots: List<IrSpot>,
    val sequence: Long
)

/**
 * Camera2 capture for the IR spotter (the project has no CameraX dependency).
 *
 * The only output is a low-resolution YUV [ImageReader]: frames are analysed by
 * [IrFrameAnalyzer] and converted to an in-memory bitmap for the on-screen preview. Nothing
 * is recorded, saved or sent; there is no JPEG/video surface at all.
 */
class IrCameraController(
    private val context: Context,
    private val onFrame: (IrCameraFrame) -> Unit,
    private val onError: (String) -> Unit
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null

    private val analyzer = IrFrameAnalyzer()
    private val tracker = IrSpotTracker()

    private var sensorOrientation = 0
    private var frontFacing = false
    private var torchRequested = false
    private var flashAvailable = false
    private var lastFrameMs = 0L
    private var sequence = 0L

    private var yBuf = ByteArray(0)
    private var uBuf = ByteArray(0)
    private var vBuf = ByteArray(0)
    private var argb = IntArray(0)
    private val bitmaps = arrayOfNulls<Bitmap>(2)

    /** Display rotation in degrees (0/90/180/270); set by the UI. */
    @Volatile
    var displayRotationDegrees: Int = 0

    /** Generation counter: callbacks from a camera that was since stopped are ignored. */
    @Volatile
    private var generation = 0

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun findCamera(front: Boolean): String? {
        val manager = cameraManager ?: return null
        val wanted = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        return try {
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == wanted
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to list cameras", e)
            null
        }
    }

    fun hasFrontCamera(): Boolean = findCamera(front = true) != null
    fun hasBackCamera(): Boolean = findCamera(front = false) != null
    fun hasAnyCamera(): Boolean = hasFrontCamera() || hasBackCamera()

    /** True when the back camera has a flash unit that can be used as a torch. */
    fun backCameraHasFlash(): Boolean {
        val id = findCamera(front = false) ?: return false
        return try {
            cameraManager?.getCameraCharacteristics(id)
                ?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Open the front (preferred for IR) or back camera and start analysing frames.
     * Any camera already running is closed first.
     */
    @Synchronized
    fun start(useFront: Boolean, torch: Boolean) {
        stop()
        val manager = cameraManager
        if (manager == null) {
            onError("No camera service on this device")
            return
        }
        if (!hasPermission()) {
            onError("Camera permission not granted")
            return
        }
        val id = findCamera(useFront) ?: findCamera(!useFront)
        if (id == null) {
            onError("This device has no usable camera")
            return
        }
        val myGeneration = ++generation
        try {
            val characteristics = manager.getCameraCharacteristics(id)
            frontFacing = characteristics.get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_FRONT
            sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            flashAvailable = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            torchRequested = torch && !frontFacing
            val sizes = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.YUV_420_888)
            val size = chooseSize(sizes)
            if (size == null) {
                onError("Camera does not offer a usable preview format")
                return
            }

            val newThread = HandlerThread("IrSpotterCamera").also { it.start() }
            val newHandler = Handler(newThread.looper)
            thread = newThread
            handler = newHandler
            tracker.reset()
            lastFrameMs = 0L

            val newReader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
            newReader.setOnImageAvailableListener({ r ->
                val image = try {
                    r.acquireLatestImage()
                } catch (e: Exception) {
                    null
                } ?: return@setOnImageAvailableListener
                try {
                    if (generation == myGeneration) processImage(image)
                } catch (e: Exception) {
                    Log.w(TAG, "Frame analysis failed", e)
                } finally {
                    image.close()
                }
            }, newHandler)
            reader = newReader

            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (generation != myGeneration) {
                        camera.close()
                        return
                    }
                    device = camera
                    createSession(camera, newReader, newHandler, myGeneration)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (generation == myGeneration) {
                        device = null
                        this@IrCameraController.onError("Camera disconnected (in use by another app?)")
                    }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (generation == myGeneration) {
                        device = null
                        this@IrCameraController.onError("Camera error $error")
                    }
                }
            }, newHandler)
        } catch (e: SecurityException) {
            onError("Camera permission not granted")
            stop()
        } catch (e: CameraAccessException) {
            onError("Camera unavailable: ${e.message ?: "access error"}")
            stop()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to start camera", e)
            onError("Unable to start camera")
            stop()
        }
    }

    @Suppress("DEPRECATION") // SessionConfiguration needs API 28; minSdk is 26.
    private fun createSession(camera: CameraDevice, target: ImageReader, handler: Handler, myGeneration: Int) {
        try {
            camera.createCaptureSession(listOf(target.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (generation != myGeneration) return
                    session = configured
                    try {
                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(target.surface)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            if (torchRequested && flashAvailable) {
                                set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                            }
                        }
                        configured.setRepeatingRequest(request.build(), null, handler)
                    } catch (e: Exception) {
                        Log.w(TAG, "Unable to start preview", e)
                        onError("Unable to start camera preview")
                    }
                }

                override fun onConfigureFailed(failed: CameraCaptureSession) {
                    if (generation == myGeneration) onError("Camera configuration failed")
                }
            }, handler)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to create capture session", e)
            onError("Unable to start camera preview")
        }
    }

    /** Close the camera and release every buffer. Safe to call repeatedly. */
    @Synchronized
    fun stop() {
        generation++
        try { session?.close() } catch (e: Exception) { Log.w(TAG, "session close", e) }
        session = null
        try { device?.close() } catch (e: Exception) { Log.w(TAG, "device close", e) }
        device = null
        val oldReader = reader
        val oldThread = thread
        reader = null
        thread = null
        handler = null
        if (oldThread != null) {
            // Close the reader on its own thread so it cannot race a frame being processed.
            Handler(oldThread.looper).post {
                try { oldReader?.close() } catch (e: Exception) { Log.w(TAG, "reader close", e) }
                oldThread.quitSafely()
            }
        } else {
            try { oldReader?.close() } catch (e: Exception) { Log.w(TAG, "reader close", e) }
        }
    }

    private fun processImage(image: Image) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrameMs < MIN_FRAME_INTERVAL_MS) return
        lastFrameMs = now

        val planes = image.planes
        if (planes.size < 3) return
        yBuf = copyPlane(planes[0], yBuf)
        uBuf = copyPlane(planes[1], uBuf)
        vBuf = copyPlane(planes[2], vBuf)
        val frame = YuvFrame(
            width = image.width,
            height = image.height,
            y = yBuf,
            yRowStride = planes[0].rowStride,
            u = uBuf,
            v = vBuf,
            uvRowStride = planes[1].rowStride,
            uvPixelStride = planes[1].pixelStride
        )
        // The last row of a plane may be shorter than rowStride; skip frames we cannot index.
        if (yBuf.size < (frame.height - 1) * frame.yRowStride + frame.width) return

        val result = analyzer.analyze(frame)
        val rotation = IrFrameGeometry.uprightRotation(sensorOrientation, displayRotationDegrees, frontFacing)
        val mirror = frontFacing
        val persistent = tracker.update(result.spots)
            .map { IrFrameGeometry.mapSpot(it, rotation, mirror, frame.width, frame.height) }

        val outW = IrFrameGeometry.outputWidth(frame, rotation)
        val outH = IrFrameGeometry.outputHeight(frame, rotation)
        if (argb.size != outW * outH) argb = IntArray(outW * outH)
        IrFrameGeometry.toArgb(frame, rotation, mirror, argb)

        val slot = (sequence % 2).toInt()
        var bitmap = bitmaps[slot]
        if (bitmap == null || bitmap.width != outW || bitmap.height != outH) {
            bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            bitmaps[slot] = bitmap
        }
        bitmap.setPixels(argb, 0, outW, 0, 0, outW, outH)
        onFrame(IrCameraFrame(bitmap, result, persistent, sequence++))
    }

    private fun copyPlane(plane: Image.Plane, reuse: ByteArray): ByteArray {
        val buffer = plane.buffer
        val size = buffer.remaining()
        val out = if (reuse.size == size) reuse else ByteArray(size)
        buffer.get(out, 0, size)
        return out
    }

    companion object {
        private const val TAG = "IrCameraController"
        private const val MIN_FRAME_INTERVAL_MS = 80L
        private const val TARGET_WIDTH = 640
        private const val TARGET_HEIGHT = 480

        /** Smallest-cost size near 640x480: enough to resolve an LED, cheap to analyse. */
        internal fun chooseSize(sizes: Array<Size>?): Size? {
            if (sizes.isNullOrEmpty()) return null
            val target = TARGET_WIDTH * TARGET_HEIGHT
            return sizes
                .filter { it.width >= 160 && it.height >= 120 }
                .minByOrNull { abs(it.width * it.height - target) }
                ?: sizes.minByOrNull { it.width * it.height }
        }
    }
}
