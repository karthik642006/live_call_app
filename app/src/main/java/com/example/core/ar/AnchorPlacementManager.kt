package com.example.core.ar

import com.google.ar.core.Anchor
import com.google.ar.core.Frame
import com.google.ar.core.Pose
import com.google.ar.core.TrackingState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.sqrt

/**
 * Owns the spatial ARCore [Anchor] and life-size human transform parameters
 * (estimated height, pinch scale, vertical offset, yaw rotation, and repositioning).
 */
class AnchorPlacementManager {

    private val lock = Any()

    @Volatile
    private var currentAnchor: Anchor? = null

    private val _placementState = MutableStateFlow(ARPlacementState())
    val placementState: StateFlow<ARPlacementState> = _placementState.asStateFlow()

    fun placeAtHit(hit: PlaneDetectionManager.SurfaceHit, cameraPose: Pose?): Boolean = synchronized(lock) {
        val previous = currentAnchor
        val created = runCatching { hit.hitResult.createAnchor() }.getOrNull() ?: return false
        previous?.detach()
        currentAnchor = created

        val distance = cameraPose?.let { cam ->
            val dx = cam.tx() - created.pose.tx()
            val dy = cam.ty() - created.pose.ty()
            val dz = cam.tz() - created.pose.tz()
            sqrt(dx * dx + dy * dy + dz * dz)
        } ?: 0f

        _placementState.update {
            it.copy(
                isPlaced = true,
                isAnchored = true,
                anchorTrackingState = created.trackingState,
                surfaceType = hit.surfaceType,
                distanceFromCameraMeters = distance
            )
        }
        return true
    }

    /**
     * Moves the existing anchored caller smoothly to a new floor/plane hit location.
     * Re-anchors onto the latest hit result so world drift stays bounded to the local plane.
     */
    fun repositionToHit(hit: PlaneDetectionManager.SurfaceHit, cameraPose: Pose?): Boolean {
        return placeAtHit(hit, cameraPose)
    }

    fun applyScaleDelta(scaleFactorDelta: Float) {
        if (scaleFactorDelta <= 0f || scaleFactorDelta.isNaN()) return
        _placementState.update { current ->
            val next = (current.scaleFactor * scaleFactorDelta)
                .coerceIn(ARPlacementState.MIN_SCALE, ARPlacementState.MAX_SCALE)
            current.copy(scaleFactor = next)
        }
    }

    fun setScaleFactor(scale: Float) {
        if (scale.isNaN()) return
        _placementState.update { current ->
            current.copy(scaleFactor = scale.coerceIn(ARPlacementState.MIN_SCALE, ARPlacementState.MAX_SCALE))
        }
    }

    fun setEstimatedHeightMeters(heightMeters: Float) {
        if (heightMeters.isNaN()) return
        _placementState.update { current ->
            current.copy(estimatedHeightMeters = heightMeters.coerceIn(1.20f, 2.20f))
        }
    }

    fun applyYawDelta(deltaDegrees: Float) {
        if (deltaDegrees.isNaN()) return
        _placementState.update { current ->
            var next = (current.yawDegrees + deltaDegrees) % 360f
            if (next < -180f) next += 360f
            if (next > 180f) next -= 360f
            current.copy(
                yawDegrees = next,
                autoBillboardFacing = false
            )
        }
    }

    fun setYawDegrees(degrees: Float) {
        if (degrees.isNaN()) return
        var normalized = degrees % 360f
        if (normalized < -180f) normalized += 360f
        if (normalized > 180f) normalized -= 360f
        _placementState.update {
            it.copy(
                yawDegrees = normalized,
                autoBillboardFacing = false
            )
        }
    }

    fun setAutoBillboardFacing(enabled: Boolean) {
        _placementState.update { it.copy(autoBillboardFacing = enabled) }
    }

    fun setVerticalOffsetMeters(offsetMeters: Float) {
        if (offsetMeters.isNaN()) return
        _placementState.update {
            it.copy(
                verticalOffsetMeters = offsetMeters.coerceIn(
                    ARPlacementState.MIN_VERTICAL_OFFSET_M,
                    ARPlacementState.MAX_VERTICAL_OFFSET_M
                )
            )
        }
    }

    fun resetTransformOnly() {
        _placementState.update {
            it.copy(
                estimatedHeightMeters = ARPlacementState.DEFAULT_ESTIMATED_HUMAN_HEIGHT_M,
                scaleFactor = 1.0f,
                yawDegrees = 0f,
                verticalOffsetMeters = 0f,
                autoBillboardFacing = true
            )
        }
    }

    fun removeAnchor() = synchronized(lock) {
        runCatching { currentAnchor?.detach() }
        currentAnchor = null
        _placementState.update {
            it.copy(
                isPlaced = false,
                isAnchored = false,
                anchorTrackingState = TrackingState.PAUSED,
                surfaceType = EnvironmentSurfaceType.NONE,
                distanceFromCameraMeters = 0f
            )
        }
    }

    /**
     * Reads current anchor pose and updates anchor tracking state + camera distance on GL thread.
     */
    fun updateAnchorSnapshot(frame: Frame): Pose? = synchronized(lock) {
        val anchor = currentAnchor ?: return null
        val anchorState = anchor.trackingState
        val camPose = frame.camera.pose
        val anchorPose = anchor.pose
        val dx = camPose.tx() - anchorPose.tx()
        val dy = camPose.ty() - anchorPose.ty()
        val dz = camPose.tz() - anchorPose.tz()
        val dist = sqrt(dx * dx + dy * dy + dz * dz)

        _placementState.update {
            if (it.anchorTrackingState == anchorState && kotlin.math.abs(it.distanceFromCameraMeters - dist) < 0.03f) {
                it
            } else {
                it.copy(
                    anchorTrackingState = anchorState,
                    isAnchored = anchorState == TrackingState.TRACKING,
                    distanceFromCameraMeters = dist
                )
            }
        }
        return if (anchorState != TrackingState.STOPPED) anchorPose else null
    }
}
