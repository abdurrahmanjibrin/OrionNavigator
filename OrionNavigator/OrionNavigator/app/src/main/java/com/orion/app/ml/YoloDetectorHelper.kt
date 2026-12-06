package com.orion.app.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.support.common.FileUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * YOLOv8 Object Detection Helper
 * Uses YOLOv8s Open Images V7 (601 classes) model for offline object detection
 *
 * Model Details:
 * - Input: 640x640 RGB image ([1, 640, 640, 3])
 * - Output: [1, 605, 8400] tensor
 *   - 605 = 4 (bbox coords) + 601 (Open Images V7 class scores)
 *   - 8400 = number of detection proposals
 */
class YoloDetectorHelper(
    private val context: Context,
    private val onDetectionResult: (List<DetectionResult>) -> Unit,
    private val onError: (Exception) -> Unit
) {
    private var interpreter: Interpreter? = null
    private var gpuDelegate: GpuDelegate? = null
    private var isProcessing = false
    // Flag volatile untuk mencegah use-after-free saat kamera thread memanggil detectObjects
    // setelah close() dipanggil dari main thread di onDestroy
    @Volatile private var isClosed = false
    private val interpreterLock = Any()

    // YOLOv8 Open Images V7 configuration
    private val inputSize = 640
    private val numClasses = Oiv7Labels.CLASSES.size
    private val numChannels = 4 + numClasses
    private val numProposals = 8400
    private val confidenceThreshold = 0.42f
    private val iouThreshold = 0.5f

    private val scaledBitmap: Bitmap = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
    private val scaledCanvas = Canvas(scaledBitmap)
    private val dstRect = Rect(0, 0, inputSize, inputSize)
    private val resizePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pixelBuffer = IntArray(inputSize * inputSize)
    private val inputBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(1 * inputSize * inputSize * 3 * 4)
        .order(ByteOrder.nativeOrder())

    private val outputByteBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(1 * numChannels * numProposals * 4)
        .order(ByteOrder.nativeOrder())
    private val outputFloatBuffer: FloatBuffer = outputByteBuffer.asFloatBuffer()
    private val outputFlat = FloatArray(numChannels * numProposals)

    // Reusable scratch buffers to keep 601-class scan GC-free and cache-friendly
    private val maxScoresBuffer = FloatArray(numProposals)
    private val maxClassIdsBuffer = IntArray(numProposals)

    init {
        setupInterpreter()
    }

    private fun setupInterpreter() {
        try {
            val model = FileUtil.loadMappedFile(context, MODEL_FILE)
            val compatList = CompatibilityList()
            if (compatList.isDelegateSupportedOnThisDevice) {
                try {
                    val delegateOptions = compatList.bestOptionsForThisDevice
                    val delegate = GpuDelegate(delegateOptions)
                    val gpuOptions = Interpreter.Options().apply {
                        addDelegate(delegate)
                    }
                    interpreter = Interpreter(model, gpuOptions)
                    gpuDelegate = delegate
                    Log.d(TAG, "YOLOv8s interpreter initialized with GPU delegate")
                    return
                } catch (gpuError: Exception) {
                    Log.w(TAG, "GPU delegate failed, falling back to CPU: ${gpuError.message}")
                    gpuDelegate?.close()
                    gpuDelegate = null
                }
            }

            val cpuOptions = Interpreter.Options().apply {
                setNumThreads(4)
            }
            interpreter = Interpreter(model, cpuOptions)
            Log.d(TAG, "YOLOv8s interpreter initialized with CPU (4 threads)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize YOLOv8 interpreter: ${e.message}", e)
            onError(e)
        }
    }

    /**
     * Detect objects in the given bitmap
     */
    fun detectObjects(bitmap: Bitmap) {
        // Guard: jika sudah di-close, skip silently — mencegah SIGSEGV di TFLite JNI
        if (isClosed) return
        if (isProcessing) return

        isProcessing = true

        try {
            Log.d(TAG, "Processing frame: ${bitmap.width}x${bitmap.height}")

            // Preprocess image
            preprocessImage(bitmap)

            // Run inference — dilindungi synchronized agar tidak tabrakan dengan close()
            val results: List<DetectionResult>
            synchronized(interpreterLock) {
                if (isClosed || interpreter == null) {
                    isProcessing = false
                    return
                }
                val startTime = System.currentTimeMillis()
                outputByteBuffer.rewind()
                interpreter!!.run(inputBuffer, outputByteBuffer)
                val inferenceTime = System.currentTimeMillis() - startTime
                Log.d(TAG, "Inference completed in ${inferenceTime}ms")

                outputFloatBuffer.rewind()
                outputFloatBuffer.get(outputFlat)

                // Postprocess results
                results = postprocessOutput(bitmap.width, bitmap.height)
            }

            Log.d(TAG, "Detected ${results.size} objects")
            onDetectionResult(results)
        } catch (e: Exception) {
            Log.e(TAG, "Detection failed: ${e.message}", e)
            onDetectionResult(emptyList())
        } finally {
            isProcessing = false
        }
    }

    /**
     * Preprocess image to YOLOv8 input format
     * Resize to 640x640 and convert to float32 normalized to [0, 1]
     */
    private fun preprocessImage(bitmap: Bitmap) {
        scaledCanvas.drawBitmap(bitmap, null, dstRect, resizePaint)
        scaledBitmap.getPixels(pixelBuffer, 0, inputSize, 0, 0, inputSize, inputSize)

        inputBuffer.rewind()
        for (i in pixelBuffer.indices) {
            val px = pixelBuffer[i]
            inputBuffer.putFloat(((px shr 16) and 0xFF) / 255.0f)
            inputBuffer.putFloat(((px shr 8) and 0xFF) / 255.0f)
            inputBuffer.putFloat((px and 0xFF) / 255.0f)
        }
        inputBuffer.rewind()
    }

    /**
     * Postprocess YOLOv8 Open Images V7 output
     * Apply class filter, confidence threshold, and NMS (Non-Maximum Suppression)
     */
    private fun postprocessOutput(originalWidth: Int, originalHeight: Int): List<DetectionResult> {
        val detections = mutableListOf<Detection>()
        val ignoredMask = Oiv7Labels.IGNORED_MASK

        maxScoresBuffer.fill(0f)
        maxClassIdsBuffer.fill(0)

        // Sequential inner loop over 8400 proposals per class for cache-friendly mobile CPU speed
        for (c in 0 until numClasses) {
            if (ignoredMask[c]) continue
            val base = (4 + c) * numProposals
            for (i in 0 until numProposals) {
                val score = outputFlat[base + i]
                if (score > maxScoresBuffer[i]) {
                    maxScoresBuffer[i] = score
                    maxClassIdsBuffer[i] = c
                }
            }
        }

        val yOffset = numProposals
        val wOffset = 2 * numProposals
        val hOffset = 3 * numProposals
        var maxCoordObserved = 0f
        for (i in 0 until numProposals) {
            val maxScore = maxScoresBuffer[i]
            if (maxScore >= confidenceThreshold) {
                val xCenter = outputFlat[i]
                val yCenter = outputFlat[yOffset + i]
                val width = outputFlat[wOffset + i]
                val height = outputFlat[hOffset + i]

                val x1 = xCenter - width / 2f
                val y1 = yCenter - height / 2f
                val x2 = xCenter + width / 2f
                val y2 = yCenter + height / 2f

                if (x2 > maxCoordObserved) maxCoordObserved = x2
                if (y2 > maxCoordObserved) maxCoordObserved = y2

                detections.add(
                    Detection(
                        classId = maxClassIdsBuffer[i],
                        confidence = maxScore,
                        x1 = x1,
                        y1 = y1,
                        x2 = x2,
                        y2 = y2
                    )
                )
            }
        }

        Log.d(TAG, "Found ${detections.size} candidates above threshold $confidenceThreshold")

        // Apply Non-Maximum Suppression
        val nmsDetections = applyNMS(detections)
        Log.d(TAG, "After NMS: ${nmsDetections.size} detections")

        // Log top detections
        nmsDetections.take(3).forEach { det ->
            Log.d(TAG, "Detection: class=${Oiv7Labels.CLASSES.getOrNull(det.classId)} conf=${det.confidence}")
        }

        // Handle both pixel-space [0..640] and normalized [0..1] box outputs
        val isNormalized = maxCoordObserved <= 2.0f
        val scaleX = if (isNormalized) originalWidth.toFloat() else originalWidth.toFloat() / inputSize
        val scaleY = if (isNormalized) originalHeight.toFloat() else originalHeight.toFloat() / inputSize

        return nmsDetections.map { detection ->
            DetectionResult(
                label = Oiv7Labels.CLASSES.getOrElse(detection.classId) { "Unknown" },
                confidence = detection.confidence,
                boundingBox = RectF(
                    detection.x1 * scaleX,
                    detection.y1 * scaleY,
                    detection.x2 * scaleX,
                    detection.y2 * scaleY
                )
            )
        }
    }

    /**
     * Apply Non-Maximum Suppression to remove overlapping boxes
     */
    private fun applyNMS(detections: List<Detection>): List<Detection> {
        if (detections.isEmpty()) return emptyList()
        
        // Sort by confidence (descending)
        val sortedDetections = detections.sortedByDescending { it.confidence }
        val selected = mutableListOf<Detection>()
        val suppressed = BooleanArray(sortedDetections.size)
        
        for (i in sortedDetections.indices) {
            if (suppressed[i]) continue
            
            selected.add(sortedDetections[i])
            
            for (j in i + 1 until sortedDetections.size) {
                if (suppressed[j]) continue
                
                // Calculate IoU (Intersection over Union)
                val iou = calculateIoU(sortedDetections[i], sortedDetections[j])
                
                if (iou > iouThreshold) {
                    suppressed[j] = true
                }
            }
        }
        
        return selected
    }

    /**
     * Calculate Intersection over Union (IoU) between two boxes
     */
    private fun calculateIoU(box1: Detection, box2: Detection): Float {
        val x1 = max(box1.x1, box2.x1)
        val y1 = max(box1.y1, box2.y1)
        val x2 = min(box1.x2, box2.x2)
        val y2 = min(box1.y2, box2.y2)
        
        val intersectionArea = max(0f, x2 - x1) * max(0f, y2 - y1)
        
        val box1Area = (box1.x2 - box1.x1) * (box1.y2 - box1.y1)
        val box2Area = (box2.x2 - box2.x1) * (box2.y2 - box2.y1)
        
        val unionArea = box1Area + box2Area - intersectionArea
        
        return if (unionArea > 0) intersectionArea / unionArea else 0f
    }

    /**
     * Get the best detection result
     */
    fun getBestLabel(results: List<DetectionResult>): Pair<String, Float>? {
        if (results.isEmpty()) return null
        
        val best = results.maxByOrNull { it.confidence }
        return if (best != null) {
            Pair(best.label, best.confidence)
        } else {
            null
        }
    }

    /**
     * Translate Open Images V7 class labels to Indonesian
     */
    fun translateLabel(englishLabel: String): String {
        return Oiv7Labels.TRANSLATIONS[englishLabel.lowercase()]
            ?: englishLabel.replaceFirstChar { it.uppercase() }
    }

    /**
     * Release resources
     */
    fun close() {
        isClosed = true  // Set DULU sebelum close — stop semua detectObjects() yang baru masuk
        synchronized(interpreterLock) {
            interpreter?.close()
            interpreter = null
            gpuDelegate?.close()
            gpuDelegate = null
        }
        Log.d(TAG, "YOLOv8 detector closed")
    }

    /**
     * Internal detection class for NMS processing
     */
    private data class Detection(
        val classId: Int,
        val confidence: Float,
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float
    )

    /**
     * Public detection result data class
     */
    data class DetectionResult(
        val label: String,
        val confidence: Float,
        val boundingBox: RectF
    )

    companion object {
        private const val TAG = "YoloDetectorHelper"
        private const val MODEL_FILE = "yolov8s-oiv7_float16.tflite"
    }
}
