package com.example

import com.example.core.ar.ARPlacementState
import com.example.core.ar.AnchorPlacementManager
import com.example.core.ar.EnvironmentDetectionManager
import com.example.core.segmentation.ARAlphaPackCodec
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ARTelepresenceTest {

    @Test
    fun `alpha pack codec round-trips synchronized foreground rgb and alpha strip`() {
        val w = 32
        val h = 32
        val alphaH = h / 2
        val totalH = h + alphaH
        val fgArgb = IntArray(w * h) { 0xFF33AAEE.toInt() } // saturated cyan-blue foreground
        val scaledAlpha = ByteArray(w * h) { idx ->
            val x = idx % w
            if (x < w / 2) 255.toByte() else 0.toByte()
        }

        val yBuf = java.nio.ByteBuffer.allocate(w * totalH)
        val uBuf = java.nio.ByteBuffer.allocate((w / 2) * (totalH / 2))
        val vBuf = java.nio.ByteBuffer.allocate((w / 2) * (totalH / 2))

        ARAlphaPackCodec.packForegroundAndMaskIntoPlanes(
            dilatedArgb = fgArgb,
            scaledAlpha = scaledAlpha,
            fgW = w,
            fgH = h,
            alphaH = alphaH,
            yBuf = yBuf,
            uBuf = uBuf,
            vBuf = vBuf,
            yStride = w,
            uStride = w / 2,
            vStride = w / 2
        )

        assertTrue(ARAlphaPackCodec.looksLikePackedAlphaPlanes(w, totalH, uBuf, vBuf, w / 2, w / 2))

        val unpacked = ARAlphaPackCodec.unpackPlanesToRgba(
            srcW = w,
            srcH = totalH,
            rotationDegrees = 0,
            yPlane = yBuf,
            uPlane = uBuf,
            vPlane = vBuf,
            yStride = w,
            uStride = w / 2,
            vStride = w / 2
        )
        assertNotNull(unpacked)
        unpacked!!
        assertTrue(unpacked.usedAlphaChannel)
        assertEquals(w, unpacked.width)
        assertEquals(h, unpacked.height)

        val buf = unpacked.rgbaBuffer
        // Sample inside opaque left half (x = 4, y = 16)
        val leftOffset = (16 * w + 4) * 4
        val leftR = buf.get(leftOffset).toInt() and 0xFF
        val leftG = buf.get(leftOffset + 1).toInt() and 0xFF
        val leftB = buf.get(leftOffset + 2).toInt() and 0xFF
        val leftA = buf.get(leftOffset + 3).toInt() and 0xFF
        assertTrue("Expected opaque foreground alpha, got $leftA", leftA >= 235)
        assertTrue("Expected blue channel preserved, got $leftB", leftB > 180)
        assertTrue("Expected green channel preserved, got $leftG", leftG > 130)
        assertTrue("Expected lower red channel, got $leftR", leftR < 90)

        // Sample inside transparent right half (x = 26, y = 16)
        val rightOffset = (16 * w + 26) * 4
        val rightA = buf.get(rightOffset + 3).toInt() and 0xFF
        assertTrue("Expected transparent background alpha, got $rightA", rightA <= 20)
    }

    @Test
    fun `alpha pack codec falls back gracefully on standard chromatic 2d video frames`() {
        val w = 24
        val h = 24
        val yBuf = java.nio.ByteBuffer.allocate(w * h)
        val uBuf = java.nio.ByteBuffer.allocate((w / 2) * (h / 2))
        val vBuf = java.nio.ByteBuffer.allocate((w / 2) * (h / 2))

        for (i in 0 until uBuf.capacity()) {
            uBuf.put(i, 40.toByte())
            vBuf.put(i, 210.toByte())
        }
        assertFalse(ARAlphaPackCodec.looksLikePackedAlphaPlanes(w, h, uBuf, vBuf, w / 2, w / 2))
        val unpacked = ARAlphaPackCodec.unpackPlanesToRgba(
            srcW = w,
            srcH = h,
            rotationDegrees = 0,
            yPlane = yBuf,
            uPlane = uBuf,
            vPlane = vBuf,
            yStride = w,
            uStride = w / 2,
            vStride = w / 2
        )
        assertNotNull(unpacked)
        assertFalse(unpacked!!.usedAlphaChannel)
    }

    @Test
    fun `anchor placement manager clamps scale, vertical offset, yaw, and resets cleanly`() {
        val manager = AnchorPlacementManager()
        assertEquals(ARPlacementState.DEFAULT_ESTIMATED_HUMAN_HEIGHT_M, manager.placementState.value.estimatedHeightMeters, 0.001f)
        assertTrue(manager.placementState.value.autoBillboardFacing)

        manager.setScaleFactor(5.0f)
        assertEquals(ARPlacementState.MAX_SCALE, manager.placementState.value.scaleFactor, 0.001f)
        manager.setScaleFactor(0.1f)
        assertEquals(ARPlacementState.MIN_SCALE, manager.placementState.value.scaleFactor, 0.001f)

        manager.setVerticalOffsetMeters(2.0f)
        assertEquals(ARPlacementState.MAX_VERTICAL_OFFSET_M, manager.placementState.value.verticalOffsetMeters, 0.001f)
        manager.setVerticalOffsetMeters(-2.0f)
        assertEquals(ARPlacementState.MIN_VERTICAL_OFFSET_M, manager.placementState.value.verticalOffsetMeters, 0.001f)

        manager.applyYawDelta(200f)
        assertEquals(-160f, manager.placementState.value.yawDegrees, 0.01f)
        assertFalse(manager.placementState.value.autoBillboardFacing)

        manager.resetTransformOnly()
        assertEquals(1.0f, manager.placementState.value.scaleFactor, 0.001f)
        assertEquals(0f, manager.placementState.value.verticalOffsetMeters, 0.001f)
        assertEquals(0f, manager.placementState.value.yawDegrees, 0.001f)
        assertTrue(manager.placementState.value.autoBillboardFacing)
    }

    @Test
    fun `environment detection manager gives clear guidance for tracking states and low light`() {
        val env = EnvironmentDetectionManager()

        val lowLight = env.resolveGuidance(
            trackingState = TrackingState.PAUSED,
            failureReason = TrackingFailureReason.INSUFFICIENT_LIGHT,
            horizontalPlanes = 0,
            verticalPlanes = 0,
            lowLight = true,
            isPlaced = false,
            reticleValid = false
        )
        assertTrue(lowLight.contains("Low light", ignoreCase = true))

        val scanning = env.resolveGuidance(
            trackingState = TrackingState.TRACKING,
            failureReason = TrackingFailureReason.NONE,
            horizontalPlanes = 0,
            verticalPlanes = 0,
            lowLight = false,
            isPlaced = false,
            reticleValid = false
        )
        assertTrue(scanning.contains("scan", ignoreCase = true))

        val ready = env.resolveGuidance(
            trackingState = TrackingState.TRACKING,
            failureReason = TrackingFailureReason.NONE,
            horizontalPlanes = 1,
            verticalPlanes = 0,
            lowLight = false,
            isPlaced = false,
            reticleValid = true
        )
        assertTrue(ready.contains("tap", ignoreCase = true))
    }
}
