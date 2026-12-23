package com.example.core.webrtc

import org.webrtc.CapturerObserver
import org.webrtc.VideoFrame

/**
 * Extension hook preparing the live video pipeline for future real-time AR / human segmentation
 * frame processing without modifying signalling or UI layers.
 *
 * Phase 2 uses [PassThroughVideoFrameProcessor] so frames flow at native camera FPS with zero copy.
 */
fun interface VideoFrameProcessor {
    fun processFrame(frame: VideoFrame): VideoFrame
}

object PassThroughVideoFrameProcessor : VideoFrameProcessor {
    override fun processFrame(frame: VideoFrame): VideoFrame = frame
}

/**
 * Wraps WebRTC's [CapturerObserver] so every captured camera frame passes through
 * [VideoFrameProcessor] before reaching the WebRTC encoder / local preview track.
 */
class ProcessingCapturerObserver(
    private val downstream: CapturerObserver,
    private var processor: VideoFrameProcessor = PassThroughVideoFrameProcessor
) : CapturerObserver {

    fun updateProcessor(newProcessor: VideoFrameProcessor) {
        processor = newProcessor
    }

    override fun onCapturerStarted(success: Boolean) {
        downstream.onCapturerStarted(success)
    }

    override fun onCapturerStopped() {
        downstream.onCapturerStopped()
    }

    override fun onFrameCaptured(frame: VideoFrame) {
        val processed = processor.processFrame(frame)
        try {
            downstream.onFrameCaptured(processed)
        } finally {
            if (processed !== frame) {
                processed.release()
            }
        }
    }
}
