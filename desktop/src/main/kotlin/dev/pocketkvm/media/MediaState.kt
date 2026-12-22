package dev.pocketkvm.media

import dev.pocketkvm.core.CameraRequest
import dev.pocketkvm.core.JanusFeatures
import dev.pocketkvm.data.VideoMode

/** What the video, sound and camera are doing right now. */
data class MediaState(
    val mode: VideoMode = VideoMode.WEBRTC,
    /** Frames are arriving. */
    val live: Boolean = false,
    /** Size of the picture as shown, after rotation. */
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val kbps: Int = 0,
    /** Round trip to PiKVM, when known. */
    val rttMs: Int? = null,
    val problem: String? = null,
    /** Null until PiKVM has said what it can do. */
    val features: JanusFeatures? = null,
    val soundLevel: Float = 0f,
    val micLevel: Float = 0f,
    val micLive: Boolean = false,
    /** The picture the remote computer asked its webcam for; null while nothing there uses it. */
    val cameraRequest: CameraRequest? = null,
    val cameraLive: Boolean = false,
    val cameraProblem: String? = null,
    val micProblem: String? = null,
)
