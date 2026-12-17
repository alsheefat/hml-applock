package com.hmlai.applock

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.FaceDetector
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 100% offline, zero-dependency front-camera Face & Eye biometric engine.
 * Designed to run smoothly on Nokia 3.4 (Snapdragon 460) using downscaled
 * Y-plane frames and Android's native FaceDetector + eye-region contrast &
 * live blink/micro-motion liveness check.
 */
class OfflineFaceEyeEngine(
    private val context: Context,
    private val textureView: TextureView,
    private val eyeMode: Boolean,
    private val isEnrollment: Boolean,
    private val onProgress: (String) -> Unit,
    private val onSuccess: (FloatArray) -> Unit,
    private val onError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    @Volatile private var stopped = false
    @Volatile private var processingFrame = false
    private var sensorOrientation = 270
    private var lastAnalyzedAt = 0L

    private val enrolledSamples = mutableListOf<FloatArray>()
    private var prevEyeSlitMean = -1f
    private var eyeMotionConfirmed = false
    private var consecutiveMatchCount = 0

    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onError("Camera permission required")
            return
        }
        stopped = false
        val thread = HandlerThread("HmlFaceEye").also { it.start() }
        bgThread = thread
        bgHandler = Handler(thread.looper)

        if (textureView.isAvailable) {
            openFrontCamera(textureView.surfaceTexture)
        } else {
            textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    if (!stopped) openFrontCamera(surface)
                }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
    }

    fun stop() {
        stopped = true
        try { captureSession?.close() } catch (_: Exception) {}
        captureSession = null
        try { cameraDevice?.close() } catch (_: Exception) {}
        cameraDevice = null
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try { bgThread?.quitSafely() } catch (_: Exception) {}
        bgThread = null
        bgHandler = null
    }

    private fun openFrontCamera(previewTexture: SurfaceTexture?) {
        if (previewTexture == null || stopped) return
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_FRONT
        } ?: cm.cameraIdList.firstOrNull()

        if (camId == null) {
            mainHandler.post { onError("No front camera found") }
            return
        }

        val chars = cm.getCameraCharacteristics(camId)
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270

        val reader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            val now = System.currentTimeMillis()
            if (stopped || processingFrame || now - lastAnalyzedAt < 180L) {
                img.close()
                return@setOnImageAvailableListener
            }
            lastAnalyzedAt = now
            processingFrame = true
            try {
                analyzeImage(img)
            } finally {
                img.close()
                processingFrame = false
            }
        }, bgHandler)

        try {
            @Suppress("MissingPermission")
            cm.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (stopped) {
                        camera.close()
                        return
                    }
                    cameraDevice = camera
                    previewTexture.setDefaultBufferSize(640, 480)
                    val previewSurface = Surface(previewTexture)
                    val readerSurface = reader.surface
                    try {
                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(previewSurface)
                            addTarget(readerSurface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        }
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(
                            listOf(previewSurface, readerSurface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    if (stopped) return
                                    captureSession = session
                                    try {
                                        session.setRepeatingRequest(req.build(), null, bgHandler)
                                        mainHandler.post {
                                            onProgress(
                                                if (eyeMode) "Look directly at the camera & blink gently"
                                                else "Center your face in the frame"
                                            )
                                        }
                                    } catch (_: Exception) {}
                                }
                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    mainHandler.post { onError("Camera preview failed") }
                                }
                            },
                            bgHandler
                        )
                    } catch (e: Exception) {
                        mainHandler.post { onError("Camera error: ${e.message}") }
                    }
                }
                override fun onDisconnected(camera: CameraDevice) { camera.close() }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    mainHandler.post { onError("Camera unavailable ($error)") }
                }
            }, bgHandler)
        } catch (e: Exception) {
            mainHandler.post { onError("Couldn't open front camera: ${e.message}") }
        }
    }

    private fun analyzeImage(image: Image) {
        val rawRgb = yPlaneToRotatedRgb565(image, sensorOrientation) ?: return
        try {
            // FaceDetector requires even width
            val evenW = if (rawRgb.width % 2 == 0) rawRgb.width else rawRgb.width - 1
            val workBmp = if (evenW != rawRgb.width) {
                Bitmap.createBitmap(rawRgb, 0, 0, evenW, rawRgb.height)
            } else rawRgb

            val faces = arrayOfNulls<FaceDetector.Face>(1)
            val detector = FaceDetector(workBmp.width, workBmp.height, 1)
            val found = detector.findFaces(workBmp, faces)
            val face = if (found > 0) faces[0] else null

            if (face == null || face.confidence() < 0.38f) {
                consecutiveMatchCount = 0
                if (workBmp !== rawRgb) workBmp.recycle()
                return
            }

            val mid = PointF()
            face.getMidPoint(mid)
            val eyeDist = face.eyesDistance()
            if (eyeDist < 16f) {
                if (workBmp !== rawRgb) workBmp.recycle()
                return
            }

            val template = if (eyeMode) {
                extractEyeTemplateAndTrackLiveness(workBmp, mid, eyeDist)
            } else {
                extractFaceTemplate(workBmp, mid, eyeDist)
            }
            if (workBmp !== rawRgb) workBmp.recycle()
            if (template == null) return

            if (isEnrollment) {
                enrolledSamples.add(template)
                val count = enrolledSamples.size
                mainHandler.post {
                    onProgress("Captured sample $count/3… hold steady")
                }
                if (count >= 3) {
                    val avg = averageAndNormalize(enrolledSamples)
                    stopped = true
                    mainHandler.post { onSuccess(avg) }
                }
            } else {
                val targetMethod = if (eyeMode) LockMethod.EYE else LockMethod.FACE
                val stored = LockVault.getFloatTemplate(context, targetMethod) ?: return
                val sim = cosineSimilarity(template, stored)
                val threshold = if (eyeMode) 0.87f else 0.86f
                if (sim >= threshold && (!eyeMode || eyeMotionConfirmed)) {
                    consecutiveMatchCount++
                    if (consecutiveMatchCount >= 2) {
                        stopped = true
                        mainHandler.post { onSuccess(template) }
                    } else {
                        mainHandler.post { onProgress("Verifying match…") }
                    }
                } else if (eyeMode && sim >= threshold && !eyeMotionConfirmed) {
                    mainHandler.post { onProgress("Eye pattern matched — blink once to unlock") }
                } else {
                    consecutiveMatchCount = 0
                }
            }
        } finally {
            rawRgb.recycle()
        }
    }

    /** Extracts a 16x16 mean-zero L2-normalized grayscale patch centered on the face. */
    private fun extractFaceTemplate(bmp: Bitmap, mid: PointF, eyeDist: Float): FloatArray? {
        val halfW = (eyeDist * 1.15f).toInt().coerceAtLeast(16)
        val top = (mid.y - eyeDist * 0.65f).toInt().coerceIn(0, bmp.height - 8)
        val bottom = (mid.y + eyeDist * 1.55f).toInt().coerceIn(top + 8, bmp.height)
        val left = (mid.x - halfW).toInt().coerceIn(0, bmp.width - 8)
        val right = (mid.x + halfW).toInt().coerceIn(left + 8, bmp.width)
        val w = right - left
        val h = bottom - top
        if (w < 20 || h < 20) return null

        val crop = Bitmap.createBitmap(bmp, left, top, w, h)
        val small = Bitmap.createScaledBitmap(crop, 16, 16, true)
        crop.recycle()
        val vec = bitmapToNormalizedGray(small, 16, 16)
        small.recycle()
        return vec
    }

    /** Extracts left+right eye patches (16x8 each -> 256 floats) and detects blink/micro-motion. */
    private fun extractEyeTemplateAndTrackLiveness(bmp: Bitmap, mid: PointF, eyeDist: Float): FloatArray? {
        val boxW = (eyeDist * 0.55f).toInt().coerceAtLeast(12)
        val boxH = (eyeDist * 0.34f).toInt().coerceAtLeast(8)
        val leftCx = mid.x - eyeDist * 0.5f
        val rightCx = mid.x + eyeDist * 0.5f
        val cy = mid.y

        val lPatch = sampleEyePatch(bmp, leftCx, cy, boxW, boxH) ?: return null
        val rPatch = sampleEyePatch(bmp, rightCx, cy, boxW, boxH) ?: return null

        // Track central eye-slit mean luminance delta across frames for blink/live eye motion.
        val combinedRaw = FloatArray(lPatch.size + rPatch.size)
        System.arraycopy(lPatch, 0, combinedRaw, 0, lPatch.size)
        System.arraycopy(rPatch, 0, combinedRaw, lPatch.size, rPatch.size)

        val slitMean = combinedRaw.average().toFloat()
        if (prevEyeSlitMean >= 0f && abs(slitMean - prevEyeSlitMean) >= 3.2f) {
            eyeMotionConfirmed = true
        }
        prevEyeSlitMean = slitMean

        // Mean-zero + L2 normalize
        val mean = combinedRaw.average().toFloat()
        var normSq = 0f
        for (i in combinedRaw.indices) {
            combinedRaw[i] -= mean
            normSq += combinedRaw[i] * combinedRaw[i]
        }
        val norm = sqrt(normSq).coerceAtLeast(1e-5f)
        for (i in combinedRaw.indices) combinedRaw[i] /= norm
        return combinedRaw
    }

    private fun sampleEyePatch(bmp: Bitmap, cx: Float, cy: Float, boxW: Int, boxH: Int): FloatArray? {
        val left = (cx - boxW / 2f).toInt().coerceIn(0, bmp.width - 6)
        val top = (cy - boxH / 2f).toInt().coerceIn(0, bmp.height - 6)
        val w = boxW.coerceAtMost(bmp.width - left)
        val h = boxH.coerceAtMost(bmp.height - top)
        if (w < 8 || h < 6) return null
        val crop = Bitmap.createBitmap(bmp, left, top, w, h)
        val small = Bitmap.createScaledBitmap(crop, 16, 8, true)
        crop.recycle()
        val out = FloatArray(16 * 8)
        var idx = 0
        for (y in 0 until 8) {
            for (x in 0 until 16) {
                val p = small.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                out[idx++] = 0.299f * r + 0.587f * g + 0.114f * b
            }
        }
        small.recycle()
        return out
    }

    private fun bitmapToNormalizedGray(bmp: Bitmap, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        var sum = 0f
        var idx = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = bmp.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val gray = 0.299f * r + 0.587f * g + 0.114f * b
                out[idx++] = gray
                sum += gray
            }
        }
        val mean = sum / out.size
        var normSq = 0f
        for (i in out.indices) {
            out[i] -= mean
            normSq += out[i] * out[i]
        }
        val norm = sqrt(normSq).coerceAtLeast(1e-5f)
        for (i in out.indices) out[i] /= norm
        return out
    }

    private fun averageAndNormalize(samples: List<FloatArray>): FloatArray {
        val dim = samples[0].size
        val out = FloatArray(dim)
        for (s in samples) {
            for (i in 0 until dim) out[i] += s[i]
        }
        var normSq = 0f
        for (i in 0 until dim) {
            out[i] /= samples.size
            normSq += out[i] * out[i]
        }
        val norm = sqrt(normSq).coerceAtLeast(1e-5f)
        for (i in 0 until dim) out[i] /= norm
        return out
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom > 1e-6f) dot / denom else 0f
    }

    private fun yPlaneToRotatedRgb565(image: Image, rotationDeg: Int): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val w = image.width
        val h = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val buf = plane.buffer
        val pixels = IntArray(w * h)
        val row = ByteArray(rowStride)
        buf.rewind()
        for (y in 0 until h) {
            val remaining = buf.remaining()
            if (remaining <= 0) break
            val toRead = minOf(rowStride, remaining)
            buf.get(row, 0, toRead)
            val offset = y * w
            for (x in 0 until w) {
                val idx = x * pixelStride
                val yVal = if (idx < toRead) (row[idx].toInt() and 0xFF) else 0
                pixels[offset + x] = (0xFF shl 24) or (yVal shl 16) or (yVal shl 8) or yVal
            }
        }
        val base = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.RGB_565)
        if (rotationDeg == 0) return base
        val matrix = Matrix().apply {
            postRotate(rotationDeg.toFloat())
            // Mirror front camera horizontally so left/right matches natural view
            postScale(-1f, 1f)
        }
        val rotated = Bitmap.createBitmap(base, 0, 0, w, h, matrix, false)
        base.recycle()
        return rotated
    }
}
