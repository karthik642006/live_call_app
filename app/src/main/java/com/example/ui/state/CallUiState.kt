package com.example.ui.state

import com.example.core.ar.ARUiState
import com.example.core.call.CallSessionState
import com.example.core.room.JoinRoomValidationError
import com.example.core.segmentation.CustomBackgroundPreset
import com.example.core.segmentation.SegmentationMetrics
import com.example.core.segmentation.SegmentationRenderMode
import com.example.core.webrtc.CustomTurnSettings

sealed interface HoloScreen {
    data object Home : HoloScreen
    data object JoinRoom : HoloScreen
    data object CreateCall : HoloScreen
    data object IncomingCall : HoloScreen
    data object ActiveCall : HoloScreen
    data object ARCall : HoloScreen
    data object CallEnded : HoloScreen
    data object SegmentationPreview : HoloScreen
}

data class CallUiState(
    val currentScreen: HoloScreen = HoloScreen.Home,
    val session: CallSessionState = CallSessionState(),
    val joinCodeInput: String = "",
    val hasRequiredPermissions: Boolean = false,
    val hasCameraPermission: Boolean = false,
    val pendingPermissionAction: PendingPermissionAction? = null,
    val showPermissionRationale: Boolean = false,
    val permissionPermanentlyDenied: Boolean = false,
    val segmentationMode: SegmentationRenderMode = SegmentationRenderMode.ORIGINAL,
    val backgroundPreset: CustomBackgroundPreset = CustomBackgroundPreset.STUDIO_OBSIDIAN,
    val segmentationMetrics: SegmentationMetrics = SegmentationMetrics(),
    val arState: ARUiState = ARUiState(),
    val turnSettings: CustomTurnSettings = CustomTurnSettings(),
    val showNetworkSettingsDialog: Boolean = false
) {
    val joinError: JoinRoomValidationError?
        get() = session.validationError
}

enum class PendingPermissionAction {
    CREATE_CALL,
    ACCEPT_INCOMING_CALL,
    OPEN_SEGMENTATION_PREVIEW
}
