package dev.pocketkvm.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import dev.pocketkvm.core.CameraRequest
import dev.pocketkvm.core.JanusClient
import dev.pocketkvm.core.JanusEvent
import dev.pocketkvm.core.JanusFeatures
import dev.pocketkvm.core.KvmClient
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.EglBase
import org.webrtc.H264EncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsReport
import org.webrtc.RtpParameters
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What to negotiate. Changing any of it means a new connection, as in the web UI. */
data class WebRtcConfig(
    val orientation: Int = 0,
    val sound: Boolean = false,
    val mic: Boolean = false,
    val micRaw: Boolean = false,
    val camera: Boolean = false,
    val cameraFront: Boolean = true,
)

/** Fans frames out to whichever views are on screen, so a view can come and go without reconnecting. */
class FrameHub : VideoSink {
    private val sinks = CopyOnWriteArraySet<VideoSink>()
    override fun onFrame(frame: VideoFrame) = sinks.forEach { it.onFrame(frame) }
    fun add(s: VideoSink) { sinks += s }
    fun remove(s: VideoSink) { sinks -= s }
}

class WebRtcPlayer(
    private val context: Context,
    private val client: KvmClient,
    private val route: AudioRoute,
    private val update: ((MediaState) -> MediaState) -> Unit,
) {
    val screen = FrameHub()
    /** The user's own camera, exactly as the remote computer gets it. */
    val selfView = FrameHub()

    @Volatile private var volume = 1.0
    @Volatile private var remoteAudio: AudioTrack? = null

    private val audioLock = Any()

    fun setVolume(percent: Int) = synchronized(audioLock) {
        volume = percent / 100.0
        remoteAudio?.setVolume(volume)
    }

    /**
     * WebRTC objects are thin handles to native memory: using one after it is freed crashes the app.
     * So everything about a connection runs on this one thread, and its helpers end before it is freed.
     */
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "webrtc-control") }.asCoroutineDispatcher()

    /** Streams until cancelled, and throws when the connection fails. Returns when it has to be renegotiated. */
    suspend fun run(cfg: WebRtcConfig): Unit = withContext(thread) { session(cfg) }

    /** Ends the thread. Only once nothing runs any more. */
    fun close() = thread.close()

    private suspend fun session(cfg: WebRtcConfig): Unit = coroutineScope {
        val events = Channel<JanusEvent>(Channel.UNLIMITED)
        val janus = JanusClient(client.patient, client.request("janus/ws"), this) { events.trySend(it) }
        val peer = Peer(cfg, janus, events)
        var stats: Job? = null
        try {
            janus.open()
            janus.requestFeatures()
            // Versions of the plugin older than microphone support answer this with an error
            val features = withTimeoutOrNull(4000) {
                for (e in events) when (e) {
                    is JanusEvent.Features -> return@withTimeoutOrNull e.features
                    is JanusEvent.Closed -> throw e.cause ?: IOException("Janus closed the connection")
                    is JanusEvent.Error -> return@withTimeoutOrNull null
                    else -> {}
                }
                null
            } ?: JanusFeatures()
            val camera = features.camera.request.takeIf { cfg.camera && features.camera.enabled && granted(Manifest.permission.CAMERA) }
            val mic = cfg.mic && features.mic && granted(Manifest.permission.RECORD_AUDIO)
            val sound = cfg.sound && features.audio
            update { it.copy(features = features, cameraRequest = features.camera.request, micLive = false, cameraLive = false, cameraProblem = null) }
            peer.create(features, sound, mic, camera)
            janus.watch(sound, mic, camera != null, cfg.orientation)
            stats = launch { peer.watchStats() }

            for (e in events) when (e) {
                is JanusEvent.Offer -> peer.answer(e.sdp)
                is JanusEvent.Candidate -> peer.addCandidate(IceCandidate(e.mid.orEmpty(), e.index, e.sdp))
                // The remote computer opened or closed the webcam: only a fresh offer can add or drop it
                is JanusEvent.Camera -> {
                    if (e.action == "offline") update { it.copy(cameraRequest = null) }
                    if (cfg.camera && ((e.action == "online" && camera == null) || (e.action != "online" && camera != null))) return@coroutineScope
                    if (e.action == "online") janus.requestFeatures()
                }
                is JanusEvent.Features -> update { it.copy(cameraRequest = e.features.camera.request) }
                is JanusEvent.Error -> {
                    update { it.copy(problem = e.message) }
                    delay(2000)
                    janus.stop()
                    janus.watch(sound, mic, camera != null, cfg.orientation)
                }
                is JanusEvent.Hangup -> throw IOException("Video connection dropped" + if (e.reason.isBlank()) "" else ": ${e.reason}")
                is JanusEvent.Closed -> throw e.cause ?: IOException("Janus closed the connection")
                JanusEvent.Started, JanusEvent.Stopped -> {}
            }
        } finally {
            janus.close()
            withContext(NonCancellable) { stats?.cancelAndJoin() }
            peer.close()
            update { it.copy(live = false, micLive = false, cameraLive = false, soundLevel = 0f, micLevel = 0f, fps = 0, kbps = 0) }
        }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    /** Everything native that belongs to one connection. */
    private inner class Peer(val cfg: WebRtcConfig, val janus: JanusClient, val events: Channel<JanusEvent>) {
        private var adm: JavaAudioDeviceModule? = null
        private var factory: PeerConnectionFactory? = null
        private var pc: PeerConnection? = null
        private var capturer: CameraVideoCapturer? = null
        private var textures: SurfaceTextureHelper? = null
        private val encoders = H264EncoderFactory(egl.eglBaseContext)
        private val cleanup = ArrayDeque<() -> Unit>()
        private var micTrack: AudioTrack? = null
        private var cameraTrack: VideoTrack? = null
        private val frames = AtomicInteger()
        private var tapped: VideoTrack? = null

        private val counter = VideoSink { f ->
            frames.incrementAndGet()
            val w = f.rotatedWidth
            val h = f.rotatedHeight
            update { if (it.live && it.width == w && it.height == h) it else it.copy(live = true, width = w, height = h, problem = null) }
            screen.onFrame(f)
        }

        fun create(features: JanusFeatures, sound: Boolean, mic: Boolean, camera: CameraRequest?) {
            init(context)
            if (mic) {
                route.startCall()
                cleanup.addFirst(route::endCall)
            }
            val audio = JavaAudioDeviceModule.builder(context)
                .setUseStereoOutput(true)
                .setAudioSource(if (cfg.micRaw) MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setUseHardwareAcousticEchoCanceler(!cfg.micRaw && JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported())
                .setUseHardwareNoiseSuppressor(!cfg.micRaw && JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported())
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(if (mic) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                        .setContentType(if (mic) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                .createAudioDeviceModule()
            adm = audio
            val f = PeerConnectionFactory.builder()
                .setAudioDeviceModule(audio)
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
                .setVideoEncoderFactory(encoders)
                .createPeerConnectionFactory()
            factory = f

            val rtc = PeerConnection.RTCConfiguration(
                features.ice.url?.takeIf { it.isNotBlank() }?.let { listOf(PeerConnection.IceServer.builder(it).createIceServer()) }.orEmpty(),
            ).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
            }
            pc = f.createPeerConnection(rtc, observer) ?: throw IOException("WebRTC could not start")

            if (mic) {
                val on = if (cfg.micRaw) "false" else "true"
                val constraints = MediaConstraints().apply {
                    listOf("googEchoCancellation", "googNoiseSuppression", "googAutoGainControl", "googHighpassFilter")
                        .forEach { mandatory += MediaConstraints.KeyValuePair(it, on) }
                }
                val source = f.createAudioSource(constraints)
                cleanup.addFirst(source::dispose)
                micTrack = f.createAudioTrack("mic", source)
            }
            if (camera != null) startCamera(f, camera)
        }

        private fun startCamera(f: PeerConnectionFactory, req: CameraRequest) {
            val cameras = Camera2Enumerator(context)
            val name = cameras.deviceNames.firstOrNull { cameras.isFrontFacing(it) == cfg.cameraFront } ?: cameras.deviceNames.firstOrNull()
            if (name == null) {
                update { it.copy(cameraProblem = "This device has no camera") }
                return
            }
            // Offering a camera we can't encode would make PiKVM drop the picture as well
            if (!encoders.available) {
                update { it.copy(cameraProblem = "This device can't encode H.264, which PiKVM needs") }
                return
            }
            val source = f.createVideoSource(false)
            cleanup.addFirst(source::dispose)
            source.setVideoProcessor(ExactSizeProcessor(req.resolution.width, req.resolution.height))
            val cap = cameras.createCapturer(name, object : CameraVideoCapturer.CameraEventsHandler {
                override fun onCameraError(error: String?) = problem(error)
                override fun onCameraDisconnected() = problem("Another app took the camera")
                override fun onCameraFreezed(error: String?) = problem(error)
                override fun onCameraOpening(name: String?) {}
                override fun onFirstFrameAvailable() { update { it.copy(cameraLive = true, cameraProblem = null) } }
                override fun onCameraClosed() {}
                private fun problem(e: String?) { update { it.copy(cameraLive = false, cameraProblem = e ?: "The camera stopped") } }
            })
            val helper = SurfaceTextureHelper.create("camera", egl.eglBaseContext)
            cap.initialize(helper, context, source.capturerObserver)
            cap.startCapture(req.resolution.width, req.resolution.height, req.fps.coerceIn(5, 30))
            capturer = cap
            textures = helper
            cameraTrack = f.createVideoTrack("cam", source).apply { addSink(selfView) }
        }

        private var early: MutableList<IceCandidate>? = ArrayList()

        /** WebRTC refuses addresses before it knows the offer, so those that arrive first wait. */
        fun addCandidate(c: IceCandidate) { early?.add(c) ?: pc?.addIceCandidate(c) }

        suspend fun answer(offer: String) {
            val pc = pc ?: return
            pc.apply(SessionDescription(SessionDescription.Type.OFFER, offer), local = false)
            early?.forEach(pc::addIceCandidate)
            early = null
            for (t in pc.transceivers) {
                val track: MediaStreamTrack = when (t.mediaType) {
                    MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO -> cameraTrack
                    MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO -> micTrack
                    else -> null
                } ?: continue
                t.sender.setTrack(track, false)
                t.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV
                if (track is VideoTrack) t.sender.parameters?.let { p ->
                    p.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
                    t.sender.parameters = p
                }
            }
            val draft = pc.createAnswer()
            // Without this, WebRTC plays Opus in mono: https://issues.webrtc.org/issues/41481053
            val answer = SessionDescription(draft.type, draft.description.replace("useinbandfec=1", "useinbandfec=1;stereo=1"))
            pc.apply(answer, local = true)
            janus.start(answer.description)
            update { it.copy(micLive = micTrack != null) }
        }

        private val observer = object : PeerConnection.Observer {
            override fun onIceCandidate(c: IceCandidate) = janus.trickle(c.sdpMid, c.sdpMLineIndex, c.sdp)
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {
                if (s == PeerConnection.IceGatheringState.COMPLETE) janus.trickleDone()
            }
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
                if (s == PeerConnection.PeerConnectionState.FAILED) {
                    events.trySend(JanusEvent.Closed(IOException("No direct route to PiKVM for WebRTC. Direct H.264 may work here.")))
                }
            }
            override fun onTrack(t: RtpTransceiver) {
                when (val track = t.receiver.track()) {
                    is VideoTrack -> { tapped = track; track.addSink(counter) }
                    is AudioTrack -> synchronized(audioLock) { remoteAudio = track; track.setVolume(volume) }
                    else -> {}
                }
            }
            override fun onSignalingChange(s: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {}
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) {}
            override fun onAddStream(s: MediaStream) {}
            override fun onRemoveStream(s: MediaStream) {}
            override fun onDataChannel(d: DataChannel) {}
            override fun onRenegotiationNeeded() {}
        }

        /** Once a second: figures for the status line, and a nudge when data arrives but no picture. */
        suspend fun watchStats() = coroutineScope {
            var lastBytes = 0L
            var lastFrames = 0
            var lastAt = System.nanoTime()
            var stuck = 0
            var tick = 0
            while (isActive) {
                delay(250)
                val report = pc?.stats() ?: return@coroutineScope
                val all = report.statsMap.values
                fun level(type: String, kind: String) =
                    all.firstOrNull { it.type == type && it.members["kind"] == kind }?.members?.get("audioLevel") as? Double ?: 0.0
                val soundLevel = level("inbound-rtp", "audio").toFloat()
                val micLevel = level("media-source", "audio").toFloat()
                if (++tick % 4 != 0) {
                    update { it.copy(soundLevel = soundLevel, micLevel = micLevel) }
                    continue
                }
                val bytes = all.filter { it.type == "inbound-rtp" }.sumOf { (it.members["bytesReceived"] as? Number)?.toLong() ?: 0 }
                val rtt = all.firstOrNull { it.type == "candidate-pair" && it.members["nominated"] == true }
                    ?.members?.get("currentRoundTripTime") as? Double
                val at = System.nanoTime()
                val secs = (at - lastAt) / 1e9
                val shown = frames.get()
                val kbps = ((bytes - lastBytes) * 8 / 1000 / secs).toInt()
                val fps = ((shown - lastFrames) / secs).roundToInt()
                update { it.copy(soundLevel = soundLevel, micLevel = micLevel, kbps = kbps, fps = fps, rttMs = rtt?.let { s -> (s * 1000).toInt() }) }
                if (kbps > 0 && shown == lastFrames) {
                    // Every second at first, then less often so a slow link isn't flooded
                    if (stuck < 3 || stuck % 5 == 0) janus.requestKeyframe()
                    stuck++
                } else {
                    stuck = 0
                }
                lastBytes = bytes
                lastFrames = shown
                lastAt = at
            }
        }

        fun close() {
            synchronized(audioLock) { remoteAudio = null }
            runCatching { capturer?.stopCapture() }
            runCatching { tapped?.removeSink(counter) }
            pc?.dispose() // Received tracks go with it; the ones we send are ours to free, tracks before sources
            cameraTrack?.dispose()
            micTrack?.dispose()
            capturer?.dispose()
            textures?.dispose()
            cleanup.forEach { runCatching(it) }
            factory?.dispose()
            adm?.release()
            pc = null
            capturer = null
            factory = null
        }
    }

    companion object {
        val egl: EglBase by lazy { EglBase.create() }
        private var ready = false

        @Synchronized private fun init(context: Context) {
            if (ready) return
            ready = true
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions(),
            )
        }
    }
}

private suspend fun PeerConnection.createAnswer(): SessionDescription = suspendCancellableCoroutine { cont ->
    createAnswer(object : SdpObserver {
        override fun onCreateSuccess(d: SessionDescription) { cont.resume(d) }
        override fun onCreateFailure(e: String?) { cont.resumeWithException(IOException("WebRTC answer failed: $e")) }
        override fun onSetSuccess() {}
        override fun onSetFailure(e: String?) {}
    }, MediaConstraints())
}

private suspend fun PeerConnection.apply(d: SessionDescription, local: Boolean): Unit = suspendCancellableCoroutine { cont ->
    val o = object : SdpObserver {
        override fun onSetSuccess() { cont.resume(Unit) }
        override fun onSetFailure(e: String?) {
            Log.w("WebRtcPlayer", "SDP refused: $e")
            cont.resumeWithException(IOException("WebRTC negotiation failed: $e"))
        }
        override fun onCreateSuccess(d: SessionDescription) {}
        override fun onCreateFailure(e: String?) {}
    }
    if (local) setLocalDescription(o, d) else setRemoteDescription(o, d)
}

private suspend fun PeerConnection.stats(): RTCStatsReport? {
    val done = CompletableDeferred<RTCStatsReport>()
    getStats { done.complete(it) }
    return withTimeoutOrNull(2000) { done.await() }
}
