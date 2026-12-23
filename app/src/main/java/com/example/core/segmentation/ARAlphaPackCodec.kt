package com.example.core.segmentation

import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Packs and unpacks a synchronized upright human foreground + alpha mask inside a single
 * WebRTC I420 [VideoFrame] (zero RTP track skew between RGB and mask).
 *
 * Frame layout (top 2/3 color + bottom 1/3 luminance alpha):
 * - Top `w x fgH` (`fgH` divisible by 4, `w` divisible by 4): upright RGB foreground with
 *   2px foreground edge-color dilation into transparent margin so 4:2:0 chroma subsampling
 *   never bleeds dark/background fringes around hair and shoulders.
 * - Bottom `w x (fgH / 2)`: grayscale foreground confidence encoded in Y (`16..235`),
 *   neutral chroma `U = 128`, `V = 128`.
 */
object ARAlphaPackCodec {

    private const val Y_MIN = 16
    private const val Y_SPAN = 219
    private const val ALPHA_CUTOFF_DECODE = 22f
    private const val ALPHA_SPAN_DECODE = 205f
    private const val MAX_PACKED_SIDE_PX = 576

    data class UnpackedRgbaFrame(
        val width: Int,
        val height: Int,
        val rgbaBuffer: ByteBuffer,
        val usedAlphaChannel: Boolean
    )

    /**
     * Reusable packing buffers so steady-state camera frames do not allocate per frame.
     */
    class PackerScratch {
        var dilatedArgb = IntArray(0)
        var scaledArgb = IntArray(0)
        var scaledAlpha = ByteArray(0)

        fun ensureSize(fgTotal: Int) {
            if (dilatedArgb.size < fgTotal) dilatedArgb = IntArray(fgTotal)
            if (scaledArgb.size < fgTotal) scaledArgb = IntArray(fgTotal)
            if (scaledAlpha.size < fgTotal) scaledAlpha = ByteArray(fgTotal)
        }
    }

    /**
     * Reusable receiver-side unpacking buffers.
     */
    class UnpackerScratch {
        var rgbaBuffer: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())

        fun ensureCapacity(byteCount: Int): ByteBuffer {
            if (rgbaBuffer.capacity() < byteCount) {
                rgbaBuffer = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())
            }
            rgbaBuffer.clear()
            rgbaBuffer.limit(byteCount)
            return rgbaBuffer
        }
    }

    fun packForegroundAndMaskToI420(
        fgArgb: IntArray,
        srcWidth: Int,
        srcHeight: Int,
        mask: FloatArray?,
        maskWidth: Int,
        maskHeight: Int,
        scratch: PackerScratch = PackerScratch()
    ): JavaI420Buffer {
        val longest = max(srcWidth, srcHeight).coerceAtLeast(1)
        val downscale = if (longest > MAX_PACKED_SIDE_PX) {
            MAX_PACKED_SIDE_PX.toFloat() / longest.toFloat()
        } else {
            1f
        }

        // Top color height must be a multiple of 4 so bottom alphaH = fgH / 2 is even.
        val fgW = (((srcWidth * downscale).roundToInt()) and 3.inv()).coerceAtLeast(16)
        val fgH = (((srcHeight * downscale).roundToInt()) and 3.inv()).coerceAtLeast(16)
        val alphaH = fgH / 2
        val totalH = fgH + alphaH

        scratch.ensureSize(fgW * fgH)
        val scaledArgb = scratch.scaledArgb
        val dilatedArgb = scratch.dilatedArgb
        val scaledAlpha = scratch.scaledAlpha

        val hasMask = mask != null && maskWidth > 0 && maskHeight > 0
        for (y in 0 until fgH) {
            val sy = ((y + 0.5f) * srcHeight / fgH).toInt().coerceIn(0, srcHeight - 1)
            val srcRow = sy * srcWidth
            val dstRow = y * fgW

            val my = if (hasMask) ((y + 0.5f) * maskHeight / fgH - 0.5f) else 0f
            val my0 = if (hasMask) my.toInt().coerceIn(0, maskHeight - 1) else 0
            val my1 = if (hasMask) (my0 + 1).coerceAtMost(maskHeight - 1) else 0
            val fy = if (hasMask) (my - my0).coerceIn(0f, 1f) else 0f

            for (x in 0 until fgW) {
                val sx = ((x + 0.5f) * srcWidth / fgW).toInt().coerceIn(0, srcWidth - 1)
                val idx = dstRow + x
                scaledArgb[idx] = fgArgb[srcRow + sx]

                val alphaByte = if (hasMask) {
                    val mx = (x + 0.5f) * maskWidth / fgW - 0.5f
                    val mx0 = mx.toInt().coerceIn(0, maskWidth - 1)
                    val mx1 = (mx0 + 1).coerceAtMost(maskWidth - 1)
                    val fx = (mx - mx0).coerceIn(0f, 1f)

                    val m00 = mask[my0 * maskWidth + mx0]
                    val m10 = mask[my0 * maskWidth + mx1]
                    val m01 = mask[my1 * maskWidth + mx0]
                    val m11 = mask[my1 * maskWidth + mx1]
                    val top = m00 + fx * (m10 - m00)
                    val bottom = m01 + fx * (m11 - m01)
                    val a = (top + fy * (bottom - top)).coerceIn(0f, 1f)
                    (a * 255f).roundToInt().coerceIn(0, 255)
                } else {
                    255
                }
                scaledAlpha[idx] = alphaByte.toByte()
            }
        }

        // Edge-color dilation (2px radius) into low-alpha border prevents chroma subsampling halos.
        System.arraycopy(scaledArgb, 0, dilatedArgb, 0, fgW * fgH)
        for (y in 0 until fgH) {
            val row = y * fgW
            for (x in 0 until fgW) {
                val idx = row + x
                val a = scaledAlpha[idx].toInt() and 0xFF
                if (a >= 36) continue

                var sumR = 0
                var sumG = 0
                var sumB = 0
                var count = 0
                val yMin = (y - 2).coerceAtLeast(0)
                val yMax = (y + 2).coerceAtMost(fgH - 1)
                val xMin = (x - 2).coerceAtLeast(0)
                val xMax = (x + 2).coerceAtMost(fgW - 1)

                for (ny in yMin..yMax) {
                    val nRow = ny * fgW
                    for (nx in xMin..xMax) {
                        val nIdx = nRow + nx
                        val na = scaledAlpha[nIdx].toInt() and 0xFF
                        if (na >= 90) {
                            val p = scaledArgb[nIdx]
                            sumR += (p ushr 16) and 0xFF
                            sumG += (p ushr 8) and 0xFF
                            sumB += p and 0xFF
                            count++
                        }
                    }
                }

                dilatedArgb[idx] = if (count > 0) {
                    (0xFF shl 24) or ((sumR / count) shl 16) or ((sumG / count) shl 8) or (sumB / count)
                } else {
                    0xFF0A101D.toInt()
                }
            }
        }

        val i420 = JavaI420Buffer.allocate(fgW, totalH)
        packForegroundAndMaskIntoPlanes(
            dilatedArgb = dilatedArgb,
            scaledAlpha = scaledAlpha,
            fgW = fgW,
            fgH = fgH,
            alphaH = alphaH,
            yBuf = i420.dataY,
            uBuf = i420.dataU,
            vBuf = i420.dataV,
            yStride = i420.strideY,
            uStride = i420.strideU,
            vStride = i420.strideV
        )
        return i420
    }

    internal fun packForegroundAndMaskIntoPlanes(
        dilatedArgb: IntArray,
        scaledAlpha: ByteArray,
        fgW: Int,
        fgH: Int,
        alphaH: Int,
        yBuf: ByteBuffer,
        uBuf: ByteBuffer,
        vBuf: ByteBuffer,
        yStride: Int,
        uStride: Int,
        vStride: Int
    ) {
        // 1) Write top color region (fgW x fgH)
        for (j in 0 until fgH) {
            val yRowOffset = j * yStride
            val argbRowOffset = j * fgW
            val writeUvRow = (j and 1) == 0
            val uvRowIndex = j ushr 1
            val uRowOffset = uvRowIndex * uStride
            val vRowOffset = uvRowIndex * vStride

            for (i in 0 until fgW) {
                val pixel = dilatedArgb[argbRowOffset + i]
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

        // 2) Write bottom grayscale alpha strip (fgW x alphaH)
        for (by in 0 until alphaH) {
            val fy0 = (by * 2).coerceAtMost(fgH - 1)
            val fy1 = (fy0 + 1).coerceAtMost(fgH - 1)
            val yRowOffset = (fgH + by) * yStride
            val writeUvRow = (by and 1) == 0
            val uvRowIndex = (fgH + by) ushr 1
            val uRowOffset = uvRowIndex * uStride
            val vRowOffset = uvRowIndex * vStride

            for (i in 0 until fgW) {
                val a0 = scaledAlpha[fy0 * fgW + i].toInt() and 0xFF
                val a1 = scaledAlpha[fy1 * fgW + i].toInt() and 0xFF
                val avgAlpha = (a0 + a1) shr 1
                val alphaY = (Y_MIN + (avgAlpha * Y_SPAN + 127) / 255).coerceIn(0, 255)
                yBuf.put(yRowOffset + i, alphaY.toByte())

                if (writeUvRow && (i and 1) == 0) {
                    val uvCol = i ushr 1
                    uBuf.put(uRowOffset + uvCol, 128.toByte())
                    vBuf.put(vRowOffset + uvCol, 128.toByte())
                }
            }
        }
    }

    /**
     * Checks whether the bottom 1/3 strip has near-neutral chroma (`U,V ≈ 128`), confirming
     * the frame carries the grayscale alpha strip rather than a normal camera image.
     */
    fun looksLikePackedAlphaFrame(i420: VideoFrame.I420Buffer): Boolean {
        return looksLikePackedAlphaPlanes(
            w = i420.width,
            h = i420.height,
            uBuf = i420.dataU,
            vBuf = i420.dataV,
            uStride = i420.strideU,
            vStride = i420.strideV
        )
    }

    internal fun looksLikePackedAlphaPlanes(
        w: Int,
        h: Int,
        uBuf: ByteBuffer,
        vBuf: ByteBuffer,
        uStride: Int,
        vStride: Int
    ): Boolean {
        if (w < 16 || h < 24 || (h % 3) != 0) return false
        val fgH = (h * 2) / 3
        val uvStartRow = fgH ushr 1
        val uvEndRow = h ushr 1
        val uvCols = w ushr 1
        if (uvEndRow <= uvStartRow || uvCols <= 0) return false

        var samples = 0
        var totalDeviation = 0
        val rowStep = ((uvEndRow - uvStartRow) / 6).coerceAtLeast(1)
        val colStep = (uvCols / 8).coerceAtLeast(1)

        var r = uvStartRow
        while (r < uvEndRow) {
            var c = 0
            while (c < uvCols) {
                val u = (uBuf.get(r * uStride + c).toInt() and 0xFF) - 128
                val v = (vBuf.get(r * vStride + c).toInt() and 0xFF) - 128
                totalDeviation += kotlin.math.abs(u) + kotlin.math.abs(v)
                samples++
                c += colStep
            }
            r += rowStep
        }

        if (samples == 0) return false
        val avgDev = totalDeviation.toFloat() / samples.toFloat()
        return avgDev <= 14f
    }

    /**
     * Unpacks a received `AR_ALPHA_PACK` [VideoFrame] into upright `RGBA_8888` bytes ready for
     * OpenGL `glTexImage2D(GL_RGBA)`.
     */
    fun unpackToRgba(
        frame: VideoFrame,
        scratch: UnpackerScratch = UnpackerScratch()
    ): UnpackedRgbaFrame? {
        val i420 = frame.buffer.toI420() ?: return null
        try {
            return unpackPlanesToRgba(
                srcW = i420.width,
                srcH = i420.height,
                rotationDegrees = frame.rotation,
                yPlane = i420.dataY,
                uPlane = i420.dataU,
                vPlane = i420.dataV,
                yStride = i420.strideY,
                uStride = i420.strideU,
                vStride = i420.strideV,
                scratch = scratch
            )
        } finally {
            i420.release()
        }
    }

    internal fun unpackPlanesToRgba(
        srcW: Int,
        srcH: Int,
        rotationDegrees: Int,
        yPlane: ByteBuffer,
        uPlane: ByteBuffer,
        vPlane: ByteBuffer,
        yStride: Int,
        uStride: Int,
        vStride: Int,
        scratch: UnpackerScratch = UnpackerScratch()
    ): UnpackedRgbaFrame? {
        if (srcW <= 0 || srcH <= 0) return null

        val rotation = ((rotationDegrees % 360) + 360) % 360
        val swapAxes = rotation == 90 || rotation == 270
        val uprightW = if (swapAxes) srcH else srcW
        val uprightH = if (swapAxes) srcW else srcH

        val isPacked = (uprightH % 3 == 0) && looksLikePackedAlphaPlanes(
            w = srcW,
            h = srcH,
            uBuf = uPlane,
            vBuf = vPlane,
            uStride = uStride,
            vStride = vStride
        )
        val fgW = uprightW
        val fgH = if (isPacked) (uprightH * 2) / 3 else uprightH
        val alphaH = if (isPacked) uprightH - fgH else 0

        val out = scratch.ensureCapacity(fgW * fgH * 4)

        for (oy in 0 until fgH) {
            val ay = if (isPacked && alphaH > 0) {
                fgH + ((oy * alphaH) / fgH).coerceIn(0, alphaH - 1)
            } else {
                0
            }

            for (ox in 0 until fgW) {
                val sx = mapX(ox, oy, srcW, srcH, rotation)
                val sy = mapY(ox, oy, srcW, srcH, rotation)

                val yVal = (yPlane.get(sy * yStride + sx).toInt() and 0xFF) - 16
                val uvRow = sy ushr 1
                val uvCol = sx ushr 1
                val uVal = (uPlane.get(uvRow * uStride + uvCol).toInt() and 0xFF) - 128
                val vVal = (vPlane.get(uvRow * vStride + uvCol).toInt() and 0xFF) - 128

                val yScaled = 298 * max(0, yVal)
                val r = ((yScaled + 409 * vVal + 128) shr 8).coerceIn(0, 255)
                val g = ((yScaled - 100 * uVal - 208 * vVal + 128) shr 8).coerceIn(0, 255)
                val b = ((yScaled + 516 * uVal + 128) shr 8).coerceIn(0, 255)

                val a = if (isPacked) {
                    val asx = mapX(ox, ay, srcW, srcH, rotation)
                    val asy = mapY(ox, ay, srcW, srcH, rotation)
                    val alphaY = yPlane.get(asy * yStride + asx).toInt() and 0xFF
                    val normalized = ((alphaY - ALPHA_CUTOFF_DECODE) / ALPHA_SPAN_DECODE).coerceIn(0f, 1f)
                    (normalized * 255f).roundToInt().coerceIn(0, 255)
                } else {
                    255
                }

                out.put(r.toByte())
                out.put(g.toByte())
                out.put(b.toByte())
                out.put(a.toByte())
            }
        }

        out.flip()
        return UnpackedRgbaFrame(
            width = fgW,
            height = fgH,
            rgbaBuffer = out,
            usedAlphaChannel = isPacked
        )
    }

    private fun mapX(ox: Int, oy: Int, srcW: Int, srcH: Int, rotation: Int): Int = when (rotation) {
        90 -> oy.coerceIn(0, srcW - 1)
        180 -> (srcW - 1 - ox).coerceIn(0, srcW - 1)
        270 -> (srcW - 1 - oy).coerceIn(0, srcW - 1)
        else -> ox.coerceIn(0, srcW - 1)
    }

    private fun mapY(ox: Int, oy: Int, srcW: Int, srcH: Int, rotation: Int): Int = when (rotation) {
        90 -> (srcH - 1 - ox).coerceIn(0, srcH - 1)
        180 -> (srcH - 1 - oy).coerceIn(0, srcH - 1)
        270 -> ox.coerceIn(0, srcH - 1)
        else -> oy.coerceIn(0, srcH - 1)
    }
}
