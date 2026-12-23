package com.example.core.call

import android.util.Log
import com.example.core.media.AudioRouteManager
import com.example.core.room.JoinRoomValidationError
import com.example.core.room.RoomCodeGenerator
import com.example.core.room.RoomManager
import com.example.core.room.RoomValidationException
import com.example.core.signalling.PeerRole
import com.example.core.signalling.RoomSession
import com.example.core.signalling.RoomStatus
import com.example.core.signalling.SessionDescriptionModel
import com.example.core.signalling.SignallingService
import com.example.core.webrtc.WebRtcEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.webrtc.PeerConnection
import org.webrtc.VideoTrack
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class ConnectionPhase {
    IDLE,
    CREATING_CALL,
    WAITING_FOR_RECEIVER,
    JOINING_CALL,
    INCOMING_CALL,
    ACCEPTING_CALL,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    REJECTED,
    FAILED,
    ENDED
}

data class CallSessionState(
    val roomId: String? = null,
    val callerTag: String? = null,
    val role: PeerRole? = null,
    val phase: ConnectionPhase = ConnectionPhase.IDLE,
    val isReceiverRinging: Boolean = false,
    val isMuted: Boolean = false,
    val isCameraEnabled: Boolean = true,
    val isFrontCamera: Boolean = true,
    val isSpeakerOn: Boolean = true,
    val errorMessage: String? = null,
    val validationError: JoinRoomValidationError? = null,
    val endReason: String? = null,
    val hasTurnConfigured: Boolean = false,
    val callConnectedAtMillis: Long? = null
)

/**
 * Coordinates room management, temporary signalling, WebRTC engine, and audio routing
 * across the complete Phase 2 call lifecycle.
 */
class CallManager(
    private val roomManager: RoomManager,
    private val signallingService: SignallingService,
    val webRtcEngine: WebRtcEngine,
    private val audioRouteManager: AudioRouteManager,
    private val scope: CoroutineScope
) {
    private companion object {
        const val RECONNECT_GRACE_MILLIS = 8_000L
        const val OFFER_WAIT_TIMEOUT_MILLIS = 12_000L
        const val WAITING_ROOM_TIMEOUT_MILLIS = 5L * 60L * 1000L // 5 min abandoned call timeout
        const val RINGING_TIMEOUT_MILLIS = 60_000L // 60 sec unanswered incoming call timeout
    }

    private val _sessionState = MutableStateFlow(
        CallSessionState(hasTurnConfigured = webRtcEngine.hasTurnConfigured)
    )
    val sessionState: StateFlow<CallSessionState> = _sessionState.asStateFlow()

    val localVideoTrack: StateFlow<VideoTrack?> = webRtcEngine.localVideoTrack
    val remoteVideoTrack: StateFlow<VideoTrack?> = webRtcEngine.remoteVideoTrack

    private var roomObserverJob: Job? = null
    private var remoteIceJob: Job? = null
    private var localIceJob: Job? = null
    private var iceStateJob: Job? = null
    private var disconnectTimerJob: Job? = null
    private var callTimeoutJob: Job? = null

    private var activeReceiverToken: String? = null
    private var latestObservedOffer: SessionDescriptionModel? = null
    private var remoteAnswerApplied = false
    private var hasEverConnected = false
    private var iceRestartAttempted = false
    private val isCleaningUp = AtomicBoolean(false)
    private val generationCounter = AtomicLong(0L)

    init {
        scope.launch {
            webRtcEngine.isMuted.collect { muted ->
                _sessionState.update { it.copy(isMuted = muted) }
            }
        }
        scope.launch {
            webRtcEngine.isCameraEnabled.collect { enabled ->
                _sessionState.update { it.copy(isCameraEnabled = enabled) }
            }
        }
        scope.launch {
            webRtcEngine.isFrontCamera.collect { isFront ->
                _sessionState.update { it.copy(isFrontCamera = isFront) }
            }
        }
    }

    suspend fun createCallAndWait() {
        val currentPhase = _sessionState.value.phase
        if (currentPhase == ConnectionPhase.CREATING_CALL ||
            currentPhase == ConnectionPhase.WAITING_FOR_RECEIVER ||
            currentPhase == ConnectionPhase.CONNECTING ||
            currentPhase == ConnectionPhase.CONNECTED
        ) {
            return
        }

        val gen = beginNewSessionGeneration()
        _sessionState.value = CallSessionState(
            role = PeerRole.CALLER,
            phase = ConnectionPhase.CREATING_CALL,
            hasTurnConfigured = webRtcEngine.hasTurnConfigured
        )

        val allocated = roomManager.allocateUniqueRoomCode().getOrElse { err ->
            if (gen != generationCounter.get()) return
            _sessionState.update {
                it.copy(
                    phase = ConnectionPhase.FAILED,
                    errorMessage = err.localizedMessage ?: "Unable to create call. Check your internet connection."
                )
            }
            return
        }
        if (gen != generationCounter.get()) return

        _sessionState.update {
            it.copy(
                roomId = allocated.roomId,
                callerTag = allocated.callerTag,
                hasTurnConfigured = webRtcEngine.hasTurnConfigured
            )
        }

        audioRouteManager.startCallAudio(speakerOn = true)
        val started = webRtcEngine.startSession()
        if (started.isFailure) {
            audioRouteManager.stopCallAudio()
            if (gen != generationCounter.get()) return
            _sessionState.update {
                it.copy(
                    phase = ConnectionPhase.FAILED,
                    errorMessage = "Could not start camera or microphone."
                )
            }
            return
        }

        val offer = webRtcEngine.createOffer().getOrElse { err ->
            cleanupCall(
                deleteRoom = false,
                notifyRemote = false,
                terminalPhase = ConnectionPhase.FAILED,
                endReason = null,
                errorMessage = err.localizedMessage ?: "Failed to prepare call offer."
            )
            return
        }
        if (gen != generationCounter.get()) return

        latestObservedOffer = offer
        val published = roomManager.createRoomWithOffer(allocated.roomId, allocated.callerTag, offer)
        if (published.isFailure) {
            cleanupCall(
                deleteRoom = false,
                notifyRemote = false,
                terminalPhase = ConnectionPhase.FAILED,
                endReason = null,
                errorMessage = "Failed to publish call room signalling data."
            )
            return
        }
        if (gen != generationCounter.get()) {
            roomManager.deleteRoomImmediately(allocated.roomId)
            return
        }

        startLocalIcePump(allocated.roomId, PeerRole.CALLER, gen)
        observeIceConnectionState(allocated.roomId, gen)

        _sessionState.update { it.copy(phase = ConnectionPhase.WAITING_FOR_RECEIVER) }
        startRemoteIceObserver(allocated.roomId, PeerRole.CALLER, gen)
        startRoomObserver(allocated.roomId, PeerRole.CALLER, gen)
        startCallTimeout(
            roomId = allocated.roomId,
            timeoutMillis = WAITING_ROOM_TIMEOUT_MILLIS,
            gen = gen,
            timeoutMessage = "No one joined the call in time. Temporary room expired."
        )
    }

    /**
     * Step 1 for Receiver: validates the room code, claims the incoming call as RINGING,
     * and transitions to the Incoming Call screen without accessing camera/mic yet.
     */
    suspend fun joinCallAsIncoming(rawCode: String): Boolean {
        val currentPhase = _sessionState.value.phase
        if (currentPhase == ConnectionPhase.JOINING_CALL ||
            currentPhase == ConnectionPhase.INCOMING_CALL ||
            currentPhase == ConnectionPhase.ACCEPTING_CALL ||
            currentPhase == ConnectionPhase.CONNECTING ||
            currentPhase == ConnectionPhase.CONNECTED
        ) {
            return false
        }

        val gen = beginNewSessionGeneration()
        _sessionState.value = CallSessionState(
            role = PeerRole.CALLEE,
            phase = ConnectionPhase.JOINING_CALL,
            hasTurnConfigured = webRtcEngine.hasTurnConfigured
        )

        val session = roomManager.validateRoomForJoin(rawCode).getOrElse { err ->
            if (gen != generationCounter.get()) return false
            val validation = (err as? RoomValidationException)?.reason
            _sessionState.update {
                it.copy(
                    phase = ConnectionPhase.IDLE,
                    validationError = validation,
                    errorMessage = err.localizedMessage ?: "Unable to join call."
                )
            }
            return false
        }
        if (gen != generationCounter.get()) return false

        val token = RoomCodeGenerator.generateReceiverToken()
        val claimed = signallingService.markIncomingCall(session.roomId, token)
        if (claimed.isFailure) {
            if (gen != generationCounter.get()) return false
            _sessionState.update {
                it.copy(
                    phase = ConnectionPhase.IDLE,
                    validationError = JoinRoomValidationError.ALREADY_FULL,
                    errorMessage = "This call is no longer available."
                )
            }
            return false
        }
        if (gen != generationCounter.get()) return false

        activeReceiverToken = token
        latestObservedOffer = session.offer

        _sessionState.update {
            it.copy(
                roomId = session.roomId,
                callerTag = session.callerTag ?: "Caller",
                phase = ConnectionPhase.INCOMING_CALL,
                validationError = null,
                errorMessage = null
            )
        }

        startRoomObserver(session.roomId, PeerRole.CALLEE, gen)
        startCallTimeout(
            roomId = session.roomId,
            timeoutMillis = RINGING_TIMEOUT_MILLIS,
            gen = gen,
            timeoutMessage = "Incoming call timed out before it was answered."
        )
        return true
    }

    /**
     * Step 2 for Receiver: called after Accept is tapped (and camera/mic permissions granted).
     * Initializes WebRTC, creates SDP answer, and negotiates connection.
     */
    suspend fun acceptIncomingCall() {
        val state = _sessionState.value
        if (state.phase != ConnectionPhase.INCOMING_CALL) return
        val roomId = state.roomId ?: return
        val token = activeReceiverToken ?: return
        val gen = generationCounter.get()

        callTimeoutJob?.cancel()
        _sessionState.update { it.copy(phase = ConnectionPhase.ACCEPTING_CALL, errorMessage = null) }

        signallingService.markAcceptingCall(roomId, token).onFailure {
            cleanupCall(
                deleteRoom = false,
                notifyRemote = false,
                terminalPhase = ConnectionPhase.FAILED,
                endReason = null,
                errorMessage = "This incoming call is no longer active."
            )
            return
        }
        if (gen != generationCounter.get()) return

        audioRouteManager.startCallAudio(speakerOn = true)
        val started = webRtcEngine.startSession()
        if (started.isFailure) {
            audioRouteManager.stopCallAudio()
            cleanupCall(
                deleteRoom = false,
                notifyRemote = false,
                terminalPhase = ConnectionPhase.FAILED,
                endReason = null,
                errorMessage = "Could not start camera or microphone."
            )
            return
        }
        if (gen != generationCounter.get()) return

        startLocalIcePump(roomId, PeerRole.CALLEE, gen)
        observeIceConnectionState(roomId, gen)
        startRemoteIceObserver(roomId, PeerRole.CALLEE, gen)

        val offer = latestObservedOffer ?: awaitOffer(roomId, gen)
        if (offer == null) {
            cleanupCall(
                deleteRoom = false,
                notifyRemote = false,
                terminalPhase = ConnectionPhase.FAILED,
                endReason = null,
                errorMessage = "Caller disconnected before the call could start."
            )
            return
        }
        if (gen != generationCounter.get()) return

        val answer = webRtcEngine.createAnswer(offer).getOrElse { err ->
            cleanupCall(
                deleteRoom = true,
                notifyRemote = true,
                terminalPhase = ConnectionPhase.FAILED,
                endReason = null,
                errorMessage = err.localizedMessage ?: "Failed to create call answer."
            )
            return
        }
        if (gen != generationCounter.get()) return

        _sessionState.update { it.copy(phase = ConnectionPhase.CONNECTING) }
        val published = signallingService.publishAnswer(roomId, token, answer)
        if (published.isFailure) {
            cleanupCall(
                deleteRoom = false,
                notifyRemote = false,
                terminalPhase = ConnectionPhase.FAILED,
                endReason = null,
                errorMessage = "Unable to send answer to the caller."
            )
            return
        }
    }

    /**
     * Step 2 (alt) for Receiver: rejects the incoming call, notifies the caller, and cleans up room.
     */
    suspend fun rejectIncomingCall() {
        val state = _sessionState.value
        if (state.phase != ConnectionPhase.INCOMING_CALL && state.phase != ConnectionPhase.ACCEPTING_CALL) {
            return
        }
        val roomId = state.roomId
        val token = activeReceiverToken

        if (!isCleaningUp.compareAndSet(false, true)) return
        try {
            cancelSessionJobs()
            generationCounter.incrementAndGet()
            webRtcEngine.closeCall()
            audioRouteManager.stopCallAudio()

            if (roomId != null && token != null) {
                withContext(NonCancellable) {
                    roomManager.rejectAndCleanupRoom(roomId, token)
                }
            }

            resetSessionRefs()
            _sessionState.update {
                it.copy(
                    phase = ConnectionPhase.REJECTED,
                    isReceiverRinging = false,
                    endReason = "You declined the incoming call.",
                    callConnectedAtMillis = null
                )
            }
        } finally {
            isCleaningUp.set(false)
        }
    }

    private suspend fun awaitOffer(roomId: String, gen: Long): SessionDescriptionModel? {
        val start = System.currentTimeMillis()
        while (gen == generationCounter.get() && System.currentTimeMillis() - start < OFFER_WAIT_TIMEOUT_MILLIS) {
            val snap = signallingService.getRoom(roomId).getOrNull() ?: return null
            if (snap.status == RoomStatus.ENDED || snap.status == RoomStatus.REJECTED) return null
            if (snap.offer != null) {
                latestObservedOffer = snap.offer
                return snap.offer
            }
            delay(400L)
        }
        return null
    }

    private fun startLocalIcePump(roomId: String, role: PeerRole, gen: Long) {
        localIceJob?.cancel()
        val buffered = webRtcEngine.drainBufferedLocalCandidates()
        val sentFingerprints = HashSet<String>(32)
        localIceJob = scope.launch {
            buffered.forEach { candidate ->
                if (gen == generationCounter.get() && sentFingerprints.add(candidate.fingerprint)) {
                    launch {
                        signallingService.sendIceCandidate(roomId, role, candidate)
                    }
                }
            }
            webRtcEngine.localIceCandidates.collect { candidate ->
                if (gen != generationCounter.get()) return@collect
                if (sentFingerprints.add(candidate.fingerprint)) {
                    launch {
                        signallingService.sendIceCandidate(roomId, role, candidate)
                    }
                }
            }
        }
    }

    private fun startRemoteIceObserver(roomId: String, localRole: PeerRole, gen: Long) {
        remoteIceJob?.cancel()
        remoteIceJob = scope.launch {
            signallingService.observeRemoteCandidates(roomId, localRole)
                .catch { err ->
                    if (err is CancellationException) throw err
                    Log.w("CallManager", "Remote ICE observer error for room $roomId", err)
                }
                .collect { candidate ->
                    if (gen != generationCounter.get()) return@collect
                    webRtcEngine.addRemoteIceCandidate(candidate)
                }
        }
    }

    private fun startRoomObserver(roomId: String, role: PeerRole, gen: Long) {
        roomObserverJob?.cancel()
        roomObserverJob = scope.launch {
            signallingService.observeRoom(roomId)
                .catch { err ->
                    if (err is CancellationException) throw err
                    if (gen != generationCounter.get()) return@catch
                    cleanupCall(
                        deleteRoom = false,
                        notifyRemote = false,
                        terminalPhase = ConnectionPhase.FAILED,
                        endReason = null,
                        errorMessage = "Signalling connection lost."
                    )
                }
                .collect { session ->
                    if (gen != generationCounter.get()) return@collect
                    handleRoomSnapshot(session, role, gen)
                }
        }
    }

    private suspend fun handleRoomSnapshot(session: RoomSession?, role: PeerRole, gen: Long) {
        if (gen != generationCounter.get()) return

        if (session == null || session.status == RoomStatus.ENDED) {
            if (!isCleaningUp.get()) {
                val message = if (_sessionState.value.phase == ConnectionPhase.INCOMING_CALL) {
                    "Caller cancelled the call."
                } else {
                    "The other participant left the call."
                }
                cleanupCall(
                    deleteRoom = session != null,
                    notifyRemote = false,
                    terminalPhase = ConnectionPhase.ENDED,
                    endReason = message
                )
            }
            return
        }

        if (session.status == RoomStatus.REJECTED) {
            if (!isCleaningUp.get()) {
                cleanupCall(
                    deleteRoom = true,
                    notifyRemote = false,
                    terminalPhase = ConnectionPhase.REJECTED,
                    endReason = "The receiver declined your call."
                )
            }
            return
        }

        if (session.isExpired()) {
            if (!isCleaningUp.get()) {
                cleanupCall(
                    deleteRoom = true,
                    notifyRemote = false,
                    terminalPhase = ConnectionPhase.FAILED,
                    endReason = null,
                    errorMessage = "Temporary room expired due to inactivity."
                )
            }
            return
        }

        if (session.offer != null) {
            latestObservedOffer = session.offer
        }

        if (role == PeerRole.CALLER) {
            when (session.status) {
                RoomStatus.RINGING -> {
                    if (!_sessionState.value.isReceiverRinging) {
                        _sessionState.update { it.copy(isReceiverRinging = true) }
                        startCallTimeout(
                            roomId = session.roomId,
                            timeoutMillis = RINGING_TIMEOUT_MILLIS,
                            gen = gen,
                            timeoutMessage = "Receiver did not answer in time."
                        )
                    }
                }

                RoomStatus.ACCEPTING -> {
                    callTimeoutJob?.cancel()
                    _sessionState.update {
                        it.copy(
                            isReceiverRinging = false,
                            phase = ConnectionPhase.CONNECTING
                        )
                    }
                }

                else -> Unit
            }

            if (session.answer != null && !remoteAnswerApplied) {
                remoteAnswerApplied = true
                callTimeoutJob?.cancel()
                _sessionState.update {
                    it.copy(
                        isReceiverRinging = false,
                        phase = ConnectionPhase.CONNECTING
                    )
                }
                val result = webRtcEngine.setRemoteAnswer(session.answer)
                if (result.isFailure && gen == generationCounter.get()) {
                    remoteAnswerApplied = false
                    cleanupCall(
                        deleteRoom = true,
                        notifyRemote = true,
                        terminalPhase = ConnectionPhase.FAILED,
                        endReason = null,
                        errorMessage = "Failed to negotiate peer connection."
                    )
                }
            }
        }
    }

    private fun observeIceConnectionState(roomId: String, gen: Long) {
        iceStateJob?.cancel()
        iceStateJob = scope.launch {
            webRtcEngine.connectionState.collect { iceState ->
                if (gen != generationCounter.get()) return@collect
                when (iceState) {
                    PeerConnection.IceConnectionState.CHECKING -> {
                        disconnectTimerJob?.cancel()
                        val phase = _sessionState.value.phase
                        if (phase != ConnectionPhase.WAITING_FOR_RECEIVER && phase != ConnectionPhase.INCOMING_CALL) {
                            _sessionState.update { it.copy(phase = ConnectionPhase.CONNECTING) }
                        }
                    }

                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> {
                        disconnectTimerJob?.cancel()
                        callTimeoutJob?.cancel()
                        val firstConnect = !hasEverConnected
                        hasEverConnected = true
                        _sessionState.update {
                            it.copy(
                                phase = ConnectionPhase.CONNECTED,
                                isReceiverRinging = false,
                                errorMessage = null,
                                callConnectedAtMillis = it.callConnectedAtMillis ?: System.currentTimeMillis()
                            )
                        }
                        if (firstConnect) {
                            signallingService.updateStatus(roomId, RoomStatus.CONNECTED)
                        }
                    }

                    PeerConnection.IceConnectionState.DISCONNECTED -> {
                        if (hasEverConnected) {
                            _sessionState.update { it.copy(phase = ConnectionPhase.RECONNECTING) }
                            disconnectTimerJob?.cancel()
                            disconnectTimerJob = scope.launch {
                                delay(RECONNECT_GRACE_MILLIS)
                                if (gen == generationCounter.get() && _sessionState.value.phase == ConnectionPhase.RECONNECTING) {
                                    cleanupCall(
                                        deleteRoom = true,
                                        notifyRemote = true,
                                        terminalPhase = ConnectionPhase.FAILED,
                                        endReason = null,
                                        errorMessage = "Network connection lost during the call."
                                    )
                                }
                            }
                        }
                    }

                    PeerConnection.IceConnectionState.FAILED -> {
                        if (!hasEverConnected && !iceRestartAttempted) {
                            iceRestartAttempted = true
                            _sessionState.update { it.copy(phase = ConnectionPhase.CONNECTING) }
                            webRtcEngine.restartIce()
                            disconnectTimerJob?.cancel()
                            disconnectTimerJob = scope.launch {
                                delay(4_000L)
                                if (gen == generationCounter.get() && !hasEverConnected) {
                                    cleanupCall(
                                        deleteRoom = true,
                                        notifyRemote = true,
                                        terminalPhase = ConnectionPhase.FAILED,
                                        endReason = null,
                                        errorMessage = if (webRtcEngine.hasTurnConfigured) {
                                            "Could not establish a media connection across these networks."
                                        } else {
                                            "Direct connection failed across these networks. Tap Network Settings on Home to add a TURN relay for mobile data or strict routers."
                                        }
                                    )
                                }
                            }
                        } else {
                            disconnectTimerJob?.cancel()
                            cleanupCall(
                                deleteRoom = true,
                                notifyRemote = true,
                                terminalPhase = ConnectionPhase.FAILED,
                                endReason = null,
                                errorMessage = if (webRtcEngine.hasTurnConfigured) {
                                    "Could not establish a media connection across these networks."
                                } else {
                                    "Direct connection failed across these networks. Tap Network Settings on Home to add a TURN relay for mobile data or strict routers."
                                }
                            )
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    private fun startCallTimeout(
        roomId: String,
        timeoutMillis: Long,
        gen: Long,
        timeoutMessage: String
    ) {
        callTimeoutJob?.cancel()
        callTimeoutJob = scope.launch {
            delay(timeoutMillis)
            if (gen != generationCounter.get()) return@launch
            val phase = _sessionState.value.phase
            if (phase == ConnectionPhase.WAITING_FOR_RECEIVER || phase == ConnectionPhase.INCOMING_CALL) {
                cleanupCall(
                    deleteRoom = true,
                    notifyRemote = true,
                    terminalPhase = ConnectionPhase.FAILED,
                    endReason = null,
                    errorMessage = timeoutMessage
                )
            }
        }
    }

    fun toggleMute() {
        webRtcEngine.setMuted(!_sessionState.value.isMuted)
    }

    fun toggleCamera() {
        webRtcEngine.setCameraEnabled(!_sessionState.value.isCameraEnabled)
    }

    fun switchCamera() {
        webRtcEngine.switchCamera()
    }

    fun toggleSpeaker() {
        val next = !_sessionState.value.isSpeakerOn
        audioRouteManager.setSpeakerphoneEnabled(next)
        _sessionState.update { it.copy(isSpeakerOn = next) }
    }

    suspend fun endCall(endReason: String = "Call ended and temporary data cleaned up.") {
        cleanupCall(
            deleteRoom = true,
            notifyRemote = true,
            terminalPhase = ConnectionPhase.ENDED,
            endReason = endReason
        )
    }

    suspend fun cancelWaitingRoom() {
        cleanupCall(
            deleteRoom = true,
            notifyRemote = true,
            terminalPhase = ConnectionPhase.IDLE,
            endReason = null,
            returnToIdle = true
        )
    }

    fun clearValidationError() {
        _sessionState.update { it.copy(validationError = null, errorMessage = null) }
    }

    fun refreshIceConfigState() {
        _sessionState.update { it.copy(hasTurnConfigured = webRtcEngine.hasTurnConfigured) }
    }

    fun returnToHome() {
        beginNewSessionGeneration()
        webRtcEngine.closeCall()
        audioRouteManager.stopCallAudio()
        _sessionState.value = CallSessionState(hasTurnConfigured = webRtcEngine.hasTurnConfigured)
    }

    private suspend fun cleanupCall(
        deleteRoom: Boolean,
        notifyRemote: Boolean,
        terminalPhase: ConnectionPhase,
        endReason: String?,
        errorMessage: String? = null,
        returnToIdle: Boolean = false
    ) {
        if (!isCleaningUp.compareAndSet(false, true)) return
        val roomId = _sessionState.value.roomId
        try {
            cancelSessionJobs()
            generationCounter.incrementAndGet()

            webRtcEngine.closeCall()
            audioRouteManager.stopCallAudio()

            if (roomId != null && deleteRoom) {
                withContext(NonCancellable) {
                    if (notifyRemote) {
                        roomManager.terminateAndCleanupRoom(roomId)
                    } else {
                        roomManager.deleteRoomImmediately(roomId)
                    }
                }
            }

            resetSessionRefs()

            if (returnToIdle) {
                _sessionState.value = CallSessionState(hasTurnConfigured = webRtcEngine.hasTurnConfigured)
            } else {
                _sessionState.update {
                    it.copy(
                        phase = terminalPhase,
                        isReceiverRinging = false,
                        endReason = endReason,
                        errorMessage = errorMessage,
                        callConnectedAtMillis = null
                    )
                }
            }
        } finally {
            isCleaningUp.set(false)
        }
    }

    private fun beginNewSessionGeneration(): Long {
        cancelSessionJobs()
        webRtcEngine.closeCall()
        audioRouteManager.stopCallAudio()
        resetSessionRefs()
        return generationCounter.incrementAndGet()
    }

    private fun cancelSessionJobs() {
        callTimeoutJob?.cancel()
        disconnectTimerJob?.cancel()
        roomObserverJob?.cancel()
        remoteIceJob?.cancel()
        localIceJob?.cancel()
        iceStateJob?.cancel()
    }

    private fun resetSessionRefs() {
        activeReceiverToken = null
        latestObservedOffer = null
        remoteAnswerApplied = false
        hasEverConnected = false
        iceRestartAttempted = false
    }

    fun destroy() {
        generationCounter.incrementAndGet()
        cancelSessionJobs()
        audioRouteManager.stopCallAudio()
        webRtcEngine.destroy()
    }
}
