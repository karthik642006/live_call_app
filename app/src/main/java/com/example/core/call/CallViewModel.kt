package com.example.core.call

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.core.ar.ARInteractionController
import com.example.core.ar.SegmentationRendererAdapter
import com.example.core.ar.WebRTCIntegrationManager
import com.example.core.media.AudioRouteManager
import com.example.core.room.RoomCodeGenerator
import com.example.core.room.RoomManager
import com.example.core.segmentation.CustomBackgroundPreset
import com.example.core.segmentation.HumanSegmentationEngine
import com.example.core.segmentation.SegmentationRenderMode
import com.example.core.segmentation.SegmentationWebRTCAdapter
import com.example.core.signalling.FirestoreSignallingService
import com.example.core.signalling.PeerRole
import com.example.core.webrtc.BuildConfigIceServerConfigProvider
import com.example.core.webrtc.CustomTurnSettings
import com.example.core.webrtc.RuntimeTurnPreferences
import com.example.core.webrtc.WebRtcEngine
import com.example.ui.state.CallUiState
import com.example.ui.state.HoloScreen
import com.example.ui.state.PendingPermissionAction
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.webrtc.EglBase
import org.webrtc.VideoTrack

/**
 * Top-level ViewModel wiring modular calling, WebRTC, and AI human segmentation services
 * via constructor-injected abstractions.
 */
class CallViewModel(application: Application) : AndroidViewModel(application) {

    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(
        application.getString(R.string.firestore_database_id)
    )
    private val signallingService = FirestoreSignallingService(firestore)
    private val roomManager = RoomManager(signallingService)
    private val runtimeTurnPrefs = RuntimeTurnPreferences(application)
    private val iceConfigProvider = BuildConfigIceServerConfigProvider(
        runtimeTurnPrefs = runtimeTurnPrefs
    )

    private val segmentationEngine = HumanSegmentationEngine(application)
    private val segmentationAdapter = SegmentationWebRTCAdapter(segmentationEngine)

    private val webRtcEngine = WebRtcEngine(
        context = application,
        iceServerConfigProvider = iceConfigProvider,
        localFrameProcessor = segmentationAdapter
    )
    private val audioRouteManager = AudioRouteManager(application)

    private val callManager = CallManager(
        roomManager = roomManager,
        signallingService = signallingService,
        webRtcEngine = webRtcEngine,
        audioRouteManager = audioRouteManager,
        scope = viewModelScope
    )

    private val segmentationRendererAdapter = SegmentationRendererAdapter(application)
    private val webRtcArIntegration = WebRTCIntegrationManager(
        webRtcEngine = webRtcEngine,
        segmentationAdapter = segmentationAdapter,
        rendererAdapter = segmentationRendererAdapter,
        scope = viewModelScope
    )
    val arInteractionController = ARInteractionController(
        context = application,
        webRtcIntegrationManager = webRtcArIntegration,
        scope = viewModelScope,
        rendererAdapter = segmentationRendererAdapter
    )

    private val _uiState = MutableStateFlow(
        CallUiState(
            hasRequiredPermissions = checkPermissionsGranted(),
            hasCameraPermission = checkCameraPermissionGranted(),
            turnSettings = runtimeTurnPrefs.load()
        )
    )
    val uiState: StateFlow<CallUiState> = _uiState.asStateFlow()

    val localVideoTrack: StateFlow<VideoTrack?> = callManager.localVideoTrack
    val remoteVideoTrack: StateFlow<VideoTrack?> = callManager.remoteVideoTrack
    val isFrontCamera: StateFlow<Boolean> = webRtcEngine.isFrontCamera
    val segmentationPreviewBitmap: StateFlow<Bitmap?> = segmentationAdapter.previewBitmap
    val eglBaseContext: EglBase.Context
        get() = webRtcEngine.eglBaseContext

    init {
        viewModelScope.launch {
            callManager.sessionState.collect { session ->
                _uiState.update { state ->
                    val nextScreen = resolveScreen(state.currentScreen, session)
                    if (session.phase == ConnectionPhase.ENDED ||
                        session.phase == ConnectionPhase.REJECTED ||
                        session.phase == ConnectionPhase.FAILED
                    ) {
                        arInteractionController.exitArMode()
                        segmentationAdapter.resetSession()
                    }
                    state.copy(
                        currentScreen = nextScreen,
                        session = session
                    )
                }
            }
        }
        viewModelScope.launch {
            callManager.remoteVideoTrack.collect { track ->
                arInteractionController.onRemoteTrackChanged(track)
            }
        }
        viewModelScope.launch {
            arInteractionController.uiState.collect { arUi ->
                _uiState.update { it.copy(arState = arUi) }
            }
        }
        viewModelScope.launch {
            segmentationAdapter.renderMode.collect { mode ->
                _uiState.update { it.copy(segmentationMode = mode) }
            }
        }
        viewModelScope.launch {
            segmentationAdapter.backgroundPreset.collect { preset ->
                _uiState.update { it.copy(backgroundPreset = preset) }
            }
        }
        viewModelScope.launch {
            segmentationAdapter.metrics.collect { metrics ->
                _uiState.update { it.copy(segmentationMetrics = metrics) }
            }
        }
    }

    private fun resolveScreen(current: HoloScreen, session: CallSessionState): HoloScreen {
        return when (session.phase) {
            ConnectionPhase.CREATING_CALL,
            ConnectionPhase.WAITING_FOR_RECEIVER -> HoloScreen.CreateCall

            ConnectionPhase.INCOMING_CALL,
            ConnectionPhase.ACCEPTING_CALL -> HoloScreen.IncomingCall

            ConnectionPhase.CONNECTING,
            ConnectionPhase.CONNECTED,
            ConnectionPhase.RECONNECTING -> {
                if (current == HoloScreen.ARCall) HoloScreen.ARCall else HoloScreen.ActiveCall
            }

            ConnectionPhase.REJECTED,
            ConnectionPhase.ENDED -> HoloScreen.CallEnded

            ConnectionPhase.FAILED -> {
                if (current == HoloScreen.ActiveCall || current == HoloScreen.CreateCall) {
                    current
                } else {
                    HoloScreen.CallEnded
                }
            }

            ConnectionPhase.JOINING_CALL -> HoloScreen.JoinRoom

            ConnectionPhase.IDLE -> {
                when (current) {
                    HoloScreen.JoinRoom,
                    HoloScreen.SegmentationPreview -> current
                    else -> HoloScreen.Home
                }
            }
        }
    }

    fun refreshPermissions() {
        val allGranted = checkPermissionsGranted()
        val cameraGranted = checkCameraPermissionGranted()
        _uiState.update {
            it.copy(
                hasRequiredPermissions = allGranted,
                hasCameraPermission = cameraGranted,
                showPermissionRationale = if (allGranted) false else it.showPermissionRationale,
                permissionPermanentlyDenied = if (allGranted) false else it.permissionPermanentlyDenied
            )
        }
    }

    fun onPermissionResult(
        cameraGranted: Boolean,
        audioGranted: Boolean,
        permanentlyDenied: Boolean
    ) {
        val allGranted = cameraGranted && audioGranted
        val pending = _uiState.value.pendingPermissionAction
        val satisfiedForPending = when (pending) {
            PendingPermissionAction.OPEN_SEGMENTATION_PREVIEW -> cameraGranted
            PendingPermissionAction.CREATE_CALL,
            PendingPermissionAction.ACCEPT_INCOMING_CALL -> allGranted
            null -> allGranted
        }

        _uiState.update {
            it.copy(
                hasRequiredPermissions = allGranted,
                hasCameraPermission = cameraGranted,
                pendingPermissionAction = null,
                showPermissionRationale = !satisfiedForPending,
                permissionPermanentlyDenied = !satisfiedForPending && permanentlyDenied
            )
        }
        if (satisfiedForPending) {
            when (pending) {
                PendingPermissionAction.CREATE_CALL -> startCreateCall()
                PendingPermissionAction.ACCEPT_INCOMING_CALL -> submitAcceptIncomingCall()
                PendingPermissionAction.OPEN_SEGMENTATION_PREVIEW -> openSegmentationPreview()
                null -> Unit
            }
        }
    }

    fun dismissPermissionPrompt() {
        _uiState.update {
            it.copy(
                pendingPermissionAction = null,
                showPermissionRationale = false
            )
        }
    }

    fun requestCreateCall(requestRuntimePermissions: () -> Unit) {
        if (checkPermissionsGranted()) {
            _uiState.update { it.copy(hasRequiredPermissions = true, hasCameraPermission = true) }
            startCreateCall()
        } else {
            _uiState.update {
                it.copy(
                    pendingPermissionAction = PendingPermissionAction.CREATE_CALL,
                    showPermissionRationale = true
                )
            }
            requestRuntimePermissions()
        }
    }

    fun requestOpenSegmentationPreview(requestCameraPermission: () -> Unit) {
        if (checkCameraPermissionGranted()) {
            _uiState.update { it.copy(hasCameraPermission = true) }
            openSegmentationPreview()
        } else {
            _uiState.update {
                it.copy(
                    pendingPermissionAction = PendingPermissionAction.OPEN_SEGMENTATION_PREVIEW,
                    showPermissionRationale = true
                )
            }
            requestCameraPermission()
        }
    }

    private fun openSegmentationPreview() {
        segmentationAdapter.resetSession()
        val result = webRtcEngine.startPreviewOnly()
        _uiState.update {
            it.copy(
                currentScreen = HoloScreen.SegmentationPreview,
                session = it.session.copy(
                    errorMessage = result.exceptionOrNull()?.localizedMessage
                )
            )
        }
    }

    fun closeSegmentationPreview() {
        webRtcEngine.closeCall()
        segmentationAdapter.resetSession()
        _uiState.update {
            it.copy(
                currentScreen = HoloScreen.Home,
                session = it.session.copy(errorMessage = null)
            )
        }
    }

    fun setSegmentationMode(mode: SegmentationRenderMode) {
        segmentationAdapter.setRenderMode(mode)
    }

    fun setBackgroundPreset(preset: CustomBackgroundPreset) {
        segmentationAdapter.setBackgroundPreset(preset)
        if (_uiState.value.segmentationMode != SegmentationRenderMode.CUSTOM_BACKGROUND) {
            segmentationAdapter.setRenderMode(SegmentationRenderMode.CUSTOM_BACKGROUND)
        }
    }

    fun resetToNormalVideoMode() {
        segmentationAdapter.setRenderMode(SegmentationRenderMode.ORIGINAL)
    }

    fun openNetworkSettings() {
        _uiState.update {
            it.copy(
                turnSettings = runtimeTurnPrefs.load(),
                showNetworkSettingsDialog = true
            )
        }
    }

    fun dismissNetworkSettings() {
        _uiState.update { it.copy(showNetworkSettingsDialog = false) }
    }

    fun saveTurnSettings(turnUrl: String, username: String, credential: String) {
        val updated = CustomTurnSettings(
            turnUrl = turnUrl.trim(),
            username = username.trim(),
            credential = credential.trim()
        )
        if (updated.isConfigured) {
            runtimeTurnPrefs.save(updated)
        } else {
            runtimeTurnPrefs.clear()
        }
        callManager.refreshIceConfigState()
        _uiState.update {
            it.copy(
                turnSettings = runtimeTurnPrefs.load(),
                showNetworkSettingsDialog = false
            )
        }
    }

    fun clearTurnSettings() {
        runtimeTurnPrefs.clear()
        callManager.refreshIceConfigState()
        _uiState.update {
            it.copy(
                turnSettings = CustomTurnSettings(),
                showNetworkSettingsDialog = false
            )
        }
    }

    fun openJoinCallScreen() {
        callManager.clearValidationError()
        _uiState.update {
            it.copy(
                currentScreen = HoloScreen.JoinRoom,
                joinCodeInput = "",
                session = it.session.copy(validationError = null, errorMessage = null)
            )
        }
    }

    fun onJoinCodeChanged(raw: String) {
        val normalized = RoomCodeGenerator.normalize(raw)
        callManager.clearValidationError()
        _uiState.update { it.copy(joinCodeInput = normalized) }
    }

    fun submitJoinCall() {
        val code = _uiState.value.joinCodeInput
        viewModelScope.launch {
            callManager.joinCallAsIncoming(code)
        }
    }

    fun requestAcceptIncomingCall(requestRuntimePermissions: () -> Unit) {
        if (checkPermissionsGranted()) {
            _uiState.update { it.copy(hasRequiredPermissions = true, hasCameraPermission = true) }
            submitAcceptIncomingCall()
        } else {
            _uiState.update {
                it.copy(
                    pendingPermissionAction = PendingPermissionAction.ACCEPT_INCOMING_CALL,
                    showPermissionRationale = true
                )
            }
            requestRuntimePermissions()
        }
    }

    fun rejectIncomingCall() {
        viewModelScope.launch {
            callManager.rejectIncomingCall()
        }
    }

    private fun startCreateCall() {
        viewModelScope.launch {
            callManager.createCallAndWait()
        }
    }

    private fun submitAcceptIncomingCall() {
        viewModelScope.launch {
            callManager.acceptIncomingCall()
        }
    }

    fun cancelWaitingRoom() {
        viewModelScope.launch {
            callManager.cancelWaitingRoom()
        }
    }

    fun toggleMute() = callManager.toggleMute()
    fun toggleCamera() = callManager.toggleCamera()
    fun switchCamera() {
        segmentationAdapter.resetSession()
        callManager.switchCamera()
    }
    fun toggleSpeaker() = callManager.toggleSpeaker()

    fun enterArMode(activity: Activity?) {
        arInteractionController.enterArMode(activity)
        _uiState.update { it.copy(currentScreen = HoloScreen.ARCall) }
    }

    fun exitArMode() {
        arInteractionController.exitArMode()
        _uiState.update { state ->
            val phase = state.session.phase
            val target = if (phase == ConnectionPhase.CONNECTED ||
                phase == ConnectionPhase.CONNECTING ||
                phase == ConnectionPhase.RECONNECTING
            ) {
                HoloScreen.ActiveCall
            } else {
                HoloScreen.Home
            }
            state.copy(currentScreen = target)
        }
    }

    fun endCall() {
        arInteractionController.exitArMode()
        viewModelScope.launch {
            callManager.endCall()
        }
    }

    fun navigateHome() {
        val current = _uiState.value.currentScreen
        if (current == HoloScreen.SegmentationPreview) {
            closeSegmentationPreview()
            return
        }
        val phase = _uiState.value.session.phase
        when (phase) {
            ConnectionPhase.WAITING_FOR_RECEIVER,
            ConnectionPhase.CREATING_CALL -> cancelWaitingRoom()

            ConnectionPhase.INCOMING_CALL -> rejectIncomingCall()

            ConnectionPhase.ACCEPTING_CALL,
            ConnectionPhase.CONNECTED,
            ConnectionPhase.CONNECTING,
            ConnectionPhase.RECONNECTING -> endCall()

            else -> {
                callManager.returnToHome()
                segmentationAdapter.resetSession()
                _uiState.update {
                    it.copy(
                        currentScreen = HoloScreen.Home,
                        joinCodeInput = ""
                    )
                }
            }
        }
    }

    fun retryAfterFailure() {
        val lastRole = _uiState.value.session.role
        val lastCode = _uiState.value.joinCodeInput.ifBlank { _uiState.value.session.roomId.orEmpty() }
        if (lastRole == PeerRole.CALLER) {
            startCreateCall()
        } else if (RoomCodeGenerator.isValid(lastCode)) {
            _uiState.update { it.copy(joinCodeInput = lastCode) }
            submitJoinCall()
        } else {
            navigateHome()
        }
    }

    private fun checkCameraPermissionGranted(): Boolean {
        val ctx = getApplication<Application>()
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun checkPermissionsGranted(): Boolean {
        val ctx = getApplication<Application>()
        val cameraGranted = checkCameraPermissionGranted()
        val audioGranted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        return cameraGranted && audioGranted
    }

    override fun onCleared() {
        super.onCleared()
        arInteractionController.release()
        callManager.destroy()
        segmentationAdapter.release()
    }
}
