package com.example.core.signalling

import android.util.Log
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.util.UUID

/**
 * Temporary Cloud Firestore signalling implementation.
 * Uses only the named database from R.string.firestore_database_id.
 * Never carries live audio/video streams—only SDP descriptions, ICE candidates, and room state.
 */
class FirestoreSignallingService(
    private val firestore: FirebaseFirestore
) : SignallingService {

    private companion object {
        const val TAG = "FirestoreSignalling"
        const val COLLECTION_ROOMS = "rooms"
        const val SUB_CALLER_CANDIDATES = "callerCandidates"
        const val SUB_CALLEE_CANDIDATES = "calleeCandidates"
        const val MAX_SDP_BYTES = 20_000
        const val MAX_CANDIDATE_BYTES = 2_048
        const val MAX_MID_BYTES = 64
        const val BATCH_DELETE_LIMIT = 400
    }

    private fun roomDoc(roomId: String) =
        firestore.collection(COLLECTION_ROOMS).document(roomId)

    private fun candidatesCollection(roomId: String, role: PeerRole) =
        roomDoc(roomId).collection(
            if (role == PeerRole.CALLER) SUB_CALLER_CANDIDATES else SUB_CALLEE_CANDIDATES
        )

    private fun remoteCandidatesCollection(roomId: String, localRole: PeerRole) =
        candidatesCollection(
            roomId = roomId,
            role = if (localRole == PeerRole.CALLER) PeerRole.CALLEE else PeerRole.CALLER
        )

    override suspend fun createRoom(
        roomId: String,
        callerTag: String,
        expiresAtMillis: Long,
        offer: SessionDescriptionModel?
    ): Result<Unit> {
        val path = "$COLLECTION_ROOMS/$roomId"
        if (offer != null && (offer.sdp.isBlank() || offer.sdp.length > MAX_SDP_BYTES)) {
            return Result.failure(IllegalArgumentException("Invalid SDP offer size"))
        }
        return runCatchingFirestore("create", path) {
            val payload = buildMap<String, Any> {
                put("roomId", roomId)
                put("callerTag", callerTag)
                put("status", RoomStatus.WAITING.wireValue)
                put("createdAt", FieldValue.serverTimestamp())
                put("updatedAt", FieldValue.serverTimestamp())
                put("expiresAt", expiresAtMillis)
                if (offer != null) {
                    put("offer", mapOf("type" to "offer", "sdp" to offer.sdp))
                }
            }
            roomDoc(roomId).set(payload).await()
        }
    }

    override suspend fun getRoom(roomId: String): Result<RoomSession?> {
        val path = "$COLLECTION_ROOMS/$roomId"
        return runCatchingFirestore("get", path) {
            val snap = roomDoc(roomId).get().await()
            if (!snap.exists()) null else snap.toRoomSession()
        }
    }

    override suspend fun publishOffer(roomId: String, offer: SessionDescriptionModel): Result<Unit> {
        val path = "$COLLECTION_ROOMS/$roomId"
        if (offer.sdp.isBlank() || offer.sdp.length > MAX_SDP_BYTES) {
            return Result.failure(IllegalArgumentException("Invalid SDP offer size"))
        }
        return runCatchingFirestore("update", path) {
            val payload = mapOf(
                "offer" to mapOf(
                    "type" to "offer",
                    "sdp" to offer.sdp
                ),
                "status" to RoomStatus.WAITING.wireValue,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            roomDoc(roomId).update(payload).await()
        }
    }

    override suspend fun markIncomingCall(roomId: String, receiverToken: String): Result<Unit> {
        val path = "$COLLECTION_ROOMS/$roomId"
        return runCatchingFirestore("update", path) {
            val payload = mapOf(
                "receiverToken" to receiverToken,
                "status" to RoomStatus.RINGING.wireValue,
                "calleeJoinedAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            roomDoc(roomId).update(payload).await()
        }
    }

    override suspend fun markAcceptingCall(roomId: String, receiverToken: String): Result<Unit> {
        val path = "$COLLECTION_ROOMS/$roomId"
        return runCatchingFirestore("update", path) {
            val payload = mapOf(
                "receiverToken" to receiverToken,
                "status" to RoomStatus.ACCEPTING.wireValue,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            roomDoc(roomId).update(payload).await()
        }
    }

    override suspend fun publishAnswer(
        roomId: String,
        receiverToken: String,
        answer: SessionDescriptionModel
    ): Result<Unit> {
        val path = "$COLLECTION_ROOMS/$roomId"
        if (answer.sdp.isBlank() || answer.sdp.length > MAX_SDP_BYTES) {
            return Result.failure(IllegalArgumentException("Invalid SDP answer size"))
        }
        return runCatchingFirestore("update", path) {
            val payload = mapOf(
                "receiverToken" to receiverToken,
                "answer" to mapOf(
                    "type" to "answer",
                    "sdp" to answer.sdp
                ),
                "status" to RoomStatus.CONNECTING.wireValue,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            roomDoc(roomId).update(payload).await()
        }
    }

    override suspend fun rejectCall(roomId: String, receiverToken: String): Result<Unit> {
        val path = "$COLLECTION_ROOMS/$roomId"
        return runCatchingFirestore("update", path) {
            val payload = mapOf(
                "receiverToken" to receiverToken,
                "status" to RoomStatus.REJECTED.wireValue,
                "rejectedAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            roomDoc(roomId).update(payload).await()
        }
    }

    override suspend fun updateStatus(roomId: String, status: RoomStatus): Result<Unit> {
        val path = "$COLLECTION_ROOMS/$roomId"
        return runCatchingFirestore("update", path) {
            val payload = mapOf(
                "status" to status.wireValue,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            roomDoc(roomId).update(payload).await()
        }
    }

    override suspend fun sendIceCandidate(
        roomId: String,
        role: PeerRole,
        candidate: IceCandidateModel
    ): Result<Unit> {
        if (candidate.candidate.isBlank() || candidate.candidate.length > MAX_CANDIDATE_BYTES) {
            return Result.failure(IllegalArgumentException("Invalid ICE candidate size"))
        }
        if (candidate.sdpMLineIndex !in 0..16) {
            return Result.failure(IllegalArgumentException("Invalid sdpMLineIndex"))
        }
        val candidateId = UUID.randomUUID().toString().replace("-", "_")
        val sub = if (role == PeerRole.CALLER) SUB_CALLER_CANDIDATES else SUB_CALLEE_CANDIDATES
        val path = "$COLLECTION_ROOMS/$roomId/$sub/$candidateId"
        return runCatchingFirestore("create", path) {
            val payload = buildMap<String, Any> {
                candidate.sdpMid?.takeIf { it.length <= MAX_MID_BYTES }?.let { put("sdpMid", it) }
                put("sdpMLineIndex", candidate.sdpMLineIndex)
                put("candidate", candidate.candidate)
                put("createdAt", FieldValue.serverTimestamp())
            }
            candidatesCollection(roomId, role).document(candidateId).set(payload).await()
        }
    }

    override fun observeRoom(roomId: String): Flow<RoomSession?> = callbackFlow {
        val path = "$COLLECTION_ROOMS/$roomId"
        val registration = roomDoc(roomId).addSnapshotListener { snapshot, error ->
            if (error != null) {
                logFirestoreError(error, "get", path)
                close(error)
                return@addSnapshotListener
            }
            if (snapshot == null || !snapshot.exists()) {
                trySend(null)
            } else {
                trySend(snapshot.toRoomSession())
            }
        }
        awaitClose { registration.remove() }
    }

    override fun observeRemoteCandidates(
        roomId: String,
        localRole: PeerRole
    ): Flow<IceCandidateModel> = callbackFlow {
        val remoteSub = if (localRole == PeerRole.CALLER) SUB_CALLEE_CANDIDATES else SUB_CALLER_CANDIDATES
        val path = "$COLLECTION_ROOMS/$roomId/$remoteSub"
        val registration = remoteCandidatesCollection(roomId, localRole)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    logFirestoreError(error, "list", path)
                    close(error)
                    return@addSnapshotListener
                }
                snapshot?.documentChanges
                    ?.filter { it.type == DocumentChange.Type.ADDED }
                    ?.forEach { change ->
                        val doc = change.document
                        val candidateStr = doc.getString("candidate") ?: return@forEach
                        val mLineIndex = (doc.get("sdpMLineIndex") as? Number)?.toInt() ?: 0
                        val sdpMid = doc.getString("sdpMid")
                        trySend(
                            IceCandidateModel(
                                id = doc.id,
                                sdpMid = sdpMid,
                                sdpMLineIndex = mLineIndex,
                                candidate = candidateStr
                            )
                        )
                    }
            }
        awaitClose { registration.remove() }
    }

    override suspend fun deleteRoomData(roomId: String): Result<Unit> {
        val path = "$COLLECTION_ROOMS/$roomId"
        return runCatchingFirestore("delete", path) {
            deleteSubcollection(roomId, SUB_CALLER_CANDIDATES)
            deleteSubcollection(roomId, SUB_CALLEE_CANDIDATES)
            try {
                roomDoc(roomId).delete().await()
            } catch (e: FirebaseFirestoreException) {
                if (e.code != FirebaseFirestoreException.Code.NOT_FOUND) throw e
            }
        }
    }

    private suspend fun deleteSubcollection(roomId: String, subcollection: String) {
        val ref = roomDoc(roomId).collection(subcollection)
        while (true) {
            val snap = ref.limit(BATCH_DELETE_LIMIT.toLong()).get().await()
            if (snap.isEmpty) break
            val batch = firestore.batch()
            snap.documents.forEach { batch.delete(it.reference) }
            batch.commit().await()
            if (snap.size() < BATCH_DELETE_LIMIT) break
        }
    }

    private fun DocumentSnapshot.toRoomSession(): RoomSession {
        val offerMap = get("offer") as? Map<*, *>
        val answerMap = get("answer") as? Map<*, *>
        val offer = offerMap?.toSdpModel()
        val answer = answerMap?.toSdpModel()
        val expiresAt = (get("expiresAt") as? Number)?.toLong() ?: 0L
        return RoomSession(
            roomId = getString("roomId") ?: id,
            status = RoomStatus.fromWire(getString("status")),
            callerTag = getString("callerTag"),
            receiverToken = getString("receiverToken"),
            offer = offer,
            answer = answer,
            expiresAtMillis = expiresAt
        )
    }

    private fun Map<*, *>.toSdpModel(): SessionDescriptionModel? {
        val type = this["type"] as? String ?: return null
        val sdp = this["sdp"] as? String ?: return null
        if (sdp.isBlank()) return null
        return SessionDescriptionModel(type = type, sdp = sdp)
    }

    private suspend fun <T> runCatchingFirestore(
        operation: String,
        path: String,
        block: suspend () -> T
    ): Result<T> {
        return try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFirestoreError(e, operation, path)
            Result.failure(e)
        }
    }

    private fun logFirestoreError(error: Throwable, operation: String, path: String) {
        val root = generateSequence(error) { it.cause }
            .firstOrNull { it is FirebaseFirestoreException }
            ?: error
        val payload = JSONObject().apply {
            put("error", root.message ?: root.toString())
            put("operationType", operation)
            put("path", path)
            put("authMode", "none_ephemeral_room_code")
        }
        Log.e(TAG, "FirestoreError: $payload")
    }
}
