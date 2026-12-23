package com.example.core.segmentation

import android.graphics.Bitmap
import com.example.core.webrtc.VideoFrameProcessor
import kotlinx.coroutines.flow.StateFlow
import org.webrtc.VideoFrame

/**
 * Clean integration boundary between [HumanSegmentationEngine] and [com.example.core.webrtc.WebRtcEngine].
 *
 * Implements WebRTC [VideoFrameProcessor] using Approach A (sender-side pre-encoding processing):
 * - Zero-copy pass-through when [SegmentationRenderMode.ORIGINAL] is active.
 * - Real-time foreground isolation & compositing before WebRTC I420 encoding in Mode B / Mode C.
 * - Simultaneously exposes true-alpha RGBA foreground [previewBitmap] for local checkerboard preview
 *   and future Phase 4 mobile AR telepresence rendering.
 */
class SegmentationWebRTCAdapter(
    val engine: HumanSegmentationEngine
) : VideoFrameProcessor {

    val renderMode: StateFlow<SegmentationRenderMode> = engine.renderMode
    val backgroundPreset: StateFlow<CustomBackgroundPreset> = engine.backgroundPreset
    val metrics: StateFlow<SegmentationMetrics> = engine.metrics
    val previewBitmap: StateFlow<Bitmap?> = engine.previewBitmap
    val arAlphaPackActive: StateFlow<Boolean> = engine.arAlphaPackActive

    fun setRenderMode(mode: SegmentationRenderMode) {
        engine.setRenderMode(mode)
    }

    fun setArAlphaPackActive(active: Boolean) {
        engine.setArAlphaPackActive(active)
    }

    fun setBackgroundPreset(preset: CustomBackgroundPreset) {
        engine.setBackgroundPreset(preset)
    }

    fun resetSession() {
        engine.setArAlphaPackActive(false)
        engine.resetSessionState()
    }

    override fun processFrame(frame: VideoFrame): VideoFrame {
        return engine.processVideoFrame(frame)
    }

    fun release() {
        engine.release()
    }
}
