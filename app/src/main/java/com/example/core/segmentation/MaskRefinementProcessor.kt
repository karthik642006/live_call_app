package com.example.core.segmentation

import kotlin.math.abs

/**
 * Pure Kotlin mask post-processor that reduces segmentation flicker and preserves
 * natural hair/shoulder edges without allocating per-frame arrays.
 */
class MaskRefinementProcessor {

    data class RefinedMaskResult(
        val mask: FloatArray,
        val width: Int,
        val height: Int,
        val foregroundCoveragePercent: Int
    )

    private var spatialBuffer = FloatArray(0)
    private var temporalBuffer = FloatArray(0)
    private var lastWidth = 0
    private var lastHeight = 0
    private var hasPreviousFrame = false

    @Synchronized
    fun refine(
        rawConfidence: FloatArray,
        width: Int,
        height: Int
    ): RefinedMaskResult {
        val total = width * height
        if (width <= 0 || height <= 0 || rawConfidence.size < total) {
            return RefinedMaskResult(FloatArray(0), 0, 0, 0)
        }

        if (total != spatialBuffer.size || width != lastWidth || height != lastHeight) {
            spatialBuffer = FloatArray(total)
            temporalBuffer = FloatArray(total)
            lastWidth = width
            lastHeight = height
            hasPreviousFrame = false
        }

        // Step 1: Lightweight 3x3 tent smoothing (1-2-1 kernel) for natural edges & hole reduction
        for (y in 0 until height) {
            val rowOffset = y * width
            val yPrev = if (y > 0) (y - 1) * width else rowOffset
            val yNext = if (y < height - 1) (y + 1) * width else rowOffset

            for (x in 0 until width) {
                val xPrev = if (x > 0) x - 1 else 0
                val xNext = if (x < width - 1) x + 1 else width - 1

                val sum =
                    rawConfidence[yPrev + xPrev] +
                        2f * rawConfidence[yPrev + x] +
                        rawConfidence[yPrev + xNext] +
                        2f * rawConfidence[rowOffset + xPrev] +
                        4f * rawConfidence[rowOffset + x] +
                        2f * rawConfidence[rowOffset + xNext] +
                        rawConfidence[yNext + xPrev] +
                        2f * rawConfidence[yNext + x] +
                        rawConfidence[yNext + xNext]

                spatialBuffer[rowOffset + x] = (sum * (1f / 16f)).coerceIn(0f, 1f)
            }
        }

        // Step 2: Motion-adaptive temporal smoothing + smoothstep edge feathering
        var foregroundHits = 0
        for (i in 0 until total) {
            val rawSmoothed = spatialBuffer[i]
            val blended = if (!hasPreviousFrame) {
                rawSmoothed
            } else {
                val prev = temporalBuffer[i]
                val delta = abs(rawSmoothed - prev)
                // Respond quickly on fast body/hand motion; damp micro-jitter when steady.
                val alpha = if (delta > MOTION_THRESHOLD) FAST_TEMPORAL_ALPHA else STEADY_TEMPORAL_ALPHA
                prev + alpha * (rawSmoothed - prev)
            }

            val curved = smoothstep(EDGE_LOW, EDGE_HIGH, blended)
            temporalBuffer[i] = curved
            if (curved >= 0.5f) {
                foregroundHits++
            }
        }
        hasPreviousFrame = true

        val coveragePercent = ((foregroundHits * 100f) / total).toInt().coerceIn(0, 100)
        return RefinedMaskResult(
            mask = temporalBuffer,
            width = width,
            height = height,
            foregroundCoveragePercent = coveragePercent
        )
    }

    @Synchronized
    fun resetTemporalHistory() {
        hasPreviousFrame = false
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private companion object {
        const val MOTION_THRESHOLD = 0.28f
        const val FAST_TEMPORAL_ALPHA = 0.86f
        const val STEADY_TEMPORAL_ALPHA = 0.58f
        const val EDGE_LOW = 0.30f
        const val EDGE_HIGH = 0.72f
    }
}
