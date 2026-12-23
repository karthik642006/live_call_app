package com.example.core.ar

import com.example.core.segmentation.SegmentationWebRTCAdapter
import com.example.core.webrtc.WebRtcConnectionMetrics
import com.example.core.webrtc.WebRtcEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.VideoTrack

/**
 * Coordinates WebRTC DataChannel AR synchronization (`ar_state` / `ar_ack`),
 * rear-camera hardware arbitration (pausing local WebRTC camera capture while ARCore owns it),
 * and live `RTCStatsReport` network bandwidth/RTT telemetry.
 */
class WebRTCIntegrationManager(
    private val webRtcEngine: WebRtcEngine,
    private val segmentationAdapter: SegmentationWebRTCAdapter,
    private val rendererAdapter: SegmentationRendererAdapter,
    private val scope: CoroutineScope
) {
    private val _networkKbps = MutableStateFlow(0)
    val networkKbps: StateFlow<Int> = _networkKbps.asStateFlow()

    private val _rttMs = MutableStateFlow(0f)
    val rttMs: StateFlow<Float> = _rttMs.asStateFlow()

    private var statsJob: Job? = null
    private var prevBytesReceived = 0L
    private var prevStatsAtMs = 0L
    private var isLocalArActive = false

    init {
        scope.launch {
            webRtcEngine.incomingArControlMessages.collect { raw ->
                handleIncomingControlMessage(raw)
            }
        }
        scope.launch {
            webRtcEngine.isDataChannelOpen.collect { open ->
                if (open && isLocalArActive) {
                    sendArActiveSignal(true)
                }
            }
        }
    }

    fun attachRemoteVideoTrack(track: VideoTrack?) {
        rendererAdapter.attachToTrack(track)
    }

    fun enterArMode() {
        isLocalArActive = true
        rendererAdapter.isActive = true
        webRtcEngine.pauseLocalCameraForAr()
        sendArActiveSignal(true)
        startStatsPolling()
    }

    fun exitArMode() {
        isLocalArActive = false
        rendererAdapter.isActive = false
        sendArActiveSignal(false)
        webRtcEngine.resumeLocalCameraAfterAr()
        stopStatsPolling()
    }

    fun sendArActiveSignal(active: Boolean) {
        val json = JSONObject()
            .put("type", "ar_state")
            .put("active", active)
            .toString()
        webRtcEngine.sendArControlMessage(json)
    }

    private fun handleIncomingControlMessage(raw: String) {
        runCatching {
            val obj = JSONObject(raw)
            when (obj.optString("type")) {
                "ar_state" -> {
                    val active = obj.optBoolean("active", false)
                    segmentationAdapter.setArAlphaPackActive(active)
                    val ack = JSONObject()
                        .put("type", "ar_ack")
                        .put("alphaPack", active)
                        .toString()
                    webRtcEngine.sendArControlMessage(ack)
                }
                "ar_ack" -> {
                    rendererAdapter.remoteAckedPackedAlpha = obj.optBoolean("alphaPack", false)
                }
            }
        }
    }

    private fun startStatsPolling() {
        statsJob?.cancel()
        prevBytesReceived = 0L
        prevStatsAtMs = 0L
        statsJob = scope.launch {
            while (isActive && isLocalArActive) {
                val stats: WebRtcConnectionMetrics = webRtcEngine.queryConnectionMetrics()
                val now = System.currentTimeMillis()
                if (prevStatsAtMs > 0L && stats.totalBytesReceived >= prevBytesReceived) {
                    val dtSec = (now - prevStatsAtMs) / 1000f
                    if (dtSec > 0.1f) {
                        val deltaBytes = stats.totalBytesReceived - prevBytesReceived
                        val kbps = ((deltaBytes * 8f) / 1000f / dtSec).toInt().coerceAtLeast(0)
                        _networkKbps.value = kbps
                    }
                }
                prevBytesReceived = stats.totalBytesReceived
                prevStatsAtMs = now
                if (stats.rttMs > 0f) {
                    _rttMs.value = stats.rttMs
                }
                delay(1_000L)
            }
        }
    }

    private fun stopStatsPolling() {
        statsJob?.cancel()
        statsJob = null
        _networkKbps.value = 0
        _rttMs.value = 0f
    }

    fun release() {
        stopStatsPolling()
        rendererAdapter.release()
    }
}
