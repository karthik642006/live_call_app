package com.example.core.segmentation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader

/**
 * Composites the isolated human foreground over either:
 * - Mode B (Background Removed): true per-pixel RGBA alpha bitmap for preview + dark studio void for WebRTC I420
 * - Mode C (Custom Background): composited over a cached custom background bitmap for both preview & WebRTC
 */
class ForegroundRenderer {

    data class RenderOutput(
        val width: Int,
        val height: Int,
        val webrtcCompositeArgb: IntArray,
        val previewBitmap: Bitmap
    )

    private var cachedWidth = 0
    private var cachedHeight = 0
    private var cachedPreset: CustomBackgroundPreset? = null

    private var webrtcCompositeArgb = IntArray(0)
    private var previewArgb = IntArray(0)
    private var backgroundArgb = IntArray(0)

    // Triple-buffered preview bitmaps so UI/RenderThread readers never collide with the camera thread.
    private var previewBitmaps = arrayOfNulls<Bitmap>(3)
    private var activePreviewIndex = 0

    @Synchronized
    fun render(
        fgArgb: IntArray,
        width: Int,
        height: Int,
        mask: FloatArray?,
        maskWidth: Int,
        maskHeight: Int,
        mode: SegmentationRenderMode,
        preset: CustomBackgroundPreset
    ): RenderOutput {
        val total = width * height
        ensureBuffers(width, height, preset)

        val nextBitmapIdx = (activePreviewIndex + 1) % previewBitmaps.size
        val outBitmap = previewBitmaps[nextBitmapIdx]
            ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                previewBitmaps[nextBitmapIdx] = it
            }

        if (mask == null || maskWidth <= 0 || maskHeight <= 0 || mode == SegmentationRenderMode.ORIGINAL) {
            System.arraycopy(fgArgb, 0, webrtcCompositeArgb, 0, total)
            outBitmap.setPixels(fgArgb, 0, width, 0, 0, width, height)
            activePreviewIndex = nextBitmapIdx
            return RenderOutput(width, height, webrtcCompositeArgb, outBitmap)
        }

        val isCustomBg = mode == SegmentationRenderMode.CUSTOM_BACKGROUND
        val scaleX = maskWidth.toFloat() / width.toFloat()
        val scaleY = maskHeight.toFloat() / height.toFloat()

        for (y in 0 until height) {
            val my = (y + 0.5f) * scaleY - 0.5f
            val y0 = my.toInt().coerceIn(0, maskHeight - 1)
            val y1 = (y0 + 1).coerceAtMost(maskHeight - 1)
            val fy = (my - y0).coerceIn(0f, 1f)
            val row0 = y0 * maskWidth
            val row1 = y1 * maskWidth
            val outRow = y * width

            for (x in 0 until width) {
                val mx = (x + 0.5f) * scaleX - 0.5f
                val x0 = mx.toInt().coerceIn(0, maskWidth - 1)
                val x1 = (x0 + 1).coerceAtMost(maskWidth - 1)
                val fx = (mx - x0).coerceIn(0f, 1f)

                val m00 = mask[row0 + x0]
                val m10 = mask[row0 + x1]
                val m01 = mask[row1 + x0]
                val m11 = mask[row1 + x1]

                val top = m00 + fx * (m10 - m00)
                val bottom = m01 + fx * (m11 - m01)
                val alphaFloat = top + fy * (bottom - top)
                val alphaInt = (alphaFloat * 255f).toInt().coerceIn(0, 255)

                val idx = outRow + x
                val fgPixel = fgArgb[idx]

                if (alphaInt >= 250) {
                    webrtcCompositeArgb[idx] = fgPixel
                    previewArgb[idx] = fgPixel
                } else if (alphaInt <= 6) {
                    val bgPixel = if (isCustomBg) backgroundArgb[idx] else STUDIO_VOID_RGB
                    webrtcCompositeArgb[idx] = bgPixel
                    previewArgb[idx] = if (isCustomBg) bgPixel else Color.TRANSPARENT
                } else {
                    val fgR = (fgPixel ushr 16) and 0xFF
                    val fgG = (fgPixel ushr 8) and 0xFF
                    val fgB = fgPixel and 0xFF

                    val bgPixel = if (isCustomBg) backgroundArgb[idx] else STUDIO_VOID_RGB
                    val bgR = (bgPixel ushr 16) and 0xFF
                    val bgG = (bgPixel ushr 8) and 0xFF
                    val bgB = bgPixel and 0xFF

                    val invA = 255 - alphaInt
                    val outR = (fgR * alphaInt + bgR * invA + 127) / 255
                    val outG = (fgG * alphaInt + bgG * invA + 127) / 255
                    val outB = (fgB * alphaInt + bgB * invA + 127) / 255
                    val composited = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
                    webrtcCompositeArgb[idx] = composited

                    previewArgb[idx] = if (isCustomBg) {
                        composited
                    } else {
                        // True alpha pixel preserved for Mode B checkerboard transparency & Phase 4 AR.
                        (alphaInt shl 24) or (fgR shl 16) or (fgG shl 8) or fgB
                    }
                }
            }
        }

        outBitmap.setPixels(previewArgb, 0, width, 0, 0, width, height)
        activePreviewIndex = nextBitmapIdx
        return RenderOutput(width, height, webrtcCompositeArgb, outBitmap)
    }

    @Synchronized
    fun release() {
        for (i in previewBitmaps.indices) {
            previewBitmaps[i]?.recycle()
            previewBitmaps[i] = null
        }
        webrtcCompositeArgb = IntArray(0)
        previewArgb = IntArray(0)
        backgroundArgb = IntArray(0)
        cachedWidth = 0
        cachedHeight = 0
        cachedPreset = null
    }

    private fun ensureBuffers(width: Int, height: Int, preset: CustomBackgroundPreset) {
        val total = width * height
        if (cachedWidth != width || cachedHeight != height) {
            cachedWidth = width
            cachedHeight = height
            webrtcCompositeArgb = IntArray(total)
            previewArgb = IntArray(total)
            backgroundArgb = IntArray(total)
            for (i in previewBitmaps.indices) {
                previewBitmaps[i]?.recycle()
                previewBitmaps[i] = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            }
            cachedPreset = null
        }

        if (cachedPreset != preset) {
            renderPresetBackground(width, height, preset, backgroundArgb)
            cachedPreset = preset
        }
    }

    private fun renderPresetBackground(
        width: Int,
        height: Int,
        preset: CustomBackgroundPreset,
        outPixels: IntArray
    ) {
        if (preset == CustomBackgroundPreset.CHROMA_GREEN) {
            outPixels.fill(Color.rgb(18, 178, 86))
            return
        }

        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val wf = width.toFloat()
        val hf = height.toFloat()

        when (preset) {
            CustomBackgroundPreset.STUDIO_OBSIDIAN -> {
                bmp.eraseColor(Color.rgb(7, 11, 20))
                paint.shader = RadialGradient(
                    wf * 0.5f,
                    hf * 0.35f,
                    maxOf(wf, hf) * 0.72f,
                    intArrayOf(Color.rgb(20, 44, 72), Color.rgb(10, 18, 34), Color.rgb(7, 11, 20)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, wf, hf, paint)
            }

            CustomBackgroundPreset.CYBER_GRID -> {
                bmp.eraseColor(Color.rgb(7, 13, 26))
                paint.shader = RadialGradient(
                    wf * 0.5f,
                    hf * 0.45f,
                    maxOf(wf, hf) * 0.65f,
                    intArrayOf(Color.argb(110, 34, 211, 238), Color.TRANSPARENT),
                    null,
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, wf, hf, paint)
                paint.shader = null
                paint.color = Color.argb(46, 34, 211, 238)
                paint.strokeWidth = maxOf(1f, wf * 0.0025f)
                val step = maxOf(24f, minOf(wf, hf) / 10f)
                var gx = 0f
                while (gx <= wf) {
                    canvas.drawLine(gx, 0f, gx, hf, paint)
                    gx += step
                }
                var gy = 0f
                while (gy <= hf) {
                    canvas.drawLine(0f, gy, wf, gy, paint)
                    gy += step
                }
            }

            CustomBackgroundPreset.NEON_HORIZON -> {
                bmp.eraseColor(Color.rgb(24, 18, 64))
                paint.shader = LinearGradient(
                    0f,
                    0f,
                    0f,
                    hf,
                    intArrayOf(Color.rgb(14, 10, 38), Color.rgb(34, 24, 86), Color.rgb(9, 86, 106)),
                    floatArrayOf(0f, 0.58f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, wf, hf, paint)
            }

            CustomBackgroundPreset.WARM_STUDIO -> {
                bmp.eraseColor(Color.rgb(34, 24, 24))
                paint.shader = RadialGradient(
                    wf * 0.5f,
                    hf * 0.42f,
                    maxOf(wf, hf) * 0.78f,
                    intArrayOf(Color.rgb(94, 60, 42), Color.rgb(42, 28, 26), Color.rgb(18, 14, 18)),
                    floatArrayOf(0f, 0.58f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, wf, hf, paint)
            }

            CustomBackgroundPreset.CHROMA_GREEN -> Unit
        }

        bmp.getPixels(outPixels, 0, width, 0, 0, width, height)
        bmp.recycle()
    }

    private companion object {
        const val STUDIO_VOID_RGB = 0xFF070B14.toInt()
    }
}
