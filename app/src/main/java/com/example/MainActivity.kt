package com.example

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.core.call.CallViewModel
import com.example.core.call.ConnectionPhase
import com.example.ui.screens.ARCallScreen
import com.example.ui.screens.CallEndedScreen
import com.example.ui.screens.CallingScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.IncomingCallScreen
import com.example.ui.screens.JoinRoomScreen
import com.example.ui.screens.NetworkSettingsDialog
import com.example.ui.screens.PermissionsRationaleDialog
import com.example.ui.screens.SegmentationPreviewScreen
import com.example.ui.screens.WaitingRoomScreen
import com.example.ui.state.HoloScreen
import com.example.ui.state.PendingPermissionAction
import com.example.ui.theme.HoloCallTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            HoloCallTheme {
                val viewModel: CallViewModel = viewModel()
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val localTrack by viewModel.localVideoTrack.collectAsStateWithLifecycle()
                val remoteTrack by viewModel.remoteVideoTrack.collectAsStateWithLifecycle()
                val isFrontCamera by viewModel.isFrontCamera.collectAsStateWithLifecycle()
                val previewBitmap by viewModel.segmentationPreviewBitmap.collectAsStateWithLifecycle()

                val requiredCallPermissions = arrayOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO
                )

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { results ->
                    val camGranted = results[Manifest.permission.CAMERA] == true || uiState.hasCameraPermission
                    val audioGranted = results[Manifest.permission.RECORD_AUDIO] == true || uiState.hasRequiredPermissions
                    val needed = if (uiState.pendingPermissionAction == PendingPermissionAction.OPEN_SEGMENTATION_PREVIEW) {
                        arrayOf(Manifest.permission.CAMERA)
                    } else {
                        requiredCallPermissions
                    }
                    val permanentlyDenied = needed.any { permission ->
                        results[permission] == false &&
                            !ActivityCompat.shouldShowRequestPermissionRationale(this, permission)
                    }
                    viewModel.onPermissionResult(
                        cameraGranted = camGranted,
                        audioGranted = audioGranted,
                        permanentlyDenied = permanentlyDenied
                    )
                }

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            viewModel.refreshPermissions()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                AnimatedContent(
                    targetState = uiState.currentScreen,
                    transitionSpec = {
                        fadeIn(animationSpec = tween(220)) togetherWith
                            fadeOut(animationSpec = tween(180))
                    },
                    label = "holocall_screen_transition"
                ) { screen ->
                    when (screen) {
                        HoloScreen.Home -> HomeScreen(
                            hasTurnConfigured = uiState.session.hasTurnConfigured,
                            segmentationMode = uiState.segmentationMode,
                            onCreateCallClick = {
                                viewModel.requestCreateCall {
                                    permissionLauncher.launch(requiredCallPermissions)
                                }
                            },
                            onJoinCallClick = { viewModel.openJoinCallScreen() },
                            onOpenSegmentationPreview = {
                                viewModel.requestOpenSegmentationPreview {
                                    permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                                }
                            },
                            onOpenNetworkSettings = viewModel::openNetworkSettings
                        )

                        HoloScreen.SegmentationPreview -> SegmentationPreviewScreen(
                            localVideoTrack = localTrack,
                            previewBitmap = previewBitmap,
                            eglBaseContext = viewModel.eglBaseContext,
                            isFrontCamera = isFrontCamera,
                            mode = uiState.segmentationMode,
                            backgroundPreset = uiState.backgroundPreset,
                            metrics = uiState.segmentationMetrics,
                            errorMessage = uiState.session.errorMessage,
                            onSelectMode = viewModel::setSegmentationMode,
                            onSelectPreset = viewModel::setBackgroundPreset,
                            onSwitchCamera = viewModel::switchCamera,
                            onReturnNormal = viewModel::resetToNormalVideoMode,
                            onBack = viewModel::closeSegmentationPreview
                        )

                        HoloScreen.JoinRoom -> JoinRoomScreen(
                            codeInput = uiState.joinCodeInput,
                            isJoining = uiState.session.phase == ConnectionPhase.JOINING_CALL,
                            validationError = uiState.joinError,
                            fallbackErrorMessage = uiState.session.errorMessage,
                            onCodeChanged = viewModel::onJoinCodeChanged,
                            onJoinClick = { viewModel.submitJoinCall() },
                            onBackClick = viewModel::navigateHome
                        )

                        HoloScreen.CreateCall -> WaitingRoomScreen(
                            roomId = uiState.session.roomId,
                            callerTag = uiState.session.callerTag,
                            phase = uiState.session.phase,
                            isReceiverRinging = uiState.session.isReceiverRinging,
                            errorMessage = uiState.session.errorMessage,
                            localVideoTrack = localTrack,
                            eglBaseContext = viewModel.eglBaseContext,
                            isFrontCamera = uiState.session.isFrontCamera,
                            onRetry = viewModel::retryAfterFailure,
                            onCancel = viewModel::cancelWaitingRoom
                        )

                        HoloScreen.IncomingCall -> IncomingCallScreen(
                            roomId = uiState.session.roomId,
                            callerTag = uiState.session.callerTag,
                            phase = uiState.session.phase,
                            onAccept = {
                                viewModel.requestAcceptIncomingCall {
                                    permissionLauncher.launch(requiredCallPermissions)
                                }
                            },
                            onReject = viewModel::rejectIncomingCall
                        )

                        HoloScreen.ActiveCall -> CallingScreen(
                            session = uiState.session,
                            localVideoTrack = localTrack,
                            remoteVideoTrack = remoteTrack,
                            previewBitmap = previewBitmap,
                            eglBaseContext = viewModel.eglBaseContext,
                            segmentationMode = uiState.segmentationMode,
                            backgroundPreset = uiState.backgroundPreset,
                            segmentationMetrics = uiState.segmentationMetrics,
                            onSelectSegmentationMode = viewModel::setSegmentationMode,
                            onSelectBackgroundPreset = viewModel::setBackgroundPreset,
                            onEnterAr = { viewModel.enterArMode(this@MainActivity) },
                            onToggleMute = viewModel::toggleMute,
                            onToggleCamera = viewModel::toggleCamera,
                            onSwitchCamera = viewModel::switchCamera,
                            onToggleSpeaker = viewModel::toggleSpeaker,
                            onRetry = viewModel::retryAfterFailure,
                            onEndCall = viewModel::endCall
                        )

                        HoloScreen.ARCall -> ARCallScreen(
                            session = uiState.session,
                            arState = uiState.arState,
                            arController = viewModel.arInteractionController,
                            onExitAr = viewModel::exitArMode,
                            onToggleMute = viewModel::toggleMute,
                            onToggleSpeaker = viewModel::toggleSpeaker,
                            onEndCall = viewModel::endCall
                        )

                        HoloScreen.CallEnded -> CallEndedScreen(
                            phase = uiState.session.phase,
                            reason = uiState.session.endReason ?: uiState.session.errorMessage,
                            onRetry = viewModel::retryAfterFailure,
                            onBackHome = viewModel::navigateHome,
                            onOpenNetworkSettings = viewModel::openNetworkSettings
                        )
                    }
                }

                if (uiState.showNetworkSettingsDialog) {
                    NetworkSettingsDialog(
                        initialSettings = uiState.turnSettings,
                        onSave = viewModel::saveTurnSettings,
                        onClear = viewModel::clearTurnSettings,
                        onDismiss = viewModel::dismissNetworkSettings
                    )
                }

                val missingNeededPermission =
                    if (uiState.pendingPermissionAction == PendingPermissionAction.OPEN_SEGMENTATION_PREVIEW) {
                        !uiState.hasCameraPermission
                    } else {
                        !uiState.hasRequiredPermissions
                    }
                if (uiState.showPermissionRationale && missingNeededPermission && uiState.pendingPermissionAction == null) {
                    PermissionsRationaleDialog(
                        permanentlyDenied = uiState.permissionPermanentlyDenied,
                        onRequestAgain = { permissionLauncher.launch(requiredCallPermissions) },
                        onOpenSettings = {
                            viewModel.dismissPermissionPrompt()
                            val intent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", packageName, null)
                            )
                            startActivity(intent)
                        },
                        onDismiss = viewModel::dismissPermissionPrompt
                    )
                }
            }
        }
    }
}
