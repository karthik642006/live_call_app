package com.example.ui.state

import com.example.core.call.CallSessionState
import com.example.core.room.JoinRoomValidationError

sealed interface HoloScreen {
    data object Home : HoloScreen
    data object JoinRoom : HoloScreen
    data object CreateCall : HoloScreen
    data object IncomingCall : HoloScreen
    data object ActiveCall : HoloScreen
    data object CallEnded : HoloScreen
}

data class CallUiState(
    val currentScreen: HoloScreen = HoloScreen.Home,
    val session: CallSessionState = CallSessionState(),
    val joinCodeInput: String = "",
    val hasRequiredPermissions: Boolean = false,
    val pendingPermissionAction: PendingPermissionAction? = null,
    val showPermissionRationale: Boolean = false,
    val permissionPermanentlyDenied: Boolean = false
) {
    val joinError: JoinRoomValidationError?
        get() = session.validationError
}

enum class PendingPermissionAction {
    CREATE_CALL,
    ACCEPT_INCOMING_CALL
}
