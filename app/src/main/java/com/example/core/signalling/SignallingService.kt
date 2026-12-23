package com.example.core.signalling

import kotlinx.coroutines.flow.Flow

/**
 * Signalling repository abstraction.
 * Phase 2 uses [FirestoreSignallingService]; future versions can inject a WebSocket / Node.js
 * implementation behind this interface with zero changes to the WebRTC engine or UI.
 */
interface SignallingService {
    suspend fun createRoom(
        roomId: String,
        callerTag: String,
        expiresAtMillis: Long,
        offer: SessionDescriptionModel? = null
    ): Result<Unit>

    suspend fun getRoom(roomId: String): Result<RoomSession?>

    suspend fun publishOffer(roomId: String, offer: SessionDescriptionModel): Result<Unit>

    suspend fun markIncomingCall(roomId: String, receiverToken: String): Result<Unit>

    suspend fun markAcceptingCall(roomId: String, receiverToken: String): Result<Unit>

    suspend fun publishAnswer(
        roomId: String,
        receiverToken: String,
        answer: SessionDescriptionModel
    ): Result<Unit>

    suspend fun rejectCall(roomId: String, receiverToken: String): Result<Unit>

    suspend fun updateStatus(roomId: String, status: RoomStatus): Result<Unit>

    suspend fun sendIceCandidate(roomId: String, role: PeerRole, candidate: IceCandidateModel): Result<Unit>

    fun observeRoom(roomId: String): Flow<RoomSession?>
    fun observeRemoteCandidates(roomId: String, localRole: PeerRole): Flow<IceCandidateModel>

    suspend fun deleteRoomData(roomId: String): Result<Unit>
}
