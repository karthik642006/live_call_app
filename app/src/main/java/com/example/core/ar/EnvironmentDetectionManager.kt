package com.example.core.ar

import com.google.ar.core.Frame
import com.google.ar.core.LightEstimate
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState

/**
 * Evaluates ARCore camera tracking, ambient light, and surface detection progress
 * into clear user guidance.
 */
class EnvironmentDetectionManager {

    fun analyzeFrame(
        frame: Frame,
        planeSummary: PlaneDetectionManager.PlaneSummary,
        isPlaced: Boolean,
        reticleValid: Boolean
    ): EnvironmentTrackingState {
        val camera = frame.camera
        val trackingState = camera.trackingState
        val failureReason = if (trackingState == TrackingState.PAUSED) {
            camera.trackingFailureReason
        } else {
            TrackingFailureReason.NONE
        }

        val lightEstimate = frame.lightEstimate
        val lightIntensity = if (lightEstimate.state == LightEstimate.State.VALID) {
            lightEstimate.pixelIntensity.coerceIn(0.25f, 1.5f)
        } else {
            1.0f
        }
        val lowLight = lightIntensity < LOW_LIGHT_THRESHOLD ||
            failureReason == TrackingFailureReason.INSUFFICIENT_LIGHT

        val guidance = resolveGuidance(
            trackingState = trackingState,
            failureReason = failureReason,
            horizontalPlanes = planeSummary.horizontalUpwardCount,
            verticalPlanes = planeSummary.verticalCount,
            lowLight = lowLight,
            isPlaced = isPlaced,
            reticleValid = reticleValid
        )

        return EnvironmentTrackingState(
            cameraTrackingState = trackingState,
            failureReason = failureReason,
            horizontalPlaneCount = planeSummary.horizontalUpwardCount,
            verticalPlaneCount = planeSummary.verticalCount,
            lightIntensity = lightIntensity,
            isLowLight = lowLight,
            hasValidFloorCandidate = planeSummary.horizontalUpwardCount > 0,
            reticleReadyToPlace = reticleValid,
            guidanceText = guidance
        )
    }

    fun resolveGuidance(
        trackingState: TrackingState,
        failureReason: TrackingFailureReason,
        horizontalPlanes: Int,
        verticalPlanes: Int,
        lowLight: Boolean,
        isPlaced: Boolean,
        reticleValid: Boolean
    ): String {
        if (trackingState != TrackingState.TRACKING) {
            return when (failureReason) {
                TrackingFailureReason.INSUFFICIENT_LIGHT ->
                    "Low light detected — move to a brighter area"
                TrackingFailureReason.EXCESSIVE_MOTION ->
                    "Move the phone a little slower to stabilize tracking"
                TrackingFailureReason.INSUFFICIENT_FEATURES ->
                    "Aim at textured floor or furniture details"
                TrackingFailureReason.CAMERA_UNAVAILABLE ->
                    "Rear camera interrupted — return to normal call if needed"
                else -> "Initializing spatial tracking…"
            }
        }

        if (isPlaced) {
            return if (lowLight) {
                "Low light — avoid rapid camera movement"
            } else {
                "Anchored • Drag to move, pinch to scale, twist to rotate"
            }
        }

        if (reticleValid) {
            return "Floor surface ready — tap anywhere on the ring to place"
        }

        return when {
            horizontalPlanes == 0 && verticalPlanes > 0 ->
                "Tilt camera down toward the floor to detect a standing surface"
            horizontalPlanes == 0 ->
                "Move phone slowly left and right to scan the floor"
            else ->
                "Aim reticle at the detected floor to place the caller"
        }
    }

    private companion object {
        const val LOW_LIGHT_THRESHOLD = 0.42f
    }
}
