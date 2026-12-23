package com.example.core.webrtc

import android.content.Context
import android.util.Log
import com.example.core.signalling.IceCandidateModel
import com.example.core.signalling.SessionDescriptionModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraEnumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsCollectorCallback
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class WebRtcConnectionMetrics(
    val inboundVideoFps: Float = 0f,
    val totalBytesReceived: Long = 0L,
    val rttMs: Float = 0f,
    val packetsLost: Long = 0L
)

/**
 * Pure WebRTC peer connection & media engine.
 * Deliberately has ZERO dependency on Firebase or signalling transport so it can be reused
 * unchanged across backends and extended with future AR/segmentation sinks.
 */
class WebRtcEngine(
    context: Context,
    private val iceServerConfigProvider: IceServerConfigProvider,
    private val localFrameProcessor: VideoFrameProcessor = PassThroughVideoFrameProcessor
) {
    private val appContext = context.applicationContext

    private companion object {
        const val TAG = "WebRtcEngine"
        const val AUDIO_TRACK_ID = "holocall_audio_0"
        const val VIDEO_TRACK_ID = "holocall_video_0"
        const val STREAM_ID = "holocall_stream_0"
        const val VIDEO_WIDTH = 1280
        const val VIDEO_HEIGHT = 720
        const val VIDEO_FPS = 30
        val factoryInitialized = AtomicBoolean(false)
    }

    private val eglLock = Any()
    @Volatile
    private var eglBaseInstance: EglBase? = null
    private val eglBase: EglBase
        get() = eglBaseInstance ?: synchronized(eglLock) {
            eglBaseInstance ?: EglBase.create().also { eglBaseInstance = it }
        }
    val eglBaseContext: EglBase.Context
        get() = eglBase.eglBaseContext

    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var cameraCapturer: CameraVideoCapturer? = null
    private var processingObserver: ProcessingCapturerObserver? = null
    private var videoSource: VideoSource? = null
    private var audioSource: AudioSource? = null
    private var localVideoTrackInternal: VideoTrack? = null
    private var localAudioTrackInternal: AudioTrack? = null
    private var arSyncDataChannel: DataChannel? = null
    private var isCameraPausedForAr = false
    private var cameraWasEnabledBeforeAr = true

    private val iceLock = Any()
    private val processedCandidateIds = mutableSetOf<String>()
    private val processedCandidateFingerprints = mutableSetOf<String>()
    private val pendingRemoteCandidates = mutableListOf<IceCandidateModel>()
    private val bufferedLocalCandidates = mutableListOf<IceCandidateModel>()
    private var isRemoteDescriptionSet = false
    private val sessionLock = Any()

    private val _localVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val localVideoTrack: StateFlow<VideoTrack?> = _localVideoTrack.asStateFlow()

    private val _remoteVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrack: StateFlow<VideoTrack?> = _remoteVideoTrack.asStateFlow()

    private val _connectionState = MutableStateFlow(PeerConnection.IceConnectionState.NEW)
    val connectionState: StateFlow<PeerConnection.IceConnectionState> = _connectionState.asStateFlow()

    private val _localIceCandidates = MutableSharedFlow<IceCandidateModel>(extraBufferCapacity = 64)
    val localIceCandidates: SharedFlow<IceCandidateModel> = _localIceCandidates.asSharedFlow()

    private val _incomingArControlMessages = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val incomingArControlMessages: SharedFlow<String> = _incomingArControlMessages.asSharedFlow()

    private val _isDataChannelOpen = MutableStateFlow(false)
    val isDataChannelOpen: StateFlow<Boolean> = _isDataChannelOpen.asStateFlow()

    private val _isFrontCamera = MutableStateFlow(true)
    val isFrontCamera: StateFlow<Boolean> = _isFrontCamera.asStateFlow()

    private val _isCameraEnabled = MutableStateFlow(true)
    val isCameraEnabled: StateFlow<Boolean> = _isCameraEnabled.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    val hasTurnConfigured: Boolean
        get() = iceServerConfigProvider.hasTurnServer()

    fun setLocalFrameProcessor(processor: VideoFrameProcessor) {
        processingObserver?.updateProcessor(processor)
    }

    private fun ensureFactory(): PeerConnectionFactory {
        peerConnectionFactory?.let { return it }
        if (factoryInitialized.compareAndSet(false, true)) {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(appContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )
        }
        val encoderFactory = DefaultVideoEncoderFactory(
            eglBase.eglBaseContext,
            /* enableIntelVp8Encoder = */ true,
            /* enableH264HighProfile = */ true
        )
        val decoderFactory = DefaultVideoDecoderFactory(eglBase.eglBaseContext)
        return PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
            .also { peerConnectionFactory = it }
    }

    /**
     * Initializes local media capture and a fresh Unified Plan PeerConnection.
     * Synchronized to guarantee duplicate PeerConnections can never be created concurrently.
     */
    fun startSession(): Result<Unit> = synchronized(sessionLock) {
        runCatching {
            closeCall()
            val factory = ensureFactory()

            val rtcConfig = PeerConnection.RTCConfiguration(iceServerConfigProvider.getIceServers()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                iceTransportsType = PeerConnection.IceTransportsType.ALL
                tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
                iceCandidatePoolSize = 4
            }

            val pc = factory.createPeerConnection(rtcConfig, peerObserver)
                ?: throw IllegalStateException("Unable to initialize WebRTC PeerConnection")
            peerConnection = pc

            val audioConstraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
            }
            val newAudioSource = factory.createAudioSource(audioConstraints)
            audioSource = newAudioSource
            val newAudioTrack = factory.createAudioTrack(AUDIO_TRACK_ID, newAudioSource).apply {
                setEnabled(true)
            }
            localAudioTrackInternal = newAudioTrack
            pc.addTrack(newAudioTrack, listOf(STREAM_ID))
            _isMuted.value = false

            val capturer = createCameraCapturer()
            if (capturer != null) {
                cameraCapturer = capturer
                val textureHelper = SurfaceTextureHelper.create("HolocallCaptureThread", eglBase.eglBaseContext)
                surfaceTextureHelper = textureHelper
                val newVideoSource = factory.createVideoSource(capturer.isScreencast)
                videoSource = newVideoSource
                val wrappedObserver = ProcessingCapturerObserver(
                    downstream = newVideoSource.capturerObserver,
                    processor = localFrameProcessor
                )
                processingObserver = wrappedObserver
                capturer.initialize(textureHelper, appContext, wrappedObserver)
                capturer.startCapture(VIDEO_WIDTH, VIDEO_HEIGHT, VIDEO_FPS)

                val newVideoTrack = factory.createVideoTrack(VIDEO_TRACK_ID, newVideoSource).apply {
                    setEnabled(true)
                }
                localVideoTrackInternal = newVideoTrack
                pc.addTrack(newVideoTrack, listOf(STREAM_ID))
                _localVideoTrack.value = newVideoTrack
                _isCameraEnabled.value = true
            } else {
                Log.w(TAG, "No camera device available; continuing audio-only")
                _isCameraEnabled.value = false
            }

            _connectionState.value = PeerConnection.IceConnectionState.NEW
        }.onFailure { err ->
            Log.e(TAG, "Failed to start WebRTC session", err)
            closeCall()
        }
    }

    /**
     * Starts local camera capture routed through [ProcessingCapturerObserver] without
     * opening a PeerConnection or microphone stream, for standalone AI segmentation verification.
     */
    fun startPreviewOnly(): Result<Unit> = synchronized(sessionLock) {
        runCatching {
            closeCall()
            val factory = ensureFactory()
            val capturer = createCameraCapturer()
                ?: throw IllegalStateException("No camera device available for preview")
            cameraCapturer = capturer
            val textureHelper = SurfaceTextureHelper.create("HolocallPreviewCapture", eglBase.eglBaseContext)
            surfaceTextureHelper = textureHelper
            val newVideoSource = factory.createVideoSource(capturer.isScreencast)
            videoSource = newVideoSource
            val wrappedObserver = ProcessingCapturerObserver(
                downstream = newVideoSource.capturerObserver,
                processor = localFrameProcessor
            )
            processingObserver = wrappedObserver
            capturer.initialize(textureHelper, appContext, wrappedObserver)
            capturer.startCapture(VIDEO_WIDTH, VIDEO_HEIGHT, VIDEO_FPS)

            val newVideoTrack = factory.createVideoTrack(VIDEO_TRACK_ID, newVideoSource).apply {
                setEnabled(true)
            }
            localVideoTrackInternal = newVideoTrack
            _localVideoTrack.value = newVideoTrack
            _isCameraEnabled.value = true
        }.onFailure { err ->
            Log.e(TAG, "Failed to start local segmentation preview", err)
            closeCall()
        }
    }

    suspend fun createOffer(): Result<SessionDescriptionModel> = runCatching {
        val pc = peerConnection ?: throw IllegalStateException("PeerConnection not ready")
        if (arSyncDataChannel == null) {
            val init = DataChannel.Init().apply {
                ordered = true
                negotiated = false
            }
            pc.createDataChannel("holocall_ar_sync", init)?.let { attachDataChannel(it) }
        }
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        val offer = pc.awaitCreateOffer(constraints)
        pc.awaitSetLocalDescription(offer)
        SessionDescriptionModel(
            type = offer.type.canonicalForm(),
            sdp = offer.description
        )
    }

    suspend fun createAnswer(remoteOffer: SessionDescriptionModel): Result<SessionDescriptionModel> = runCatching {
        val pc = peerConnection ?: throw IllegalStateException("PeerConnection not ready")
        val offerSdp = SessionDescription(SessionDescription.Type.OFFER, remoteOffer.sdp)
        pc.awaitSetRemoteDescription(offerSdp)
        drainPendingRemoteCandidates()

        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        val answer = pc.awaitCreateAnswer(constraints)
        pc.awaitSetLocalDescription(answer)
        SessionDescriptionModel(
            type = answer.type.canonicalForm(),
            sdp = answer.description
        )
    }

    suspend fun setRemoteAnswer(remoteAnswer: SessionDescriptionModel): Result<Unit> = runCatching {
        val pc = peerConnection ?: throw IllegalStateException("PeerConnection not ready")
        val answerSdp = SessionDescription(SessionDescription.Type.ANSWER, remoteAnswer.sdp)
        pc.awaitSetRemoteDescription(answerSdp)
        drainPendingRemoteCandidates()
    }

    /**
     * Adds a remote ICE candidate while deduplicating repeats and buffering candidates
     * that arrive before setRemoteDescription completes.
     */
    fun addRemoteIceCandidate(candidate: IceCandidateModel) {
        val rtcCandidate = IceCandidate(
            candidate.sdpMid,
            candidate.sdpMLineIndex,
            candidate.candidate
        )
        val shouldAddNow: Boolean
        synchronized(iceLock) {
            if (candidate.id.isNotEmpty() && !processedCandidateIds.add(candidate.id)) {
                return
            }
            if (!processedCandidateFingerprints.add(candidate.fingerprint)) {
                return
            }
            if (!isRemoteDescriptionSet) {
                pendingRemoteCandidates.add(candidate)
                return
            }
            shouldAddNow = true
        }
        if (shouldAddNow) {
            peerConnection?.addIceCandidate(rtcCandidate)
        }
    }

    private fun drainPendingRemoteCandidates() {
        val buffered: List<IceCandidateModel>
        synchronized(iceLock) {
            isRemoteDescriptionSet = true
            buffered = pendingRemoteCandidates.toList()
            pendingRemoteCandidates.clear()
        }
        val pc = peerConnection ?: return
        buffered.forEach { candidate ->
            pc.addIceCandidate(
                IceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.candidate)
            )
        }
    }

    fun drainBufferedLocalCandidates(): List<IceCandidateModel> = synchronized(iceLock) {
        val list = bufferedLocalCandidates.toList()
        bufferedLocalCandidates.clear()
        list
    }

    fun restartIce() {
        runCatching { peerConnection?.restartIce() }
            .onFailure { Log.w(TAG, "Unable to trigger ICE restart", it) }
    }

    fun setMuted(muted: Boolean) {
        localAudioTrackInternal?.setEnabled(!muted)
        _isMuted.value = muted
    }

    fun setCameraEnabled(enabled: Boolean) {
        if (isCameraPausedForAr && enabled) {
            // Delay resuming WebRTC capturer until ARCore releases the physical camera.
            cameraWasEnabledBeforeAr = true
            return
        }
        localVideoTrackInternal?.setEnabled(enabled)
        _isCameraEnabled.value = enabled
        val capturer = cameraCapturer ?: return
        runCatching {
            if (enabled) {
                capturer.startCapture(VIDEO_WIDTH, VIDEO_HEIGHT, VIDEO_FPS)
            } else {
                capturer.stopCapture()
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to toggle camera capture state", err)
        }
    }

    /**
     * Releases the WebRTC Camera2 capture session while ARCore owns the rear camera,
     * keeping audio and incoming remote video active.
     */
    fun pauseLocalCameraForAr(): Unit = synchronized(sessionLock) {
        if (isCameraPausedForAr) return
        cameraWasEnabledBeforeAr = _isCameraEnabled.value
        isCameraPausedForAr = true
        localVideoTrackInternal?.setEnabled(false)
        _isCameraEnabled.value = false
        runCatching { cameraCapturer?.stopCapture() }
            .onFailure { Log.w(TAG, "Failed stopping capturer before AR session", it) }
    }

    /**
     * Restores WebRTC camera capture if it was active prior to entering AR mode.
     */
    fun resumeLocalCameraAfterAr(): Unit = synchronized(sessionLock) {
        if (!isCameraPausedForAr) return
        isCameraPausedForAr = false
        if (cameraWasEnabledBeforeAr) {
            localVideoTrackInternal?.setEnabled(true)
            _isCameraEnabled.value = true
            runCatching { cameraCapturer?.startCapture(VIDEO_WIDTH, VIDEO_HEIGHT, VIDEO_FPS) }
                .onFailure { Log.w(TAG, "Failed restoring WebRTC camera after AR", it) }
        }
    }

    fun sendArControlMessage(payload: String): Boolean {
        val dc = arSyncDataChannel ?: return false
        if (dc.state() != DataChannel.State.OPEN) return false
        val bytes = payload.toByteArray(StandardCharsets.UTF_8)
        val buffer = DataChannel.Buffer(ByteBuffer.wrap(bytes), false)
        return runCatching { dc.send(buffer) }.getOrDefault(false)
    }

    suspend fun queryConnectionMetrics(): WebRtcConnectionMetrics = suspendCancellableCoroutine { cont ->
        val pc = peerConnection
        if (pc == null) {
            if (cont.isActive) cont.resume(WebRtcConnectionMetrics())
            return@suspendCancellableCoroutine
        }
        pc.getStats(RTCStatsCollectorCallback { report ->
            var fps = 0f
            var bytes = 0L
            var rttMs = 0f
            var lost = 0L
            report.statsMap.values.forEach { stats ->
                when (stats.type) {
                    "inbound-rtp" -> {
                        val kind = stats.members["kind"] as? String ?: stats.members["mediaType"] as? String
                        if (kind == "video") {
                            (stats.members["framesPerSecond"] as? Number)?.let { fps = it.toFloat() }
                            (stats.members["bytesReceived"] as? Number)?.let { bytes += it.toLong() }
                            (stats.members["packetsLost"] as? Number)?.let { lost += it.toLong() }
                        }
                    }
                    "candidate-pair" -> {
                        val nominated = stats.members["nominated"] as? Boolean == true
                        val state = stats.members["state"] as? String
                        if (nominated || state == "succeeded") {
                            (stats.members["currentRoundTripTime"] as? Number)?.let { rttSec ->
                                rttMs = rttSec.toFloat() * 1000f
                            }
                        }
                    }
                }
            }
            if (cont.isActive) {
                cont.resume(
                    WebRtcConnectionMetrics(
                        inboundVideoFps = fps,
                        totalBytesReceived = bytes,
                        rttMs = rttMs,
                        packetsLost = lost
                    )
                )
            }
        })
    }

    fun switchCamera() {
        if (isCameraPausedForAr) return
        val capturer = cameraCapturer ?: return
        capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                _isFrontCamera.value = isFrontCamera
            }

            override fun onCameraSwitchError(errorDescription: String?) {
                Log.w(TAG, "Camera switch error: $errorDescription")
            }
        })
    }

    fun closeCall() = synchronized(sessionLock) {
        synchronized(iceLock) {
            isRemoteDescriptionSet = false
            pendingRemoteCandidates.clear()
            bufferedLocalCandidates.clear()
            processedCandidateIds.clear()
            processedCandidateFingerprints.clear()
        }

        _remoteVideoTrack.value = null
        _localVideoTrack.value = null
        _isDataChannelOpen.value = false
        isCameraPausedForAr = false
        cameraWasEnabledBeforeAr = true

        processingObserver = null

        runCatching { arSyncDataChannel?.unregisterObserver() }
        runCatching { arSyncDataChannel?.close() }
        runCatching { arSyncDataChannel?.dispose() }
        arSyncDataChannel = null

        runCatching { cameraCapturer?.stopCapture() }
        runCatching { cameraCapturer?.dispose() }
        cameraCapturer = null

        runCatching { surfaceTextureHelper?.dispose() }
        surfaceTextureHelper = null

        runCatching { localVideoTrackInternal?.dispose() }
        localVideoTrackInternal = null

        runCatching { videoSource?.dispose() }
        videoSource = null

        runCatching { localAudioTrackInternal?.dispose() }
        localAudioTrackInternal = null

        runCatching { audioSource?.dispose() }
        audioSource = null

        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null

        _connectionState.value = PeerConnection.IceConnectionState.CLOSED
        _isMuted.value = false
        _isFrontCamera.value = true
    }

    fun destroy() {
        closeCall()
        runCatching { peerConnectionFactory?.dispose() }
        peerConnectionFactory = null
        synchronized(eglLock) {
            runCatching { eglBaseInstance?.release() }
            eglBaseInstance = null
        }
    }

    private fun attachDataChannel(dc: DataChannel) {
        runCatching { arSyncDataChannel?.unregisterObserver() }
        arSyncDataChannel = dc
        _isDataChannelOpen.value = dc.state() == DataChannel.State.OPEN
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit

            override fun onStateChange() {
                _isDataChannelOpen.value = dc.state() == DataChannel.State.OPEN
            }

            override fun onMessage(buffer: DataChannel.Buffer?) {
                val msgBuf = buffer?.data ?: return
                val bytes = ByteArray(msgBuf.remaining())
                msgBuf.get(bytes)
                val text = String(bytes, StandardCharsets.UTF_8)
                _incomingArControlMessages.tryEmit(text)
            }
        })
    }

    private fun createCameraCapturer(): CameraVideoCapturer? {
        val enumerator: CameraEnumerator = if (Camera2Enumerator.isSupported(appContext)) {
            Camera2Enumerator(appContext)
        } else {
            Camera1Enumerator(false)
        }
        val names = enumerator.deviceNames
        val frontName = names.firstOrNull { enumerator.isFrontFacing(it) }
        val backName = names.firstOrNull { !enumerator.isFrontFacing(it) }

        val chosen = frontName ?: backName ?: return null
        _isFrontCamera.value = chosen == frontName
        return enumerator.createCapturer(chosen, null)
    }

    private val peerObserver = object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate?) {
            candidate ?: return
            val model = IceCandidateModel(
                sdpMid = candidate.sdpMid,
                sdpMLineIndex = candidate.sdpMLineIndex,
                candidate = candidate.sdp
            )
            synchronized(iceLock) {
                bufferedLocalCandidates.add(model)
            }
            _localIceCandidates.tryEmit(model)
        }

        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
            newState ?: return
            Log.d(TAG, "ICE connection state -> $newState")
            _connectionState.value = newState
        }

        override fun onTrack(transceiver: RtpTransceiver?) {
            val track = transceiver?.receiver?.track()
            if (track is VideoTrack) {
                track.setEnabled(true)
                _remoteVideoTrack.value = track
            }
        }

        override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
            val track = receiver?.track()
            if (track is VideoTrack) {
                track.setEnabled(true)
                _remoteVideoTrack.value = track
            }
        }

        override fun onSignalingChange(newState: PeerConnection.SignalingState?) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
        override fun onAddStream(stream: MediaStream?) = Unit
        override fun onRemoveStream(stream: MediaStream?) = Unit
        override fun onDataChannel(dataChannel: DataChannel?) {
            dataChannel ?: return
            attachDataChannel(dataChannel)
        }
        override fun onRenegotiationNeeded() = Unit
    }

    private suspend fun PeerConnection.awaitCreateOffer(constraints: MediaConstraints): SessionDescription =
        suspendCancellableCoroutine { cont ->
            createOffer(object : SimpleSdpObserver() {
                override fun onCreateSuccess(desc: SessionDescription?) {
                    if (desc != null && cont.isActive) cont.resume(desc)
                }

                override fun onCreateFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("createOffer failed: $error"))
                }
            }, constraints)
        }

    private suspend fun PeerConnection.awaitCreateAnswer(constraints: MediaConstraints): SessionDescription =
        suspendCancellableCoroutine { cont ->
            createAnswer(object : SimpleSdpObserver() {
                override fun onCreateSuccess(desc: SessionDescription?) {
                    if (desc != null && cont.isActive) cont.resume(desc)
                }

                override fun onCreateFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("createAnswer failed: $error"))
                }
            }, constraints)
        }

    private suspend fun PeerConnection.awaitSetLocalDescription(sdp: SessionDescription) =
        suspendCancellableCoroutine { cont ->
            setLocalDescription(object : SimpleSdpObserver() {
                override fun onSetSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onSetFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("setLocalDescription failed: $error"))
                }
            }, sdp)
        }

    private suspend fun PeerConnection.awaitSetRemoteDescription(sdp: SessionDescription) =
        suspendCancellableCoroutine { cont ->
            setRemoteDescription(object : SimpleSdpObserver() {
                override fun onSetSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onSetFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("setRemoteDescription failed: $error"))
                }
            }, sdp)
        }

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetFailure(error: String?) = Unit
    }
}
