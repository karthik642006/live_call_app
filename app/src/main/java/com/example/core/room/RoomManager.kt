package com.example.core.room

import com.example.core.signalling.RoomSession
import com.example.core.signalling.RoomStatus
import com.example.core.signalling.SignallingService
import kotlinx.coroutines.delay

enum class JoinRoomValidationError {
    INVALID_CODE,
    NOT_FOUND,
    EXPIRED,
    ALREADY_FULL
}

class RoomValidationException(
    val reason: JoinRoomValidationError,
    override val message: String
) : Exception(message)

data class CreatedRoom(
    val roomId: String,
    val callerTag: String
)

/**
 * Manages ephemeral room creation, collision checks, expiry validation, and cleanup.
 */
class RoomManager(
    private val signallingService: SignallingService
) {
    private companion object {
        const val ROOM_TTL_MILLIS = 90L * 60L * 1000L // 90 minutes TTL (within 2h Firestore rule cap)
        const val MAX_COLLISION_RETRIES = 4
        const val TERMINAL_GRACE_MILLIS = 450L
    }

    suspend fun allocateUniqueRoomCode(): Result<CreatedRoom> {
        repeat(MAX_COLLISION_RETRIES) {
            val code = RoomCodeGenerator.generate()
            val callerTag = RoomCodeGenerator.generateCallerTag()
            val existing = signallingService.getRoom(code)
            if (existing.isSuccess && existing.getOrNull() == null) {
                return Result.success(CreatedRoom(roomId = code, callerTag = callerTag))
            } else if (existing.isFailure) {
                return Result.failure(
                    existing.exceptionOrNull() ?: IllegalStateException("Failed to reach signalling service")
                )
            }
        }
        return Result.failure(IllegalStateException("Could not allocate a unique room code. Please retry."))
    }

    suspend fun createRoomWithOffer(
        roomId: String,
        callerTag: String,
        offer: com.example.core.signalling.SessionDescriptionModel
    ): Result<Unit> {
        val expiresAt = System.currentTimeMillis() + ROOM_TTL_MILLIS
        return signallingService.createRoom(roomId, callerTag, expiresAt, offer)
    }

    suspend fun createUniqueRoom(): Result<CreatedRoom> {
        repeat(MAX_COLLISION_RETRIES) {
            val code = RoomCodeGenerator.generate()
            val callerTag = RoomCodeGenerator.generateCallerTag()
            val existing = signallingService.getRoom(code)
            if (existing.isSuccess && existing.getOrNull() == null) {
                val expiresAt = System.currentTimeMillis() + ROOM_TTL_MILLIS
                val created = signallingService.createRoom(code, callerTag, expiresAt)
                if (created.isSuccess) {
                    return Result.success(CreatedRoom(roomId = code, callerTag = callerTag))
                }
            } else if (existing.isFailure) {
                return Result.failure(
                    existing.exceptionOrNull() ?: IllegalStateException("Failed to reach signalling service")
                )
            }
        }
        return Result.failure(IllegalStateException("Could not allocate a unique room code. Please retry."))
    }

    suspend fun validateRoomForJoin(rawCode: String): Result<RoomSession> {
        val code = RoomCodeGenerator.normalize(rawCode)
        if (!RoomCodeGenerator.isValid(code)) {
            return Result.failure(
                RoomValidationException(JoinRoomValidationError.INVALID_CODE, "Invalid room code format")
            )
        }
        val result = signallingService.getRoom(code)
        val session = result.getOrElse { return Result.failure(it) }
            ?: return Result.failure(
                RoomValidationException(JoinRoomValidationError.NOT_FOUND, "Call room not found")
            )

        if (session.status == RoomStatus.ENDED || session.status == RoomStatus.REJECTED) {
            return Result.failure(
                RoomValidationException(JoinRoomValidationError.NOT_FOUND, "Call has already ended")
            )
        }
        if (session.isExpired()) {
            signallingService.deleteRoomData(code)
            return Result.failure(
                RoomValidationException(JoinRoomValidationError.EXPIRED, "Room code has expired")
            )
        }
        if (session.status != RoomStatus.WAITING || session.receiverToken != null || session.answer != null) {
            return Result.failure(
                RoomValidationException(JoinRoomValidationError.ALREADY_FULL, "Room already has a participant")
            )
        }
        return Result.success(session)
    }

    /**
     * Marks the room ENDED briefly so the remote peer listener observes termination immediately,
     * then deletes the room document and all temporary ICE candidate subcollections.
     */
    suspend fun terminateAndCleanupRoom(roomId: String) {
        signallingService.updateStatus(roomId, RoomStatus.ENDED)
        delay(TERMINAL_GRACE_MILLIS)
        signallingService.deleteRoomData(roomId)
    }

    suspend fun rejectAndCleanupRoom(roomId: String, receiverToken: String) {
        signallingService.rejectCall(roomId, receiverToken)
        delay(TERMINAL_GRACE_MILLIS)
        signallingService.deleteRoomData(roomId)
    }

    suspend fun deleteRoomImmediately(roomId: String) {
        signallingService.deleteRoomData(roomId)
    }
}
