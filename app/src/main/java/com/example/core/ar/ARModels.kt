package com.example.core.ar

import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState

enum class ARSessionStatus {
    IDLE,
    CHECKING_AVAILABILITY,
    INSTALL_REQUIRED,
    UNSUPPORTED,
    CAMERA_PERMISSION_REQUIRED,
    INITIALIZING,
    TRACKING,
    PAUSED,
    ERROR
}

enum class EnvironmentSurfaceType {
    NONE,
    FLOOR_HORIZONTAL,
    ELEVATED_HORIZONTAL,
    VERTICAL_WALL
}

data class EnvironmentTrackingState(
    val cameraTrackingState: TrackingState = TrackingState.PAUSED,
    val failureReason: TrackingFailureReason = TrackingFailureReason.NONE,
    val horizontalPlaneCount: Int = 0,
    val verticalPlaneCount: Int = 0,
    val lightIntensity: Float = 1.0f,
    val isLowLight: Boolean = false,
    val hasValidFloorCandidate: Boolean = false,
    val reticleReadyToPlace: Boolean = false,
    val guidanceText: String = "Point rear camera toward an open floor area"
)

data class ARPlacementState(
    val isPlaced: Boolean = false,
    val isAnchored: Boolean = false,
    val anchorTrackingState: TrackingState = TrackingState.PAUSED,
    val surfaceType: EnvironmentSurfaceType = EnvironmentSurfaceType.NONE,
    /**
     * Configurable estimated caller standing height in meters.
     * Labeled explicitly in UI because monocular 2D video lacks true physical height metadata.
     */
    val estimatedHeightMeters: Float = DEFAULT_ESTIMATED_HUMAN_HEIGHT_M,
    val scaleFactor: Float = 1.0f,
    val yawDegrees: Float = 0f,
    val verticalOffsetMeters: Float = 0f,
    val distanceFromCameraMeters: Float = 0f,
    val autoBillboardFacing: Boolean = true
) {
    val effectiveHeightMeters: Float
        get() = (estimatedHeightMeters * scaleFactor).coerceIn(MIN_EFFECTIVE_HEIGHT_M, MAX_EFFECTIVE_HEIGHT_M)

    companion object {
        const val DEFAULT_ESTIMATED_HUMAN_HEIGHT_M = 1.70f
        const val MIN_SCALE = 0.50f
        const val MAX_SCALE = 1.65f
        const val MIN_VERTICAL_OFFSET_M = -0.35f
        const val MAX_VERTICAL_OFFSET_M = 0.65f
        const val MIN_EFFECTIVE_HEIGHT_M = 0.80f
        const val MAX_EFFECTIVE_HEIGHT_M = 2.80f
    }
}

data class ARPerformanceMetrics(
    val arRenderFps: Float = 0f,
    val remoteVideoFps: Float = 0f,
    val segmentationLatencyMs: Float = 0f,
    val endToEndFrameAgeMs: Long = 0L,
    val networkKbps: Int = 0,
    val rttMs: Float = 0f,
    val isPackedAlphaTransport: Boolean = false,
    val isLocalFallbackSegmentation: Boolean = false,
    val depthOcclusionSupported: Boolean = false,
    val depthOcclusionActive: Boolean = false,
    val depthOcclusionEnabledByUser: Boolean = true,
    val remoteFrameWidth: Int = 0,
    val remoteFrameHeight: Int = 0
)

data class ARUiState(
    val isArModeActive: Boolean = false,
    val sessionStatus: ARSessionStatus = ARSessionStatus.IDLE,
    val statusDetail: String? = null,
    val environment: EnvironmentTrackingState = EnvironmentTrackingState(),
    val placement: ARPlacementState = ARPlacementState(),
    val metrics: ARPerformanceMetrics = ARPerformanceMetrics(),
    val showFineTuningControls: Boolean = false,
    val errorMessage: String? = null
)
