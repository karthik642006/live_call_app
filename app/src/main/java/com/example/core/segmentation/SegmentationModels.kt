package com.example.core.segmentation

/**
 * Preview & outgoing rendering modes for real-time human segmentation.
 */
enum class SegmentationRenderMode {
    /** Mode A: Zero-copy pass-through of the normal camera feed. */
    ORIGINAL,

    /** Mode B: Isolated human foreground over transparency checkerboard (preview) / dark void (WebRTC). */
    BACKGROUND_REMOVED,

    /** Mode C: Isolated human foreground composited onto a selected custom background. */
    CUSTOM_BACKGROUND
}

/**
 * Built-in test backgrounds for Mode C custom background verification.
 */
enum class CustomBackgroundPreset(val displayName: String) {
    STUDIO_OBSIDIAN("Studio Obsidian"),
    CYBER_GRID("Cyber Grid"),
    NEON_HORIZON("Neon Horizon"),
    WARM_STUDIO("Warm Studio"),
    CHROMA_GREEN("Chroma Green")
}

enum class SegmentationStatus {
    IDLE,
    INITIALIZING,
    ACTIVE,
    THERMAL_DEGRADED,
    ERROR
}

enum class ExecutionDelegate(val label: String) {
    GPU("GPU"),
    CPU_FALLBACK("CPU (Fallback)"),
    CPU("CPU")
}

/**
 * Swappable model descriptor so the underlying segmentation model can be upgraded
 * (e.g., to multiclass hair/body or LiteRT models) without changing WebRTC or UI code.
 */
data class SegmentationModelSpec(
    val id: String,
    val displayName: String,
    val assetPath: String,
    val licenseName: String,
    val inputSizePx: Int,
    val supportsFullBody: Boolean,
    val preferredForegroundClassIndex: Int = 1
) {
    companion object {
        val DEFAULT_SELFIE_SEGMENTER = SegmentationModelSpec(
            id = "mediapipe_selfie_segmenter_fp16",
            displayName = "MediaPipe Selfie Segmenter (FP16)",
            assetPath = "selfie_segmenter.tflite",
            licenseName = "Apache-2.0",
            inputSizePx = 256,
            supportsFullBody = true,
            preferredForegroundClassIndex = 1
        )
    }
}

/**
 * Measured runtime telemetry from the on-device segmentation pipeline.
 * Values reflect actual device timings and frame rates (0 when idle).
 */
data class SegmentationMetrics(
    val status: SegmentationStatus = SegmentationStatus.IDLE,
    val delegate: ExecutionDelegate = ExecutionDelegate.GPU,
    val modelName: String = SegmentationModelSpec.DEFAULT_SELFIE_SEGMENTER.displayName,
    val modelLicense: String = SegmentationModelSpec.DEFAULT_SELFIE_SEGMENTER.licenseName,
    val lastInferenceMs: Float = 0f,
    val avgInferenceMs: Float = 0f,
    val segmentationFps: Float = 0f,
    val renderFps: Float = 0f,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val foregroundCoveragePercent: Int = 0,
    val isThermallyThrottled: Boolean = false,
    val errorMessage: String? = null
)
