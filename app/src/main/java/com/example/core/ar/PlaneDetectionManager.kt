package com.example.core.ar

import com.google.ar.core.Frame
import com.google.ar.core.HitResult
import com.google.ar.core.Plane
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState

/**
 * Manages ARCore plane discovery and hit-testing, preferring upward horizontal floor surfaces
 * while also recognizing elevated horizontal tables and vertical walls.
 */
class PlaneDetectionManager {

    data class PlaneSummary(
        val horizontalUpwardCount: Int = 0,
        val verticalCount: Int = 0,
        val trackingPlanes: List<Plane> = emptyList()
    )

    data class SurfaceHit(
        val hitResult: HitResult,
        val plane: Plane,
        val surfaceType: EnvironmentSurfaceType,
        val hitPose: Pose
    )

    fun collectTrackingPlanes(session: Session): PlaneSummary {
        val allPlanes = session.getAllTrackables(Plane::class.java)
        var horizontal = 0
        var vertical = 0
        val active = ArrayList<Plane>(allPlanes.size)

        for (plane in allPlanes) {
            if (plane.trackingState != TrackingState.TRACKING) continue
            if (plane.subsumedBy != null) continue
            if (plane.type == Plane.Type.HORIZONTAL_DOWNWARD_FACING) continue
            active.add(plane)
            when (plane.type) {
                Plane.Type.HORIZONTAL_UPWARD_FACING -> horizontal++
                Plane.Type.VERTICAL -> vertical++
                else -> Unit
            }
        }
        return PlaneSummary(
            horizontalUpwardCount = horizontal,
            verticalCount = vertical,
            trackingPlanes = active
        )
    }

    /**
     * Performs a screen-space hit test at ([screenX], [screenY]) and chooses the best surface hit,
     * prioritizing upward horizontal planes so life-size standing placement prefers the floor.
     */
    fun hitTestPreferredSurface(
        frame: Frame,
        screenX: Float,
        screenY: Float,
        allowVerticalFallback: Boolean = false
    ): SurfaceHit? {
        if (frame.camera.trackingState != TrackingState.TRACKING) return null
        val hits = frame.hitTest(screenX, screenY)
        if (hits.isEmpty()) return null

        var bestHorizontal: SurfaceHit? = null
        var bestVertical: SurfaceHit? = null

        for (hit in hits) {
            val trackable = hit.trackable
            if (trackable !is Plane) continue
            if (trackable.trackingState != TrackingState.TRACKING) continue
            if (!trackable.isPoseInPolygon(hit.hitPose)) continue

            when (trackable.type) {
                Plane.Type.HORIZONTAL_UPWARD_FACING -> {
                    if (bestHorizontal == null) {
                        val cameraY = frame.camera.pose.ty()
                        val dy = cameraY - hit.hitPose.ty()
                        val type = if (dy >= FLOOR_DROP_THRESHOLD_M) {
                            EnvironmentSurfaceType.FLOOR_HORIZONTAL
                        } else {
                            EnvironmentSurfaceType.ELEVATED_HORIZONTAL
                        }
                        bestHorizontal = SurfaceHit(hit, trackable, type, hit.hitPose)
                    }
                }
                Plane.Type.VERTICAL -> {
                    if (allowVerticalFallback && bestVertical == null) {
                        bestVertical = SurfaceHit(
                            hit,
                            trackable,
                            EnvironmentSurfaceType.VERTICAL_WALL,
                            hit.hitPose
                        )
                    }
                }
                else -> Unit
            }
        }
        return bestHorizontal ?: bestVertical
    }

    private companion object {
        // Handheld phone is typically > 0.75m above floor level; lower deltas usually indicate a table.
        const val FLOOR_DROP_THRESHOLD_M = 0.68f
    }
}
