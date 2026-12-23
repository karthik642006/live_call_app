package com.example.core.ar

import android.app.Activity
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.VideoTrack

/**
 * Facade coordinating all Phase 4 AR telepresence modules:
 * [ARSessionManager], [PlaneDetectionManager], [EnvironmentDetectionManager],
 * [AnchorPlacementManager], [DepthOcclusionManager], [SegmentationRendererAdapter],
 * and [WebRTCIntegrationManager].
 */
class ARInteractionController(
    context: Context,
    private val webRtcIntegrationManager: WebRTCIntegrationManager,
    private val scope: CoroutineScope,
    val sessionManager: ARSessionManager = ARSessionManager(context),
    val planeDetectionManager: PlaneDetectionManager = PlaneDetectionManager(),
    val environmentDetectionManager: EnvironmentDetectionManager = EnvironmentDetectionManager(),
    val anchorPlacementManager: AnchorPlacementManager = AnchorPlacementManager(),
    val depthOcclusionManager: DepthOcclusionManager = DepthOcclusionManager(),
    val rendererAdapter: SegmentationRendererAdapter
) {
    private val _uiState = MutableStateFlow(ARUiState())
    val uiState: StateFlow<ARUiState> = _uiState.asStateFlow()

    @Volatile
    private var rendererRef: HumanARRenderer? = null

    @Volatile
    private var viewportWidthPx = 0

    @Volatile
    private var viewportHeightPx = 0

    private var telemetryLoopJob: Job? = null

    init {
        scope.launch {
            anchorPlacementManager.placementState.collect { placement ->
                _uiState.update { it.copy(placement = placement) }
            }
        }
    }

    fun attachRenderer(renderer: HumanARRenderer?) {
        rendererRef = renderer
    }

    fun onViewportChanged(widthPx: Int, heightPx: Int) {
        viewportWidthPx = widthPx
        viewportHeightPx = heightPx
    }

    fun onRemoteTrackChanged(track: VideoTrack?) {
        webRtcIntegrationManager.attachRemoteVideoTrack(track)
    }

    fun enterArMode(activity: Activity?) {
        _uiState.update {
            it.copy(
                isArModeActive = true,
                sessionStatus = ARSessionStatus.CHECKING_AVAILABILITY,
                errorMessage = null
            )
        }
        webRtcIntegrationManager.enterArMode()
        resumeArSession(activity)
        startTelemetryPump()
    }

    fun resumeArSession(activity: Activity?) {
        if (!_uiState.value.isArModeActive) return
        val outcome = sessionManager.resumeSession(activity)
        when (outcome) {
            is ARSessionManager.ResumeOutcome.Ready -> {
                depthOcclusionManager.setDeviceDepthSupport(outcome.depthSupported)
                _uiState.update {
                    it.copy(
                        sessionStatus = ARSessionStatus.TRACKING,
                        statusDetail = if (outcome.depthSupported) {
                            "ARCore + Depth occlusion ready"
                        } else {
                            "ARCore ready (hardware depth unsupported — occlusion disabled)"
                        },
                        metrics = it.metrics.copy(
                            depthOcclusionSupported = outcome.depthSupported,
                            depthOcclusionEnabledByUser = depthOcclusionManager.isDepthEnabledByUser
                        ),
                        errorMessage = null
                    )
                }
            }

            ARSessionManager.ResumeOutcome.InstallPromptShown -> {
                _uiState.update {
                    it.copy(
                        sessionStatus = ARSessionStatus.INSTALL_REQUIRED,
                        statusDetail = "Finish installing Google Play Services for AR to continue."
                    )
                }
            }

            is ARSessionManager.ResumeOutcome.Unsupported -> {
                _uiState.update {
                    it.copy(
                        sessionStatus = ARSessionStatus.UNSUPPORTED,
                        errorMessage = outcome.reason
                    )
                }
            }

            is ARSessionManager.ResumeOutcome.Error -> {
                _uiState.update {
                    it.copy(
                        sessionStatus = ARSessionStatus.ERROR,
                        errorMessage = outcome.message
                    )
                }
            }
        }
    }

    fun pauseArSession() {
        sessionManager.pauseSession()
        if (_uiState.value.isArModeActive) {
            _uiState.update {
                if (it.sessionStatus == ARSessionStatus.TRACKING) {
                    it.copy(sessionStatus = ARSessionStatus.PAUSED)
                } else {
                    it
                }
            }
        }
    }

    fun exitArMode() {
        telemetryLoopJob?.cancel()
        telemetryLoopJob = null
        anchorPlacementManager.removeAnchor()
        depthOcclusionManager.reset()
        sessionManager.closeSession()
        webRtcIntegrationManager.exitArMode()
        _uiState.value = ARUiState()
    }

    /**
     * Queues a tap placement or repositioning hit-test onto the GL render thread so ARCore
     * hit-testing runs strictly against the current [com.google.ar.core.Frame].
     */
    fun onTap(xPx: Float, yPx: Float) {
        rendererRef?.enqueueTap(xPx, yPx)
    }

    fun onDragReposition(xPx: Float, yPx: Float) {
        if (!anchorPlacementManager.placementState.value.isPlaced) return
        rendererRef?.enqueueDrag(xPx, yPx)
    }

    fun placeAtScreenCenter() {
        val cx = (viewportWidthPx * 0.5f).takeIf { it > 0f } ?: return
        val cy = (viewportHeightPx * 0.56f).takeIf { it > 0f } ?: return
        rendererRef?.enqueueTap(cx, cy)
    }

    fun onPinchScale(zoomDelta: Float) {
        anchorPlacementManager.applyScaleDelta(zoomDelta)
    }

    fun onRotateYaw(deltaDegrees: Float) {
        anchorPlacementManager.applyYawDelta(deltaDegrees)
    }

    fun setScaleFactor(scale: Float) {
        anchorPlacementManager.setScaleFactor(scale)
    }

    fun setEstimatedHeightMeters(heightMeters: Float) {
        anchorPlacementManager.setEstimatedHeightMeters(heightMeters)
    }

    fun setVerticalOffsetMeters(offsetMeters: Float) {
        anchorPlacementManager.setVerticalOffsetMeters(offsetMeters)
    }

    fun toggleFineTuningControls() {
        _uiState.update { it.copy(showFineTuningControls = !it.showFineTuningControls) }
    }

    fun toggleDepthOcclusion(enabled: Boolean) {
        depthOcclusionManager.isDepthEnabledByUser = enabled
        sessionManager.setDepthEnabled(enabled)
        _uiState.update {
            it.copy(
                metrics = it.metrics.copy(depthOcclusionEnabledByUser = enabled)
            )
        }
    }

    fun removePlacedHuman() {
        anchorPlacementManager.removeAnchor()
    }

    fun resetPlacementTransforms() {
        anchorPlacementManager.resetTransformOnly()
    }

    internal fun onEnvironmentEvaluated(env: EnvironmentTrackingState) {
        _uiState.update { it.copy(environment = env) }
    }

    private fun startTelemetryPump() {
        telemetryLoopJob?.cancel()
        telemetryLoopJob = scope.launch {
            while (isActive && _uiState.value.isArModeActive) {
                val segTel = rendererAdapter.telemetry
                val glFps = rendererRef?.measuredArFps ?: 0f
                _uiState.update { state ->
                    state.copy(
                        metrics = state.metrics.copy(
                            arRenderFps = glFps,
                            remoteVideoFps = segTel.remoteVideoFps,
                            segmentationLatencyMs = segTel.segmentationLatencyMs,
                            endToEndFrameAgeMs = segTel.endToEndFrameAgeMs,
                            networkKbps = webRtcIntegrationManager.networkKbps.value,
                            rttMs = webRtcIntegrationManager.rttMs.value,
                            isPackedAlphaTransport = segTel.isPackedAlphaTransport,
                            isLocalFallbackSegmentation = segTel.isLocalFallbackSegmentation,
                            depthOcclusionSupported = depthOcclusionManager.isDepthSupportedByDevice,
                            depthOcclusionActive = depthOcclusionManager.isDepthFrameCurrentlyActive,
                            depthOcclusionEnabledByUser = depthOcclusionManager.isDepthEnabledByUser,
                            remoteFrameWidth = segTel.frameWidth,
                            remoteFrameHeight = segTel.frameHeight
                        )
                    )
                }
                delay(250L)
            }
        }
    }

    fun release() {
        exitArMode()
        webRtcIntegrationManager.release()
    }
}
