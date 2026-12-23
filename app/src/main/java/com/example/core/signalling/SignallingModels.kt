package com.example.core.signalling

/**
 * Backend-agnostic signalling models so Firestore can later be swapped for a Node.js backend
 * without changing WebRTC media transport or call orchestration logic.
 */
enum class RoomStatus(val wireValue: String) {
    WAITING("WAITING"),
    RINGING("RINGING"),
    ACCEPTING("ACCEPTING"),
    CONNECTING("CONNECTING"),
    CONNECTED("CONNECTED"),
    REJECTED("REJECTED"),
    ENDED("ENDED");

    companion object {
        fun fromWire(value: String?): RoomStatus =
            entries.firstOrNull { it.wireValue == value } ?: WAITING
    }
}

enum class PeerRole {
    CALLER,
    CALLEE
}

data class SessionDescriptionModel(
    val type: String,
    val sdp: String
)

data class IceCandidateModel(
    val id: String = "",
    val sdpMid: String? = null,
    val sdpMLineIndex: Int = 0,
    val candidate: String = ""
) {
    val fingerprint: String
        get() = "${sdpMid.orEmpty()}|$sdpMLineIndex|$candidate"
}

data class RoomSession(
    val roomId: String,
    val status: RoomStatus,
    val callerTag: String? = null,
    val receiverToken: String? = null,
    val offer: SessionDescriptionModel? = null,
    val answer: SessionDescriptionModel? = null,
    val expiresAtMillis: Long = 0L
) {
    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
        expiresAtMillis > 0L && nowMillis > expiresAtMillis
}
