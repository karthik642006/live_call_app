package com.example.core.segmentation

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.nio.ByteOrder

/**
 * Manages the on-device MediaPipe ImageSegmenter lifecycle, hardware delegate selection
 * (GPU with automatic CPU fallback), and model swapping.
 */
class SegmentationModelManager(
    context: Context,
    initialSpec: SegmentationModelSpec = SegmentationModelSpec.DEFAULT_SELFIE_SEGMENTER
) {
    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile
    var currentSpec: SegmentationModelSpec = initialSpec
        private set

    @Volatile
    var activeDelegate: ExecutionDelegate = ExecutionDelegate.GPU
        private set

    @Volatile
    var lastInitError: String? = null
        private set

    private var imageSegmenter: ImageSegmenter? = null
    private var lastTimestampMs = -1L
    private var reusableMaskFloats = FloatArray(0)

    data class RawMaskOutput(
        val confidence: FloatArray,
        val width: Int,
        val height: Int
    )

    fun ensureInitialized(preferGpu: Boolean = true): Boolean = synchronized(lock) {
        if (imageSegmenter != null) return true
        return createSegmenterInternal(currentSpec, preferGpu)
    }

    fun switchModel(newSpec: SegmentationModelSpec, preferGpu: Boolean = true): Boolean = synchronized(lock) {
        closeInternal()
        currentSpec = newSpec
        return createSegmenterInternal(newSpec, preferGpu)
    }

    fun fallbackToCpu(): Boolean = synchronized(lock) {
        if (activeDelegate != ExecutionDelegate.GPU && imageSegmenter != null) {
            return true
        }
        closeInternal()
        return createSegmenterInternal(currentSpec, preferGpu = false, isFallback = true)
    }

    private fun createSegmenterInternal(
        spec: SegmentationModelSpec,
        preferGpu: Boolean,
        isFallback: Boolean = false
    ): Boolean {
        lastInitError = null
        if (preferGpu) {
            try {
                imageSegmenter = buildSegmenter(spec, Delegate.GPU)
                activeDelegate = ExecutionDelegate.GPU
                Log.i(TAG, "Initialized ${spec.displayName} with GPU delegate")
                return true
            } catch (err: Throwable) {
                Log.w(TAG, "GPU delegate unavailable for ${spec.displayName}, falling back to CPU", err)
            }
        }

        return try {
            imageSegmenter = buildSegmenter(spec, Delegate.CPU)
            activeDelegate = if (preferGpu || isFallback) {
                ExecutionDelegate.CPU_FALLBACK
            } else {
                ExecutionDelegate.CPU
            }
            Log.i(TAG, "Initialized ${spec.displayName} with ${activeDelegate.label}")
            true
        } catch (err: Throwable) {
            lastInitError = err.localizedMessage ?: "Failed to load segmentation model"
            Log.e(TAG, "Unable to initialize segmentation model ${spec.assetPath}", err)
            false
        }
    }

    private fun buildSegmenter(spec: SegmentationModelSpec, delegate: Delegate): ImageSegmenter {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(spec.assetPath)
            .setDelegate(delegate)
            .build()

        val options = ImageSegmenter.ImageSegmenterOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.VIDEO)
            .setOutputConfidenceMasks(true)
            .setOutputCategoryMask(false)
            .build()

        return ImageSegmenter.createFromOptions(appContext, options)
    }

    /**
     * Runs synchronous video-mode inference on the calling worker thread and extracts the
     * foreground confidence map in [0f..1f] into a reused buffer.
     */
    fun segmentFrame(bitmap: Bitmap, timestampMs: Long): RawMaskOutput? = synchronized(lock) {
        val segmenter = imageSegmenter ?: return null
        val monotonicTimestamp = if (timestampMs <= lastTimestampMs) lastTimestampMs + 1L else timestampMs
        lastTimestampMs = monotonicTimestamp

        val mpImage = BitmapImageBuilder(bitmap).build()
        val result = segmenter.segmentForVideo(mpImage, monotonicTimestamp)
        try {
            val masksOptional = result.confidenceMasks()
            if (!masksOptional.isPresent) return null
            val masks = masksOptional.get()
            try {
                if (masks.isEmpty()) return null

                val fgIndex = if (masks.size == 1) {
                    0
                } else {
                    currentSpec.preferredForegroundClassIndex.coerceIn(0, masks.lastIndex)
                }
                val fgMask = masks[fgIndex]
                val maskWidth = fgMask.width
                val maskHeight = fgMask.height
                val total = maskWidth * maskHeight
                if (total <= 0) return null

                if (reusableMaskFloats.size != total) {
                    reusableMaskFloats = FloatArray(total)
                }

                val byteBuffer = ByteBufferExtractor.extract(fgMask)
                byteBuffer.order(ByteOrder.nativeOrder())
                byteBuffer.rewind()
                val floatBuffer = byteBuffer.asFloatBuffer()
                val readable = minOf(floatBuffer.remaining(), total)
                floatBuffer.get(reusableMaskFloats, 0, readable)

                return RawMaskOutput(
                    confidence = reusableMaskFloats,
                    width = maskWidth,
                    height = maskHeight
                )
            } finally {
                masks.forEach { mask -> runCatching { mask.close() } }
            }
        } finally {
            runCatching { mpImage.close() }
        }
    }

    fun close() = synchronized(lock) {
        closeInternal()
    }

    private fun closeInternal() {
        runCatching { imageSegmenter?.close() }
        imageSegmenter = null
        lastTimestampMs = -1L
    }

    private companion object {
        const val TAG = "SegmentationModelMgr"
    }
}
