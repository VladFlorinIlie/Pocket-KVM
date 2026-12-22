package dev.pocketkvm.media

import dev.onvoid.webrtc.CreateSessionDescriptionObserver
import dev.onvoid.webrtc.PeerConnectionFactory
import dev.onvoid.webrtc.PeerConnectionObserver
import dev.onvoid.webrtc.RTCAnswerOptions
import dev.onvoid.webrtc.RTCBundlePolicy
import dev.onvoid.webrtc.RTCConfiguration
import dev.onvoid.webrtc.RTCContinualGatheringPolicy
import dev.onvoid.webrtc.RTCDegradationPreference
import dev.onvoid.webrtc.RTCIceCandidate
import dev.onvoid.webrtc.RTCIceGatheringState
import dev.onvoid.webrtc.RTCIceServer
import dev.onvoid.webrtc.RTCPeerConnection
import dev.onvoid.webrtc.RTCPeerConnectionState
import dev.onvoid.webrtc.RTCRtcpMuxPolicy
import dev.onvoid.webrtc.RTCRtpTransceiver
import dev.onvoid.webrtc.RTCRtpTransceiverDirection
import dev.onvoid.webrtc.RTCSdpType
import dev.onvoid.webrtc.RTCSessionDescription
import dev.onvoid.webrtc.RTCStatsReport
import dev.onvoid.webrtc.RTCStatsType
import dev.onvoid.webrtc.RTCTcpCandidatePolicy
import dev.onvoid.webrtc.SetSessionDescriptionObserver
import dev.onvoid.webrtc.internal.DisposableNativeObject
import dev.onvoid.webrtc.media.FourCC
import dev.onvoid.webrtc.media.MediaDevices
import dev.onvoid.webrtc.media.MediaStreamTrack
import dev.onvoid.webrtc.media.audio.AudioDevice
import dev.onvoid.webrtc.media.audio.AudioDeviceModule
import dev.onvoid.webrtc.media.audio.AudioDeviceModuleBase
import dev.onvoid.webrtc.media.audio.AudioOptions
import dev.onvoid.webrtc.media.audio.AudioTrack
import dev.onvoid.webrtc.media.audio.HeadlessAudioDeviceModule
import dev.onvoid.webrtc.media.video.CustomVideoSource
import dev.onvoid.webrtc.media.video.VideoBufferConverter
import dev.onvoid.webrtc.media.video.VideoFrame
import dev.onvoid.webrtc.media.video.VideoFrameAccess
import dev.onvoid.webrtc.media.video.VideoTrack
import dev.onvoid.webrtc.media.video.VideoTrackSink
import dev.pocketkvm.core.CameraRequest
import dev.pocketkvm.core.JanusClient
import dev.pocketkvm.core.JanusEvent
import dev.pocketkvm.core.JanusFeatures
import dev.pocketkvm.core.KvmClient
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
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/** What to negotiate. Changing any of it means a new connection, as in the web UI. */
data class WebRtcConfig(
    val orientation: Int = 0,
    val sound: Boolean = false,
    val mic: Boolean = false,
    val micRaw: Boolean = false,
    val camera: Boolean = false,
    val speakerId: String = "",
    val micId: String = "",
    val cameraId: String = "",
)

class WebRtcPlayer(
    private val client: KvmClient,
    private val screen: VideoScreen,
    private val cameras: CameraSource = RealCamera,
    private val update: ((MediaState) -> MediaState) -> Unit,
) {
    /** The user's own camera, exactly as the remote computer gets it. */
    val selfView = VideoScreen()

    @Volatile private var volume = 1.0
    @Volatile private var micMuted = false
    private var remoteAudio: AudioTrack? = null
    private var localAudio: AudioTrack? = null
    private val audioLock = Any()

    fun setVolume(percent: Int) = synchronized(audioLock) {
        volume = percent / 100.0
        remoteAudio?.setVolume(volume)
    }

    /** Silences the microphone at once, without a new connection. */
    fun setMicMuted(on: Boolean) = synchronized(audioLock) {
        micMuted = on
        localAudio?.setEnabled(!on)
    }

    /**
     * WebRTC objects are thin handles to native memory: using one after it is freed crashes the app.
     * So everything about a connection runs on this one thread, and its helpers end before it is freed.
     */
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "webrtc-control").apply { isDaemon = true } }.asCoroutineDispatcher()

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
            val camera = features.camera.request.takeIf { cfg.camera && features.camera.enabled }
            val mic = cfg.mic && features.mic
            val sound = cfg.sound && features.audio
            update { it.copy(features = features, cameraRequest = features.camera.request, micLive = false, cameraLive = false, cameraProblem = null, micProblem = null) }
            peer.create(features, sound, mic, camera)
            janus.watch(sound, peer.hasMic, camera != null, cfg.orientation)
            stats = launch { peer.watchStats() }

            for (e in events) when (e) {
                is JanusEvent.Offer -> peer.answer(e.sdp)
                is JanusEvent.Candidate -> peer.addCandidate(RTCIceCandidate(e.mid.orEmpty(), e.index, e.sdp))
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
                    janus.watch(sound, peer.hasMic, camera != null, cfg.orientation)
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

    /** Everything native that belongs to one connection. */
    private inner class Peer(val cfg: WebRtcConfig, val janus: JanusClient, val events: Channel<JanusEvent>) {
        private var adm: AudioDeviceModuleBase? = null
        private var factory: PeerConnectionFactory? = null
        private var pc: RTCPeerConnection? = null
        private var webcam: AutoCloseable? = null
        private val cleanup = ArrayDeque<() -> Unit>()
        private var micTrack: AudioTrack? = null
        private var cameraTrack: VideoTrack? = null
        private val frames = AtomicInteger()
        private var tapped: VideoTrack? = null
        /** Guards the camera's source: its frames come on a thread of their own. */
        private val cameraLock = Any()

        val hasMic: Boolean get() = micTrack != null

        private val counter = VideoTrackSink { f ->
            frames.incrementAndGet()
            val across = f.rotation % 180 != 0
            val w = if (across) f.buffer.height else f.buffer.width
            val h = if (across) f.buffer.width else f.buffer.height
            // The frame is ours to release, or its memory is never freed
            try { show(screen, f) } finally { f.release() }
            update { if (it.live && it.width == w && it.height == h) it else it.copy(live = true, width = w, height = h, problem = null) }
        }

        fun create(features: JanusFeatures, sound: Boolean, mic: Boolean, camera: CameraRequest?) {
            val microphone = if (mic) pick(cfg.micId, MediaDevices::getAudioCaptureDevices, MediaDevices::getDefaultAudioCaptureDevice) else null
            val speaker = if (sound) pick(cfg.speakerId, MediaDevices::getAudioRenderDevices, MediaDevices::getDefaultAudioRenderDevice) else null
            if (mic && microphone == null) update { it.copy(micProblem = "This computer has no microphone") }

            // Without anything to play or record on, WebRTC's stand-in keeps the rest working
            val audio = if (speaker == null && microphone == null) HeadlessAudioDeviceModule() else AudioDeviceModule()
            adm = audio
            val f = PeerConnectionFactory.builder().setAudioDeviceModule(audio).build()
            factory = f
            // WebRTC picks devices by itself while starting, so ours have to be set after that
            speaker?.let { d -> runCatching { audio.setPlayoutDevice(d) } }
            microphone?.let { d -> runCatching { audio.setRecordingDevice(d) } }

            val rtc = RTCConfiguration().apply {
                features.ice.url?.takeIf { it.isNotBlank() }?.let { u -> iceServers.add(RTCIceServer().apply { urls.add(u) }) }
                bundlePolicy = RTCBundlePolicy.MAX_BUNDLE
                rtcpMuxPolicy = RTCRtcpMuxPolicy.REQUIRE
                continualGatheringPolicy = RTCContinualGatheringPolicy.GATHER_CONTINUALLY
                tcpCandidatePolicy = RTCTcpCandidatePolicy.ENABLED
            }
            pc = f.createPeerConnection(rtc, observer) ?: throw IOException("WebRTC could not start")

            if (microphone != null) {
                val clean = !cfg.micRaw
                val source = f.createAudioSource(AudioOptions().apply { echoCancellation = clean; noiseSuppression = clean; autoGainControl = clean; highpassFilter = clean })
                cleanup.addFirst(source::dispose)
                synchronized(audioLock) {
                    val track = f.createAudioTrack("mic", source)
                    track.isEnabled = !micMuted
                    micTrack = track
                    localAudio = track
                }
            }
            if (camera != null) startCamera(f, camera)
        }

        private fun pick(id: String, all: () -> List<AudioDevice>, usual: () -> AudioDevice?): AudioDevice? {
            val list = runCatching(all).getOrDefault(emptyList())
            return list.firstOrNull { it.descriptor == id && id.isNotEmpty() } ?: runCatching(usual).getOrNull() ?: list.firstOrNull()
        }

        private fun startCamera(f: PeerConnectionFactory, req: CameraRequest) {
            val source = CustomVideoSource()
            cleanup.addFirst(source::dispose)
            val pace = Pace(req.fps)
            var open = true
            try {
                val running = cameras.start(cfg.cameraId, req) { raw ->
                    if (pace.take(System.nanoTime())) synchronized(cameraLock) {
                        if (open) {
                            val exact = fit(raw, req.resolution.width, req.resolution.height)
                            try {
                                source.pushFrame(exact)
                                show(selfView, exact)
                            } finally {
                                exact.release()
                            }
                            update { if (it.cameraLive) it else it.copy(cameraLive = true, cameraProblem = null) }
                        }
                    }
                }
                // Frames must have stopped before the source they go to is freed
                webcam = AutoCloseable {
                    synchronized(cameraLock) { open = false }
                    running.close()
                    selfView.clear()
                }
            } catch (e: IOException) {
                update { it.copy(cameraProblem = e.message) }
            }
            cameraTrack = f.createVideoTrack("cam", source)
        }

        /** What the library hands out counts as in use until it is given back, and what is in use can't be freed. */
        private val borrowed = ConcurrentLinkedQueue<DisposableNativeObject>()
        private fun <T : DisposableNativeObject> borrow(o: T): T = o.also { borrowed += it }

        private var early: MutableList<RTCIceCandidate>? = ArrayList()

        /** WebRTC refuses addresses before it knows the offer, so those that arrive first wait. */
        fun addCandidate(c: RTCIceCandidate) { early?.add(c) ?: pc?.addIceCandidate(c) }

        suspend fun answer(offer: String) {
            val pc = pc ?: return
            pc.apply(RTCSessionDescription(RTCSdpType.OFFER, offer), local = false)
            early?.forEach(pc::addIceCandidate)
            early = null
            for (t in pc.transceivers) {
                val sender = borrow(borrow(t).sender)
                val track: MediaStreamTrack = when (borrow(t.receiver).track?.kind) {
                    MediaStreamTrack.VIDEO_TRACK_KIND -> cameraTrack
                    MediaStreamTrack.AUDIO_TRACK_KIND -> micTrack
                    else -> null
                } ?: continue
                sender.replaceTrack(track)
                t.direction = RTCRtpTransceiverDirection.SEND_RECV
                if (track is VideoTrack) sender.parameters?.let { p ->
                    p.degradationPreference = RTCDegradationPreference.MAINTAIN_RESOLUTION
                    sender.parameters = p
                }
            }
            val draft = pc.createAnswer()
            // Without this, WebRTC plays Opus in mono: https://issues.webrtc.org/issues/41481053
            val answer = RTCSessionDescription(draft.sdpType, draft.sdp.replace("useinbandfec=1", "useinbandfec=1;stereo=1"))
            pc.apply(answer, local = true)
            janus.start(answer.sdp)
            update { it.copy(micLive = micTrack != null) }
        }

        private val observer = object : PeerConnectionObserver {
            override fun onIceCandidate(c: RTCIceCandidate) = janus.trickle(c.sdpMid, c.sdpMLineIndex, c.sdp)
            override fun onIceGatheringChange(s: RTCIceGatheringState) { if (s == RTCIceGatheringState.COMPLETE) janus.trickleDone() }
            override fun onConnectionChange(s: RTCPeerConnectionState) {
                if (s == RTCPeerConnectionState.FAILED) {
                    events.trySend(JanusEvent.Closed(IOException("No direct route to PiKVM for WebRTC. Direct H.264 may work here.")))
                }
            }
            override fun onTrack(t: RTCRtpTransceiver) {
                when (val track = borrow(borrow(t).receiver).track) {
                    is VideoTrack -> { tapped = track; track.addSink(counter, VideoFrameAccess.SHARED) }
                    is AudioTrack -> synchronized(audioLock) { remoteAudio = track; track.setVolume(volume) }
                    else -> {}
                }
            }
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
                val all = report.stats.values
                fun level(type: RTCStatsType, kind: String) =
                    (all.firstOrNull { it.type == type && it.attributes["kind"] == kind }?.attributes?.get("audioLevel") as? Number)?.toFloat() ?: 0f
                val soundLevel = level(RTCStatsType.INBOUND_RTP, "audio")
                val micLevel = if (micMuted) 0f else level(RTCStatsType.MEDIA_SOURCE, "audio")
                if (++tick % 4 != 0) {
                    update { it.copy(soundLevel = soundLevel, micLevel = micLevel) }
                    continue
                }
                val bytes = all.filter { it.type == RTCStatsType.INBOUND_RTP }.sumOf { (it.attributes["bytesReceived"] as? Number)?.toLong() ?: 0 }
                val rtt = all.firstOrNull { it.type == RTCStatsType.CANDIDATE_PAIR && it.attributes["nominated"] == true }
                    ?.attributes?.get("currentRoundTripTime") as? Number
                val at = System.nanoTime()
                val secs = (at - lastAt) / 1e9
                val shown = frames.get()
                val kbps = ((bytes - lastBytes) * 8 / 1000 / secs).toInt()
                val fps = ((shown - lastFrames) / secs).roundToInt()
                update { it.copy(soundLevel = soundLevel, micLevel = micLevel, kbps = kbps, fps = fps, rttMs = rtt?.let { s -> (s.toDouble() * 1000).roundToInt() }) }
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
            synchronized(audioLock) { remoteAudio = null; localAudio = null }
            // One step failing must not keep the others from being done
            fun step(what: () -> Unit) { runCatching(what).onFailure { System.err.println("WebRTC clean-up: $it") } }
            step { webcam?.close() }
            step { tapped?.removeSink(counter) }
            step { pc?.close() } // Received tracks go with it; the ones we send are ours to free, tracks before sources
            borrowed.forEach { step(it::dispose) }
            step { cameraTrack?.dispose() }
            step { micTrack?.dispose() }
            cleanup.forEach { step(it) }
            step { factory?.dispose() }
            step { adm?.dispose() }
            pc = null
            webcam = null
            factory = null
        }
    }

    private fun show(on: VideoScreen, f: VideoFrame) {
        if (on.watched) on.show(f.buffer.width, f.buffer.height, f.rotation) { to -> VideoBufferConverter.convertFromI420(f.buffer, to, FourCC.ARGB) }
    }
}

private suspend fun RTCPeerConnection.createAnswer(): RTCSessionDescription = suspendCancellableCoroutine { cont ->
    createAnswer(RTCAnswerOptions(), object : CreateSessionDescriptionObserver {
        override fun onSuccess(d: RTCSessionDescription) { cont.resume(d) }
        override fun onFailure(e: String?) { cont.resumeWithException(IOException("WebRTC answer failed: $e")) }
    })
}

private suspend fun RTCPeerConnection.apply(d: RTCSessionDescription, local: Boolean): Unit = suspendCancellableCoroutine { cont ->
    val o = object : SetSessionDescriptionObserver {
        override fun onSuccess() { cont.resume(Unit) }
        override fun onFailure(e: String?) { cont.resumeWithException(IOException("WebRTC negotiation failed: $e")) }
    }
    if (local) setLocalDescription(d, o) else setRemoteDescription(d, o)
}

private suspend fun RTCPeerConnection.stats(): RTCStatsReport? {
    val done = CompletableDeferred<RTCStatsReport>()
    getStats { done.complete(it) }
    return withTimeoutOrNull(2000) { done.await() }
}
