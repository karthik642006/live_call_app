package com.example.core.segmentation

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.webrtc.VideoFrame
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates real-time on-device human segmentation:
 * - Asynchronous inference on a dedicated worker thread (never stalls UI or drops frames into a queue)
 * - Automatic GPU -> CPU fallback on unsupported devices or thermal degradation
 * - Adaptive downscaling & frame-skip cadence under thermal throttling
 * - Clean separation from Firebase signalling
 */
class HumanSegmentationEngine(
    context: Context,
    private val modelManager: SegmentationModelManager = SegmentationModelManager(context),
    private val frameProcessor: CameraFrameProcessor = CameraFrameProcessor(),
    private val maskRefiner: MaskRefinementProcessor = MaskRefinementProcessor(),
    private val foregroundRenderer: ForegroundRenderer = ForegroundRenderer()
) {
    private val powerManager = context.getSystemService(PowerManager::class.java)

    private val inferenceExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HolocallSegInference").apply { priority = Thread.NORM_PRIORITY + 1 }
    }

    private val isInferenceBusy = AtomicBoolean(false)
    private val isReleased = AtomicBoolean(false)
    private val latestMaskRef = AtomicReference<MaskRefinementProcessor.RefinedMaskResult?>(null)

    private val _renderMode = MutableStateFlow(SegmentationRenderMode.ORIGINAL)
    val renderMode: StateFlow<SegmentationRenderMode> = _renderMode.asStateFlow()

    private val _backgroundPreset = MutableStateFlow(CustomBackgroundPreset.STUDIO_OBSIDIAN)
    val backgroundPreset: StateFlow<CustomBackgroundPreset> = _backgroundPreset.asStateFlow()

    private val _metrics = MutableStateFlow(
        SegmentationMetrics(
            modelName = modelManager.currentSpec.displayName,
            modelLicense = modelManager.currentSpec.licenseName
        )
    )
    val metrics: StateFlow<SegmentationMetrics> = _metrics.asStateFlow()

    private val _previewBitmap = MutableStateFlow<Bitmap?>(null)
    val previewBitmap: StateFlow<Bitmap?> = _previewBitmap.asStateFlow()

    private val _arAlphaPackActive = MutableStateFlow(false)
    val arAlphaPackActive: StateFlow<Boolean> = _arAlphaPackActive.asStateFlow()

    private val packerScratch = ARAlphaPackCodec.PackerScratch()

    private var avgInferenceEmaMs = 0f
    private var lastInferenceCompletedAtNs = 0L
    private var segFpsEma = 0f
    private var lastRenderAtNs = 0L
    private var renderFpsEma = 0f
    private var renderFrameCounter = 0
    private var consecutiveSlowFrames = 0

    fun setRenderMode(mode: SegmentationRenderMode) {
        _renderMode.value = mode
        if (mode == SegmentationRenderMode.ORIGINAL && !_arAlphaPackActive.value) {
            maskRefiner.resetTemporalHistory()
            latestMaskRef.set(null)
            _previewBitmap.value = null
            _metrics.update {
                it.copy(
                    status = SegmentationStatus.IDLE,
                    lastInferenceMs = 0f,
                    avgInferenceMs = 0f,
                    segmentationFps = 0f,
                    renderFps = 0f,
                    foregroundCoveragePercent = 0,
                    errorMessage = null
                )
            }
        } else if (mode != SegmentationRenderMode.ORIGINAL) {
            _metrics.update {
                it.copy(
                    status = SegmentationStatus.INITIALIZING,
                    errorMessage = null
                )
            }
        }
    }

    fun setArAlphaPackActive(active: Boolean) {
        if (_arAlphaPackActive.value == active) return
        _arAlphaPackActive.value = active
        if (!active && _renderMode.value == SegmentationRenderMode.ORIGINAL) {
            maskRefiner.resetTemporalHistory()
            latestMaskRef.set(null)
            _previewBitmap.value = null
            _metrics.update {
                it.copy(
                    status = SegmentationStatus.IDLE,
                    lastInferenceMs = 0f,
                    avgInferenceMs = 0f,
                    segmentationFps = 0f,
                    renderFps = 0f,
                    foregroundCoveragePercent = 0,
                    errorMessage = null
                )
            }
        } else if (active) {
            _metrics.update {
                it.copy(
                    status = SegmentationStatus.INITIALIZING,
                    errorMessage = null
                )
            }
        }
    }

    fun setBackgroundPreset(preset: CustomBackgroundPreset) {
        _backgroundPreset.value = preset
    }

    /**
     * Processes an incoming WebRTC camera [VideoFrame].
     * When neither local segmentation nor remote AR alpha-pack is active, returns [frame] zero-copy.
     * When [arAlphaPackActive] is true, sends upright RGB + Y-alpha mask packed via [ARAlphaPackCodec].
     */
    fun processVideoFrame(frame: VideoFrame): VideoFrame {
        val mode = _renderMode.value
        val arPack = _arAlphaPackActive.value
        if ((mode == SegmentationRenderMode.ORIGINAL && !arPack) || isReleased.get()) {
            return frame
        }

        val throttled = isDeviceThermallyThrottled()
        val scaleDown = if (throttled) 2 else 1
        val prepared = frameProcessor.prepareFrame(
            frame = frame,
            maxInferenceSidePx = if (throttled) 192 else modelManager.currentSpec.inputSizePx,
            scaleDownFactor = scaleDown
        ) ?: return frame

        renderFrameCounter++
        val shouldSkipInferenceCadence = throttled && (renderFrameCounter % 2 != 0)
        if (!shouldSkipInferenceCadence && isInferenceBusy.compareAndSet(false, true)) {
            val timestampMs = frame.timestampNs / 1_000_000L
            scheduleAsyncInference(prepared.inferenceBitmap, timestampMs, throttled)
        }

        val latestMask = latestMaskRef.get()
        if (mode != SegmentationRenderMode.ORIGINAL) {
            val renderOutput = foregroundRenderer.render(
                fgArgb = prepared.argbPixels,
                width = prepared.width,
                height = prepared.height,
                mask = latestMask?.mask,
                maskWidth = latestMask?.width ?: 0,
                maskHeight = latestMask?.height ?: 0,
                mode = mode,
                preset = _backgroundPreset.value
            )
            _previewBitmap.value = renderOutput.previewBitmap
            recordRenderFps(renderOutput.width, renderOutput.height, throttled)

            if (arPack) {
                val packed = ARAlphaPackCodec.packForegroundAndMaskToI420(
                    fgArgb = prepared.argbPixels,
                    srcWidth = prepared.width,
                    srcHeight = prepared.height,
                    mask = latestMask?.mask,
                    maskWidth = latestMask?.width ?: 0,
                    maskHeight = latestMask?.height ?: 0,
                    scratch = packerScratch
                )
                return VideoFrame(packed, 0, frame.timestampNs)
            }

            val i420Out = frameProcessor.argbToI420Buffer(
                argb = renderOutput.webrtcCompositeArgb,
                width = renderOutput.width,
                height = renderOutput.height
            )
            return VideoFrame(i420Out, 0, frame.timestampNs)
        } else {
            // AR alpha-pack requested while Caller's own screen remains normal camera.
            _previewBitmap.value = null
            recordRenderFps(prepared.width, prepared.height, throttled)
            val packed = ARAlphaPackCodec.packForegroundAndMaskToI420(
                fgArgb = prepared.argbPixels,
                srcWidth = prepared.width,
                srcHeight = prepared.height,
                mask = latestMask?.mask,
                maskWidth = latestMask?.width ?: 0,
                maskHeight = latestMask?.height ?: 0,
                scratch = packerScratch
            )
            return VideoFrame(packed, 0, frame.timestampNs)
        }
    }

    /**
     * Fallback segmentation helper for AR receiver when receiving an unpacked remote WebRTC frame.
     */
    fun segmentBitmapForArFallback(
        inferenceBitmap: Bitmap,
        timestampMs: Long
    ): MaskRefinementProcessor.RefinedMaskResult? {
        if (isReleased.get()) return null
        val throttled = isDeviceThermallyThrottled()
        if (!modelManager.ensureInitialized(preferGpu = !throttled)) return null
        val t0 = SystemClock.elapsedRealtimeNanos()
        val raw = modelManager.segmentFrame(inferenceBitmap, timestampMs) ?: return null
        val t1 = SystemClock.elapsedRealtimeNanos()
        val refined = maskRefiner.refine(raw.confidence, raw.width, raw.height)
        val inferenceMs = (t1 - t0) / 1_000_000f
        avgInferenceEmaMs = if (avgInferenceEmaMs == 0f) inferenceMs else avgInferenceEmaMs * 0.8f + inferenceMs * 0.2f
        _metrics.update {
            it.copy(
                status = if (throttled) SegmentationStatus.THERMAL_DEGRADED else SegmentationStatus.ACTIVE,
                delegate = modelManager.activeDelegate,
                lastInferenceMs = inferenceMs,
                avgInferenceMs = avgInferenceEmaMs,
                foregroundCoveragePercent = refined.foregroundCoveragePercent,
                isThermallyThrottled = throttled
            )
        }
        return refined
    }

    private fun scheduleAsyncInference(
        inferenceBitmap: Bitmap,
        timestampMs: Long,
        throttled: Boolean
    ) {
        // Snapshot the small inference bitmap so camera thread can safely reuse its canvas.
        val snapshot = inferenceBitmap.copy(Bitmap.Config.ARGB_8888, false)
        inferenceExecutor.execute {
            try {
                if (isReleased.get()) return@execute

                if (!modelManager.ensureInitialized(preferGpu = !throttled)) {
                    _metrics.update {
                        it.copy(
                            status = SegmentationStatus.ERROR,
                            errorMessage = modelManager.lastInitError ?: "Segmentation model unavailable"
                        )
                    }
                    return@execute
                }

                val t0 = SystemClock.elapsedRealtimeNanos()
                val rawMask = modelManager.segmentFrame(snapshot, timestampMs)
                val t1 = SystemClock.elapsedRealtimeNanos()

                if (rawMask != null) {
                    val refined = maskRefiner.refine(rawMask.confidence, rawMask.width, rawMask.height)
                    latestMaskRef.set(refined)

                    val inferenceMs = (t1 - t0) / 1_000_000f
                    avgInferenceEmaMs = if (avgInferenceEmaMs == 0f) {
                        inferenceMs
                    } else {
                        avgInferenceEmaMs * 0.8f + inferenceMs * 0.2f
                    }

                    if (inferenceMs > SLOW_FRAME_THRESHOLD_MS) {
                        consecutiveSlowFrames++
                        if (consecutiveSlowFrames >= 8 && modelManager.activeDelegate == ExecutionDelegate.GPU) {
                            modelManager.fallbackToCpu()
                            consecutiveSlowFrames = 0
                        }
                    } else {
                        consecutiveSlowFrames = 0
                    }

                    if (lastInferenceCompletedAtNs > 0L) {
                        val deltaSec = (t1 - lastInferenceCompletedAtNs) / 1_000_000_000f
                        if (deltaSec > 0f) {
                            val instantFps = (1f / deltaSec).coerceIn(0f, 120f)
                            segFpsEma = if (segFpsEma == 0f) instantFps else segFpsEma * 0.8f + instantFps * 0.2f
                        }
                    }
                    lastInferenceCompletedAtNs = t1

                    _metrics.update {
                        it.copy(
                            status = if (throttled) SegmentationStatus.THERMAL_DEGRADED else SegmentationStatus.ACTIVE,
                            delegate = modelManager.activeDelegate,
                            modelName = modelManager.currentSpec.displayName,
                            modelLicense = modelManager.currentSpec.licenseName,
                            lastInferenceMs = inferenceMs,
                            avgInferenceMs = avgInferenceEmaMs,
                            segmentationFps = segFpsEma,
                            foregroundCoveragePercent = refined.foregroundCoveragePercent,
                            isThermallyThrottled = throttled,
                            errorMessage = null
                        )
                    }
                }
            } catch (_: Throwable) {
                if (!isReleased.get() && modelManager.activeDelegate == ExecutionDelegate.GPU) {
                    modelManager.fallbackToCpu()
                }
            } finally {
                snapshot.recycle()
                isInferenceBusy.set(false)
            }
        }
    }

    private fun recordRenderFps(width: Int, height: Int, throttled: Boolean) {
        val now = SystemClock.elapsedRealtimeNanos()
        if (lastRenderAtNs > 0L) {
            val deltaSec = (now - lastRenderAtNs) / 1_000_000_000f
            if (deltaSec > 0f) {
                val instantFps = (1f / deltaSec).coerceIn(0f, 120f)
                renderFpsEma = if (renderFpsEma == 0f) instantFps else renderFpsEma * 0.85f + instantFps * 0.15f
            }
        }
        lastRenderAtNs = now

        _metrics.update {
            it.copy(
                renderFps = renderFpsEma,
                frameWidth = width,
                frameHeight = height,
                isThermallyThrottled = throttled
            )
        }
    }

    private fun isDeviceThermallyThrottled(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val status = powerManager?.currentThermalStatus ?: return false
        return status >= PowerManager.THERMAL_STATUS_SEVERE
    }

    fun resetSessionState() {
        maskRefiner.resetTemporalHistory()
        latestMaskRef.set(null)
        avgInferenceEmaMs = 0f
        segFpsEma = 0f
        renderFpsEma = 0f
        lastInferenceCompletedAtNs = 0L
        lastRenderAtNs = 0L
        _previewBitmap.value = null
    }

    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        _previewBitmap.value = null
        latestMaskRef.set(null)
        inferenceExecutor.shutdownNow()
        modelManager.close()
        frameProcessor.release()
        foregroundRenderer.release()
    }

    private companion object {
        const val SLOW_FRAME_THRESHOLD_MS = 65f
    }
}
