package com.example.core.segmentation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Handles WebRTC [VideoFrame] I420 <-> upright ARGB conversion, rotation normalization,
 * aspect-ratio-preserving inference downscaling, and buffer reuse.
 */
class CameraFrameProcessor {

    data class PreparedCameraFrame(
        val width: Int,
        val height: Int,
        val argbPixels: IntArray,
        val inferenceBitmap: Bitmap
    )

    private var uprightWidth = 0
    private var uprightHeight = 0
    private var uprightArgb = IntArray(0)
    private var uprightBitmap: Bitmap? = null

    private var inferenceWidth = 0
    private var inferenceHeight = 0
    private var inferenceBitmap: Bitmap? = null
    private var inferenceCanvas: Canvas? = null
    private val srcRect = Rect()
    private val dstRect = Rect()

    /**
     * Converts an incoming WebRTC [VideoFrame] (arbitrary resolution and 0/90/180/270 rotation)
     * into an upright ARGB buffer plus an aspect-ratio-preserved inference [Bitmap].
     *
     * @param scaleDownFactor 1 for native working resolution, 2 under thermal throttling.
     */
    @Synchronized
    fun prepareFrame(
        frame: VideoFrame,
        maxInferenceSidePx: Int = 256,
        scaleDownFactor: Int = 1
    ): PreparedCameraFrame? {
        val i420 = frame.buffer.toI420() ?: return null
        try {
            val srcW = i420.width
            val srcH = i420.height
            if (srcW <= 0 || srcH <= 0) return null

            val rotation = ((frame.rotation % 360) + 360) % 360
            val swapAxes = rotation == 90 || rotation == 270
            val factor = scaleDownFactor.coerceIn(1, 2)

            // Ensure even dimensions required by JavaI420Buffer encoding later.
            val rawOutW = if (swapAxes) srcH else srcW
            val rawOutH = if (swapAxes) srcW else srcH
            val outW = ((rawOutW / factor) and 1.inv()).coerceAtLeast(2)
            val outH = ((rawOutH / factor) and 1.inv()).coerceAtLeast(2)

            ensureUprightBuffers(outW, outH)

            i420ToRotatedArgb(
                yPlane = i420.dataY,
                uPlane = i420.dataU,
                vPlane = i420.dataV,
                yStride = i420.strideY,
                uStride = i420.strideU,
                vStride = i420.strideV,
                srcWidth = srcW,
                srcHeight = srcH,
                outWidth = outW,
                outHeight = outH,
                rotationDegrees = rotation,
                step = factor,
                outArgb = uprightArgb
            )

            val fullBitmap = uprightBitmap ?: return null
            fullBitmap.setPixels(uprightArgb, 0, outW, 0, 0, outW, outH)

            val infBmp = ensureInferenceBitmap(outW, outH, maxInferenceSidePx)
            srcRect.set(0, 0, outW, outH)
            dstRect.set(0, 0, infBmp.width, infBmp.height)
            inferenceCanvas?.drawBitmap(fullBitmap, srcRect, dstRect, null)

            return PreparedCameraFrame(
                width = outW,
                height = outH,
                argbPixels = uprightArgb,
                inferenceBitmap = infBmp
            )
        } finally {
            i420.release()
        }
    }

    /**
     * Converts an upright ARGB pixel buffer into a WebRTC [JavaI420Buffer] so WebRTC encodes
     * the composited output cleanly with rotation = 0.
     */
    fun argbToI420Buffer(argb: IntArray, width: Int, height: Int): JavaI420Buffer {
        val i420 = JavaI420Buffer.allocate(width, height)
        val yBuf = i420.dataY
        val uBuf = i420.dataU
        val vBuf = i420.dataV
        val yStride = i420.strideY
        val uStride = i420.strideU
        val vStride = i420.strideV

        for (j in 0 until height) {
            val yRowOffset = j * yStride
            val uvRowIndex = j ushr 1
            val uRowOffset = uvRowIndex * uStride
            val vRowOffset = uvRowIndex * vStride
            val argbRowOffset = j * width
            val writeUvRow = (j and 1) == 0

            for (i in 0 until width) {
                val pixel = argb[argbRowOffset + i]
                val r = (pixel ushr 16) and 0xFF
                val g = (pixel ushr 8) and 0xFF
                val b = pixel and 0xFF

                val y = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                yBuf.put(yRowOffset + i, y.toByte())

                if (writeUvRow && (i and 1) == 0) {
                    val uvCol = i ushr 1
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    uBuf.put(uRowOffset + uvCol, u.toByte())
                    vBuf.put(vRowOffset + uvCol, v.toByte())
                }
            }
        }
        return i420
    }

    @Synchronized
    fun release() {
        uprightBitmap?.recycle()
        uprightBitmap = null
        inferenceBitmap?.recycle()
        inferenceBitmap = null
        inferenceCanvas = null
        uprightArgb = IntArray(0)
        uprightWidth = 0
        uprightHeight = 0
        inferenceWidth = 0
        inferenceHeight = 0
    }

    private fun ensureUprightBuffers(width: Int, height: Int) {
        if (width == uprightWidth && height == uprightHeight && uprightBitmap != null) return
        uprightWidth = width
        uprightHeight = height
        val count = width * height
        if (uprightArgb.size != count) {
            uprightArgb = IntArray(count)
        }
        uprightBitmap?.recycle()
        uprightBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    }

    private fun ensureInferenceBitmap(srcW: Int, srcH: Int, maxSide: Int): Bitmap {
        val longest = max(srcW, srcH).coerceAtLeast(1)
        val scale = maxSide.toFloat() / longest.toFloat()
        val targetW = (srcW * scale).roundToInt().coerceAtLeast(32)
        val targetH = (srcH * scale).roundToInt().coerceAtLeast(32)

        val current = inferenceBitmap
        if (current != null && inferenceWidth == targetW && inferenceHeight == targetH) {
            return current
        }
        current?.recycle()
        val created = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        inferenceBitmap = created
        inferenceWidth = targetW
        inferenceHeight = targetH
        inferenceCanvas = Canvas(created)
        return created
    }

    private fun i420ToRotatedArgb(
        yPlane: ByteBuffer,
        uPlane: ByteBuffer,
        vPlane: ByteBuffer,
        yStride: Int,
        uStride: Int,
        vStride: Int,
        srcWidth: Int,
        srcHeight: Int,
        outWidth: Int,
        outHeight: Int,
        rotationDegrees: Int,
        step: Int,
        outArgb: IntArray
    ) {
        for (oy in 0 until outHeight) {
            val outRowOffset = oy * outWidth
            for (ox in 0 until outWidth) {
                val sx: Int
                val sy: Int
                when (rotationDegrees) {
                    90 -> {
                        sx = (oy * step).coerceAtMost(srcWidth - 1)
                        sy = (srcHeight - 1 - ox * step).coerceIn(0, srcHeight - 1)
                    }
                    180 -> {
                        sx = (srcWidth - 1 - ox * step).coerceIn(0, srcWidth - 1)
                        sy = (srcHeight - 1 - oy * step).coerceIn(0, srcHeight - 1)
                    }
                    270 -> {
                        sx = (srcWidth - 1 - oy * step).coerceIn(0, srcWidth - 1)
                        sy = (ox * step).coerceAtMost(srcHeight - 1)
                    }
                    else -> {
                        sx = (ox * step).coerceAtMost(srcWidth - 1)
                        sy = (oy * step).coerceAtMost(srcHeight - 1)
                    }
                }

                val yVal = (yPlane.get(sy * yStride + sx).toInt() and 0xFF) - 16
                val uvRow = sy ushr 1
                val uvCol = sx ushr 1
                val uVal = (uPlane.get(uvRow * uStride + uvCol).toInt() and 0xFF) - 128
                val vVal = (vPlane.get(uvRow * vStride + uvCol).toInt() and 0xFF) - 128

                val yScaled = 298 * max(0, yVal)
                val r = ((yScaled + 409 * vVal + 128) shr 8).coerceIn(0, 255)
                val g = ((yScaled - 100 * uVal - 208 * vVal + 128) shr 8).coerceIn(0, 255)
                val b = ((yScaled + 516 * uVal + 128) shr 8).coerceIn(0, 255)

                outArgb[outRowOffset + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }
}
