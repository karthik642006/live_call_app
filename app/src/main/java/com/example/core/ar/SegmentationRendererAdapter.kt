package com.example.core.ar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import com.example.core.segmentation.ARAlphaPackCodec
import com.example.core.segmentation.HumanSegmentationEngine
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bridges WebRTC remote [VideoTrack] frames to [HumanARRenderer]'s RGBA OpenGL texture upload.
 *
 * Dual-path decoding:
 * 1. Primary (`AR_ALPHA_PACK`): Unpacks synchronized Caller RGB + Y-alpha strip via [ARAlphaPackCodec].
 * 2. Fallback: If remote frames are normal 2D video (no packed alpha strip), runs Receiver-side
 *    [HumanSegmentationEngine] on the decoded remote frame so AR still cuts out the caller.
 */
class SegmentationRendererAdapter(
    context: Context
) : VideoSink {

    data class RgbaTextureFrame(
        val width: Int,
        val height: Int,
        val buffer: ByteBuffer,
        val version: Long,
        val usedPackedAlpha: Boolean
    )

    data class ReceiverTelemetry(
        val remoteVideoFps: Float = 0f,
        val segmentationLatencyMs: Float = 0f,
        val endToEndFrameAgeMs: Long = 0L,
        val isPackedAlphaTransport: Boolean = false,
        val isLocalFallbackSegmentation: Boolean = false,
        val frameWidth: Int = 0,
        val frameHeight: Int = 0
    )

    private val appContext = context.applicationContext
    private val decodeExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HolocallArVideoDecode").apply { priority = Thread.NORM_PRIORITY + 1 }
    }

    private val unpackScratch = ARAlphaPackCodec.UnpackerScratch()
    private val isBusy = AtomicBoolean(false)
    private val isReleased = AtomicBoolean(false)
    private val bufferLock = Any()

    private var attachedTrack: VideoTrack? = null
    private var receiverFallbackEngine: HumanSegmentationEngine? = null
    private var fallbackBitmap: Bitmap? = null
    private var fallbackCanvas: Canvas? = null
    private var fallbackIntArgb = IntArray(0)
    private var fallbackOutBuffer: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())

    private var latestWidth = 0
    private var latestHeight = 0
    private var latestVersion = 0L
    private var latestUsedPacked = false
    private var latestBuffer: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())

    @Volatile
    var telemetry: ReceiverTelemetry = ReceiverTelemetry()
        private set

    @Volatile
    var isActive: Boolean = false

    @Volatile
    var remoteAckedPackedAlpha: Boolean = false

    private var lastFrameAtNs = 0L
    private var remoteFpsEma = 0f

    @Synchronized
    fun attachToTrack(track: VideoTrack?) {
        if (attachedTrack === track) return
        attachedTrack?.let { old ->
            runCatching { old.removeSink(this) }
        }
        attachedTrack = track
        if (track != null && !isReleased.get()) {
            runCatching { track.addSink(this) }
        }
    }

    @Synchronized
    fun detach() {
        attachedTrack?.let { old ->
            runCatching { old.removeSink(this) }
        }
        attachedTrack = null
        isActive = false
    }

    override fun onFrame(frame: VideoFrame) {
        if (!isActive || isReleased.get()) return
        if (!isBusy.compareAndSet(false, true)) return

        frame.retain()
        val arrivedNs = SystemClock.elapsedRealtimeNanos()
        decodeExecutor.execute {
            try {
                if (!isActive || isReleased.get()) return@execute
                val t0 = SystemClock.elapsedRealtimeNanos()
                val unpacked = ARAlphaPackCodec.unpackToRgba(frame, unpackScratch) ?: return@execute

                val nowNs = SystemClock.elapsedRealtimeNanos()
                updateRemoteFps(nowNs)

                if (unpacked.usedAlphaChannel) {
                    copyIntoLatestTexture(
                        width = unpacked.width,
                        height = unpacked.height,
                        src = unpacked.rgbaBuffer,
                        usedPacked = true
                    )
                    val decodeMs = (nowNs - t0) / 1_000_000f
                    telemetry = ReceiverTelemetry(
                        remoteVideoFps = remoteFpsEma,
                        segmentationLatencyMs = decodeMs,
                        endToEndFrameAgeMs = ((nowNs - arrivedNs) / 1_000_000L).coerceAtLeast(0L),
                        isPackedAlphaTransport = true,
                        isLocalFallbackSegmentation = false,
                        frameWidth = unpacked.width,
                        frameHeight = unpacked.height
                    )
                } else {
                    // Fallback: Remote peer sent normal 2D stream -> apply receiver-side segmentation.
                    val fallbackApplied = runReceiverFallbackSegmentation(
                        rgbaBuffer = unpacked.rgbaBuffer,
                        width = unpacked.width,
                        height = unpacked.height,
                        timestampMs = frame.timestampNs / 1_000_000L
                    )
                    val afterNs = SystemClock.elapsedRealtimeNanos()
                    val segMs = (afterNs - t0) / 1_000_000f
                    copyIntoLatestTexture(
                        width = unpacked.width,
                        height = unpacked.height,
                        src = fallbackApplied ?: unpacked.rgbaBuffer,
                        usedPacked = false
                    )
                    telemetry = ReceiverTelemetry(
                        remoteVideoFps = remoteFpsEma,
                        segmentationLatencyMs = segMs,
                        endToEndFrameAgeMs = ((afterNs - arrivedNs) / 1_000_000L).coerceAtLeast(0L),
                        isPackedAlphaTransport = false,
                        isLocalFallbackSegmentation = fallbackApplied != null,
                        frameWidth = unpacked.width,
                        frameHeight = unpacked.height
                    )
                }
            } catch (_: Throwable) {
                // Keep previous valid texture if a malformed frame arrives mid-renegotiation.
            } finally {
                frame.release()
                isBusy.set(false)
            }
        }
    }

    private fun runReceiverFallbackSegmentation(
        rgbaBuffer: ByteBuffer,
        width: Int,
        height: Int,
        timestampMs: Long
    ): ByteBuffer? {
        val engine = receiverFallbackEngine ?: HumanSegmentationEngine(appContext).also {
            receiverFallbackEngine = it
        }
        val pixelCount = width * height
        if (fallbackIntArgb.size < pixelCount) {
            fallbackIntArgb = IntArray(pixelCount)
        }

        rgbaBuffer.rewind()
        for (i in 0 until pixelCount) {
            val r = rgbaBuffer.get().toInt() and 0xFF
            val g = rgbaBuffer.get().toInt() and 0xFF
            val b = rgbaBuffer.get().toInt() and 0xFF
            rgbaBuffer.get() // original alpha (255)
            fallbackIntArgb[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val fullBmp = ensureFallbackSourceBitmap(width, height)
        fullBmp.setPixels(fallbackIntArgb, 0, width, 0, 0, width, height)

        val longest = max(width, height).coerceAtLeast(1)
        val scale = 256f / longest.toFloat()
        val infW = (width * scale).roundToInt().coerceAtLeast(32)
        val infH = (height * scale).roundToInt().coerceAtLeast(32)
        val infBmp = ensureFallbackInferenceBitmap(infW, infH)
        fallbackCanvas?.drawBitmap(fullBmp, Rect(0, 0, width, height), Rect(0, 0, infW, infH), null)

        val refined = engine.segmentBitmapForArFallback(infBmp, timestampMs) ?: return null
        val mask = refined.mask
        val mw = refined.width
        val mh = refined.height
        if (mw <= 0 || mh <= 0) return null

        val outBytes = pixelCount * 4
        if (fallbackOutBuffer.capacity() < outBytes) {
            fallbackOutBuffer = ByteBuffer.allocateDirect(outBytes).order(ByteOrder.nativeOrder())
        }
        fallbackOutBuffer.clear()

        val sxScale = mw.toFloat() / width.toFloat()
        val syScale = mh.toFloat() / height.toFloat()

        for (y in 0 until height) {
            val my = (y + 0.5f) * syScale - 0.5f
            val y0 = my.toInt().coerceIn(0, mh - 1)
            val y1 = (y0 + 1).coerceAtMost(mh - 1)
            val fy = (my - y0).coerceIn(0f, 1f)
            val row = y * width
            for (x in 0 until width) {
                val mx = (x + 0.5f) * sxScale - 0.5f
                val x0 = mx.toInt().coerceIn(0, mw - 1)
                val x1 = (x0 + 1).coerceAtMost(mw - 1)
                val fx = (mx - x0).coerceIn(0f, 1f)
                val m00 = mask[y0 * mw + x0]
                val m10 = mask[y0 * mw + x1]
                val m01 = mask[y1 * mw + x0]
                val m11 = mask[y1 * mw + x1]
                val alpha = ((m00 + fx * (m10 - m00)) + fy * ((m01 + fx * (m11 - m01)) - (m00 + fx * (m10 - m00))))
                    .coerceIn(0f, 1f)
                val aByte = (alpha * 255f).roundToInt().coerceIn(0, 255)
                val argb = fallbackIntArgb[row + x]
                fallbackOutBuffer.put(((argb ushr 16) and 0xFF).toByte())
                fallbackOutBuffer.put(((argb ushr 8) and 0xFF).toByte())
                fallbackOutBuffer.put((argb and 0xFF).toByte())
                fallbackOutBuffer.put(aByte.toByte())
            }
        }
        fallbackOutBuffer.flip()
        return fallbackOutBuffer
    }

    private var fallbackSrcBitmap: Bitmap? = null
    private var fallbackSrcW = 0
    private var fallbackSrcH = 0
    private var fallbackInfW = 0
    private var fallbackInfH = 0

    private fun ensureFallbackSourceBitmap(w: Int, h: Int): Bitmap {
        val existing = fallbackSrcBitmap
        if (existing != null && fallbackSrcW == w && fallbackSrcH == h) return existing
        existing?.recycle()
        fallbackSrcW = w
        fallbackSrcH = h
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { fallbackSrcBitmap = it }
    }

    private fun ensureFallbackInferenceBitmap(w: Int, h: Int): Bitmap {
        val existing = fallbackBitmap
        if (existing != null && fallbackInfW == w && fallbackInfH == h) return existing
        existing?.recycle()
        fallbackInfW = w
        fallbackInfH = h
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            fallbackBitmap = it
            fallbackCanvas = Canvas(it)
        }
    }

    private fun copyIntoLatestTexture(
        width: Int,
        height: Int,
        src: ByteBuffer,
        usedPacked: Boolean
    ) {
        val bytes = width * height * 4
        synchronized(bufferLock) {
            if (latestBuffer.capacity() < bytes) {
                latestBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
            }
            latestBuffer.clear()
            val dup = src.duplicate()
            dup.rewind()
            dup.limit(bytes.coerceAtMost(dup.remaining()))
            latestBuffer.put(dup)
            latestBuffer.flip()
            latestWidth = width
            latestHeight = height
            latestUsedPacked = usedPacked
            latestVersion++
        }
    }

    fun acquireLatestTextureSnapshot(lastUploadedVersion: Long): RgbaTextureFrame? = synchronized(bufferLock) {
        if (latestVersion == 0L || latestVersion == lastUploadedVersion || latestWidth <= 0 || latestHeight <= 0) {
            return null
        }
        return RgbaTextureFrame(
            width = latestWidth,
            height = latestHeight,
            buffer = latestBuffer.duplicate().apply { rewind() },
            version = latestVersion,
            usedPackedAlpha = latestUsedPacked
        )
    }

    private fun updateRemoteFps(nowNs: Long) {
        if (lastFrameAtNs > 0L) {
            val deltaSec = (nowNs - lastFrameAtNs) / 1_000_000_000f
            if (deltaSec > 0f) {
                val instant = (1f / deltaSec).coerceIn(0f, 120f)
                remoteFpsEma = if (remoteFpsEma == 0f) instant else remoteFpsEma * 0.8f + instant * 0.2f
            }
        }
        lastFrameAtNs = nowNs
    }

    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        detach()
        decodeExecutor.shutdownNow()
        receiverFallbackEngine?.release()
        receiverFallbackEngine = null
        fallbackSrcBitmap?.recycle()
        fallbackSrcBitmap = null
        fallbackBitmap?.recycle()
        fallbackBitmap = null
        fallbackCanvas = null
    }
}
