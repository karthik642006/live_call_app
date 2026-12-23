package com.example

import com.example.core.segmentation.CustomBackgroundPreset
import com.example.core.segmentation.ForegroundRenderer
import com.example.core.segmentation.MaskRefinementProcessor
import com.example.core.segmentation.SegmentationRenderMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SegmentationPipelineTest {

    @Test
    fun `mask refinement suppresses flickering and computes foreground coverage`() {
        val processor = MaskRefinementProcessor()
        val width = 16
        val height = 16
        val frame1 = FloatArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            if (x in 4..11 && y in 4..11) 0.95f else 0.05f
        }

        val first = processor.refine(frame1, width, height)
        assertEquals(width, first.width)
        assertEquals(height, first.height)
        assertTrue("Expected non-zero coverage", first.foregroundCoveragePercent in 15..50)

        // Sudden single-pixel dip in the center should be damped by temporal smoothing
        val frame2 = frame1.copyOf()
        val centerIdx = 8 * width + 8
        frame2[centerIdx] = 0.25f

        val second = processor.refine(frame2, width, height)
        assertTrue(
            "Temporal smoothing should keep steady pixel above hard dropout",
            second.mask[centerIdx] > 0.45f
        )
    }

    @Test
    fun `foreground renderer preserves transparency in background removed mode and composites custom background`() {
        val renderer = ForegroundRenderer()
        val width = 8
        val height = 8
        val fgPixels = IntArray(width * height) { 0xFFFF2244.toInt() } // bright red subject
        val mask = FloatArray(width * height) { idx ->
            if (idx % width < 4) 1.0f else 0.0f // left half human, right half background
        }

        val removedOut = renderer.render(
            fgArgb = fgPixels,
            width = width,
            height = height,
            mask = mask,
            maskWidth = width,
            maskHeight = height,
            mode = SegmentationRenderMode.BACKGROUND_REMOVED,
            preset = CustomBackgroundPreset.STUDIO_OBSIDIAN
        )
        // Preview bitmap preserves true alpha: opaque on left (x=1), transparent on right (x=6)
        val leftPreviewAlpha = (removedOut.previewBitmap.getPixel(1, 4) ushr 24) and 0xFF
        val rightPreviewAlpha = (removedOut.previewBitmap.getPixel(6, 4) ushr 24) and 0xFF
        assertEquals(255, leftPreviewAlpha)
        assertEquals(0, rightPreviewAlpha)

        // Custom background mode composites opaque background (Chroma Green) on right half
        val customOut = renderer.render(
            fgArgb = fgPixels,
            width = width,
            height = height,
            mask = mask,
            maskWidth = width,
            maskHeight = height,
            mode = SegmentationRenderMode.CUSTOM_BACKGROUND,
            preset = CustomBackgroundPreset.CHROMA_GREEN
        )
        val rightCustomPixel = customOut.webrtcCompositeArgb[4 * width + 6]
        val greenChannel = (rightCustomPixel ushr 8) and 0xFF
        assertTrue("Expected green background channel on background region", greenChannel > 150)

        renderer.release()
    }
}
