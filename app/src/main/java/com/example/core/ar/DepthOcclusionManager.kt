package com.example.core.ar

import com.google.ar.core.Frame
import com.google.ar.core.exceptions.NotYetAvailableException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Manages optional hardware-supported ARCore Depth API acquisition for real-world occlusion.
 *
 * When supported (`Session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)`), acquires the 16-bit
 * depth image (`DEPTH16`) each frame inside `.use {}`, packs it into a GL_LUMINANCE_ALPHA buffer,
 * and exposes live depth availability so the UI truthfully reports active occlusion vs fallback.
 */
class DepthOcclusionManager {

    data class DepthFrameSnapshot(
        val width: Int,
        val height: Int,
        val depth16Buffer: ByteBuffer,
        val version: Long
    )

    private val lock = Any()
    private var packedDepthBuffer: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    private var depthWidth = 0
    private var depthHeight = 0
    private var depthTimestampNs = -1L
    private var depthVersion = 0L

    @Volatile
    var isDepthSupportedByDevice: Boolean = false
        private set

    @Volatile
    var isDepthEnabledByUser: Boolean = true

    @Volatile
    var isDepthFrameCurrentlyActive: Boolean = false
        private set

    fun setDeviceDepthSupport(supported: Boolean) {
        isDepthSupportedByDevice = supported
        if (!supported) {
            isDepthFrameCurrentlyActive = false
        }
    }

    fun updateFromFrame(frame: Frame) {
        if (!isDepthSupportedByDevice || !isDepthEnabledByUser) {
            isDepthFrameCurrentlyActive = false
            return
        }

        try {
            frame.acquireDepthImage16Bits().use { depthImage ->
                val ts = depthImage.timestamp
                if (ts == depthTimestampNs && depthWidth == depthImage.width && depthHeight == depthImage.height) {
                    isDepthFrameCurrentlyActive = true
                    return
                }

                val plane = depthImage.planes[0]
                val w = depthImage.width
                val h = depthImage.height
                val rowStride = plane.rowStride
                val pixelStride = plane.pixelStride
                val srcBuf = plane.buffer.order(ByteOrder.LITTLE_ENDIAN)

                synchronized(lock) {
                    val needed = w * h * 2
                    if (packedDepthBuffer.capacity() < needed) {
                        packedDepthBuffer = ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
                    }
                    packedDepthBuffer.clear()

                    if (pixelStride == 2 && rowStride == w * 2) {
                        srcBuf.rewind()
                        packedDepthBuffer.put(srcBuf)
                    } else {
                        for (y in 0 until h) {
                            val rowBase = y * rowStride
                            for (x in 0 until w) {
                                val offset = rowBase + x * pixelStride
                                packedDepthBuffer.put(srcBuf.get(offset))
                                packedDepthBuffer.put(srcBuf.get(offset + 1))
                            }
                        }
                    }

                    packedDepthBuffer.flip()
                    depthWidth = w
                    depthHeight = h
                    depthTimestampNs = ts
                    depthVersion++
                }
                isDepthFrameCurrentlyActive = true
            }
        } catch (_: NotYetAvailableException) {
            // Normal during initial depth warmup frames.
            isDepthFrameCurrentlyActive = depthVersion > 0L
        } catch (_: Throwable) {
            isDepthFrameCurrentlyActive = false
        }
    }

    fun latestSnapshot(): DepthFrameSnapshot? = synchronized(lock) {
        if (!isDepthSupportedByDevice || !isDepthEnabledByUser || depthWidth <= 0 || depthHeight <= 0) {
            return null
        }
        return DepthFrameSnapshot(
            width = depthWidth,
            height = depthHeight,
            depth16Buffer = packedDepthBuffer.duplicate().order(ByteOrder.nativeOrder()).apply { rewind() },
            version = depthVersion
        )
    }

    fun reset() = synchronized(lock) {
        depthWidth = 0
        depthHeight = 0
        depthTimestampNs = -1L
        isDepthFrameCurrentlyActive = false
    }
}
