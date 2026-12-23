package com.example.core.call

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.core.media.AudioRouteManager
import com.example.core.room.RoomCodeGenerator
import com.example.core.room.RoomManager
import com.example.core.signalling.FirestoreSignallingService
import com.example.core.signalling.PeerRole
import com.example.core.webrtc.BuildConfigIceServerConfigProvider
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
 * Top-level ViewModel wiring modular services via constructor-injected abstractions.
 * Uses the named Firestore database ID from R.string.firestore_database_id.
 */
class CallViewModel(application: Application) : AndroidViewModel(application) {

    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(
        application.getString(R.string.firestore_database_id)
    )
    private val signallingService = FirestoreSignallingService(firestore)
    private val roomManager = RoomManager(signallingService)
    private val iceConfigProvider = BuildConfigIceServerConfigProvider()
    private val webRtcEngine = WebRtcEngine(application, iceConfigProvider)
    private val audioRouteManager = AudioRouteManager(application)

    private val callManager = CallManager(
        roomManager = roomManager,
        signallingService = signallingService,
        webRtcEngine = webRtcEngine,
        audioRouteManager = audioRouteManager,
        scope = viewModelScope
    )

    private val _uiState = MutableStateFlow(
        CallUiState(hasRequiredPermissions = checkPermissionsGranted())
    )
    val uiState: StateFlow<CallUiState> = _uiState.asStateFlow()

    val localVideoTrack: StateFlow<VideoTrack?> = callManager.localVideoTrack
    val remoteVideoTrack: StateFlow<VideoTrack?> = callManager.remoteVideoTrack
    val eglBaseContext: EglBase.Context
        get() = webRtcEngine.eglBaseContext

    init {
        viewModelScope.launch {
            callManager.sessionState.collect { session ->
                _uiState.update { state ->
                    val nextScreen = resolveScreen(state.currentScreen, session)
                    state.copy(
                        currentScreen = nextScreen,
                        session = session
                    )
                }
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
            ConnectionPhase.RECONNECTING -> HoloScreen.ActiveCall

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
                if (current == HoloScreen.JoinRoom) HoloScreen.JoinRoom else HoloScreen.Home
            }
        }
    }

    fun refreshPermissions() {
        val granted = checkPermissionsGranted()
        _uiState.update {
            it.copy(
                hasRequiredPermissions = granted,
                showPermissionRationale = if (granted) false else it.showPermissionRationale,
                permissionPermanentlyDenied = if (granted) false else it.permissionPermanentlyDenied
            )
        }
    }

    fun onPermissionResult(granted: Boolean, permanentlyDenied: Boolean) {
        val pending = _uiState.value.pendingPermissionAction
        _uiState.update {
            it.copy(
                hasRequiredPermissions = granted,
                pendingPermissionAction = null,
                showPermissionRationale = !granted,
                permissionPermanentlyDenied = !granted && permanentlyDenied
            )
        }
        if (granted) {
            when (pending) {
                PendingPermissionAction.CREATE_CALL -> startCreateCall()
                PendingPermissionAction.ACCEPT_INCOMING_CALL -> submitAcceptIncomingCall()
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
            _uiState.update { it.copy(hasRequiredPermissions = true) }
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
            _uiState.update { it.copy(hasRequiredPermissions = true) }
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
    fun switchCamera() = callManager.switchCamera()
    fun toggleSpeaker() = callManager.toggleSpeaker()

    fun endCall() {
        viewModelScope.launch {
            callManager.endCall()
        }
    }

    fun navigateHome() {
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

    private fun checkPermissionsGranted(): Boolean {
        val ctx = getApplication<Application>()
        val cameraGranted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val audioGranted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        return cameraGranted && audioGranted
    }

    override fun onCleared() {
        super.onCleared()
        callManager.destroy()
    }
}
