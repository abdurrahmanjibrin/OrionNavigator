package com.orion.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import android.widget.ImageView
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.orion.app.ml.YoloDetectorHelper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Manager class for CameraX functionality
 * Handles camera initialization, preview, front/back switching, and image analysis
 * Uses aspect ratio instead of fixed resolution for responsive display on all devices
 */
class CameraManager(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewView: PreviewView,
    initialLensFacing: Int = CameraSelector.LENS_FACING_BACK
) {
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageAnalyzer: ImageAnalysis? = null
    private var cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var currentLensFacing: Int = initialLensFacing
    private var lastOnAnalyze: ((ImageProxy) -> Unit)? = null

    fun isFrontCamera(): Boolean = currentLensFacing == CameraSelector.LENS_FACING_FRONT

    /**
     * Start the camera with preview and optional image analysis
     */
    fun startCamera(
        onAnalyze: ((androidx.camera.core.ImageProxy) -> Unit)? = null,
        onStarted: ((isFront: Boolean) -> Unit)? = null,
        onError: (Exception) -> Unit
    ) {
        lastOnAnalyze = onAnalyze
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)

        cameraProviderFuture.addListener({
            try {
                val provider = cameraProviderFuture.get()
                cameraProvider = provider

                val preferredSelector = CameraSelector.Builder()
                    .requireLensFacing(currentLensFacing)
                    .build()
                if (!provider.hasCamera(preferredSelector)) {
                    val fallbackLens = oppositeLens(currentLensFacing)
                    val fallbackSelector = CameraSelector.Builder()
                        .requireLensFacing(fallbackLens)
                        .build()
                    if (provider.hasCamera(fallbackSelector)) {
                        currentLensFacing = fallbackLens
                    }
                }

                bindCameraUseCases(onAnalyze)
                onStarted?.invoke(isFrontCamera())
                Log.d(TAG, "Camera started successfully (front=${isFrontCamera()})")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start camera", e)
                onError(e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /**
     * Toggle or explicitly select front/back camera while notifying callers whether
     * a switch occurred or the requested lens was already active.
     */
    fun requestSwitch(
        targetFront: Boolean?,
        onAlreadyActive: (isFront: Boolean) -> Unit,
        onSwitched: (isFront: Boolean) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val currentFront = isFrontCamera()
        if (targetFront != null && targetFront == currentFront) {
            onAlreadyActive(currentFront)
            return
        }
        if (targetFront == null) {
            switchCamera(onSwitched, onError)
        } else {
            setFrontCamera(targetFront, onSwitched, onError)
        }
    }

    /**
     * Toggle between back and front camera lenses.
     */
    fun switchCamera(
        onSwitched: ((isFront: Boolean) -> Unit)? = null,
        onError: ((Exception) -> Unit)? = null
    ) {
        setLensFacing(oppositeLens(currentLensFacing), onSwitched, onError)
    }

    /**
     * Explicitly switch to front or back camera lens.
     */
    fun setFrontCamera(
        useFront: Boolean,
        onSwitched: ((isFront: Boolean) -> Unit)? = null,
        onError: ((Exception) -> Unit)? = null
    ) {
        val targetLens = if (useFront) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        setLensFacing(targetLens, onSwitched, onError)
    }

    private fun setLensFacing(
        targetLens: Int,
        onSwitched: ((isFront: Boolean) -> Unit)? = null,
        onError: ((Exception) -> Unit)? = null
    ) {
        val provider = cameraProvider
        if (provider == null) {
            onError?.invoke(IllegalStateException("Camera not initialized"))
            return
        }

        if (currentLensFacing == targetLens) {
            onSwitched?.invoke(isFrontCamera())
            return
        }

        val targetSelector = CameraSelector.Builder()
            .requireLensFacing(targetLens)
            .build()

        val hasTarget = try {
            provider.hasCamera(targetSelector)
        } catch (e: Exception) {
            false
        }

        if (!hasTarget) {
            onError?.invoke(IllegalStateException("Target camera lens is unavailable"))
            return
        }

        val previousLens = currentLensFacing
        currentLensFacing = targetLens
        try {
            bindCameraUseCases(lastOnAnalyze)
            Log.d(TAG, "Switched camera (front=${isFrontCamera()})")
            onSwitched?.invoke(isFrontCamera())
        } catch (e: Exception) {
            Log.e(TAG, "Failed to switch camera, restoring previous lens", e)
            currentLensFacing = previousLens
            try {
                bindCameraUseCases(lastOnAnalyze)
            } catch (_: Exception) {
            }
            onError?.invoke(e)
        }
    }

    private fun oppositeLens(lensFacing: Int): Int {
        return if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
            CameraSelector.LENS_FACING_BACK
        } else {
            CameraSelector.LENS_FACING_FRONT
        }
    }

    /**
     * Determine the best aspect ratio based on device screen dimensions.
     * Most modern phones are 16:9 or taller, so RATIO_16_9 gives the widest FOV.
     */
    @Suppress("DEPRECATION")
    private fun getScreenAspectRatio(): Int {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        val size = android.graphics.Point()
        wm.defaultDisplay.getRealSize(size)
        val width = size.x
        val height = size.y
        val ratio = maxOf(width, height).toFloat() / minOf(width, height).toFloat()
        Log.d(TAG, "Screen size: ${width}x${height}, ratio: $ratio")
        return if (ratio > 1.5f) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
    }

    private fun bindCameraUseCases(onAnalyze: ((androidx.camera.core.ImageProxy) -> Unit)?) {
        val cameraProvider = cameraProvider ?: throw IllegalStateException("Camera not initialized")

        // Unbind all use cases before rebinding
        cameraProvider.unbindAll()

        val aspectRatio = getScreenAspectRatio()
        Log.d(TAG, "Using aspect ratio: ${if (aspectRatio == AspectRatio.RATIO_16_9) "16:9" else "4:3"}")

        // Preview use case - matches screen aspect ratio for natural display
        val preview = Preview.Builder()
            .setTargetAspectRatio(aspectRatio)
            .build()
            .also { previewUseCase ->
                previewUseCase.setSurfaceProvider(previewView.surfaceProvider)
            }

        // Image analysis use case (for object detection)
        imageAnalyzer = ImageAnalysis.Builder()
            .setTargetAspectRatio(aspectRatio)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
            .also { analysis ->
                onAnalyze?.let { analyzer ->
                    analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                        analyzer(imageProxy)
                    }
                }
            }

        // Select active camera lens (front or back)
        val cameraSelector = CameraSelector.Builder()
            .requireLensFacing(currentLensFacing)
            .build()

        try {
            // Bind use cases to lifecycle
            if (onAnalyze != null && imageAnalyzer != null) {
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    preview,
                    imageAnalyzer!!
                )
            } else {
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    preview
                )
            }
            Log.d(TAG, "Camera use cases bound")
        } catch (e: Exception) {
            Log.e(TAG, "Use case binding failed", e)
            throw e
        }
    }

    /**
     * Stop the camera and release resources
     */
    fun stopCamera() {
        cameraProvider?.unbindAll()
        Log.d(TAG, "Camera stopped")
    }

    /**
     * Shutdown the camera executor
     */
    fun shutdown() {
        stopCamera()
        cameraExecutor.shutdown()
        Log.d(TAG, "Camera manager shutdown")
    }

    companion object {
        private const val TAG = "CameraManager"

        /**
         * Parses voice command text into an explicit front (true) or back (false) lens
         * request, or null for a toggle command.
         */
        fun parseRequestedFrontCamera(spokenText: String): Boolean? {
            val lower = spokenText.lowercase()
            return when {
                lower.contains("depan") || lower.contains("front") || lower.contains("selfie") -> true
                lower.contains("belakang") || lower.contains("back") || lower.contains("rear") -> false
                else -> null
            }
        }

        /**
         * Draw scaled YOLO bounding boxes over [overlay], mirroring X coordinates when the
         * front camera preview is mirrored so boxes stay aligned with PreviewView.
         */
        fun drawDetectionOverlay(
            overlay: ImageView,
            detections: List<YoloDetectorHelper.DetectionResult>,
            imageWidth: Int,
            imageHeight: Int,
            mirrorHorizontally: Boolean,
            boxPaint: Paint,
            labelBgPaint: Paint,
            textPaint: Paint,
            boxColors: List<Int>
        ) {
            val viewWidth = overlay.width
            val viewHeight = overlay.height
            if (viewWidth <= 0 || viewHeight <= 0 || imageWidth <= 0 || imageHeight <= 0) return

            val bitmap = Bitmap.createBitmap(viewWidth, viewHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)

            val scale = maxOf(
                viewWidth.toFloat() / imageWidth,
                viewHeight.toFloat() / imageHeight
            )
            val scaledW = imageWidth * scale
            val scaledH = imageHeight * scale
            val offsetX = (viewWidth - scaledW) / 2f
            val offsetY = (viewHeight - scaledH) / 2f

            for ((index, detection) in detections.withIndex()) {
                val color = boxColors[index % boxColors.size]
                boxPaint.color = color
                labelBgPaint.color = color

                val bb = detection.boundingBox
                val rawLeft = bb.left * scale + offsetX
                val rawRight = bb.right * scale + offsetX
                val mappedLeft = if (mirrorHorizontally) viewWidth - rawRight else rawLeft
                val mappedRight = if (mirrorHorizontally) viewWidth - rawLeft else rawRight

                val rect = RectF(
                    mappedLeft.coerceIn(0f, viewWidth.toFloat()),
                    (bb.top * scale + offsetY).coerceIn(0f, viewHeight.toFloat()),
                    mappedRight.coerceIn(0f, viewWidth.toFloat()),
                    (bb.bottom * scale + offsetY).coerceIn(0f, viewHeight.toFloat())
                )

                if (rect.width() < 2f || rect.height() < 2f) continue

                canvas.drawRoundRect(rect, 8f, 8f, boxPaint)

                val confidencePercent = (detection.confidence * 100).toInt()
                val labelText = "${detection.label} $confidencePercent%"
                val textWidth = textPaint.measureText(labelText)
                val textHeight = textPaint.textSize

                val labelLeft = rect.left
                val labelTop = (rect.top - textHeight - 12f).coerceAtLeast(0f)
                val labelRight = (labelLeft + textWidth + 16f).coerceAtMost(viewWidth.toFloat())
                val labelBottom = labelTop + textHeight + 12f

                canvas.drawRoundRect(labelLeft, labelTop, labelRight, labelBottom, 6f, 6f, labelBgPaint)
                canvas.drawText(labelText, labelLeft + 8f, labelBottom - 6f, textPaint)
            }

            overlay.setImageBitmap(bitmap)
        }

        fun imageProxyToBitmap(imageProxy: ImageProxy): Bitmap? {
            if (imageProxy.planes.isEmpty()) return null
            val plane = imageProxy.planes[0]
            val buffer = plane.buffer
            buffer.rewind()

            val width = imageProxy.width
            val height = imageProxy.height
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride

            val rawBitmap = if (rowStride == width * pixelStride) {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                    copyPixelsFromBuffer(buffer)
                }
            } else {
                val paddedWidth = rowStride / pixelStride
                val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888).apply {
                    copyPixelsFromBuffer(buffer)
                }
                Bitmap.createBitmap(padded, 0, 0, width, height).also {
                    padded.recycle()
                }
            }

            val rotationDegrees = imageProxy.imageInfo.rotationDegrees
            return if (rotationDegrees != 0) {
                val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true).also {
                    rawBitmap.recycle()
                }
            } else {
                rawBitmap
            }
        }
    }
}
