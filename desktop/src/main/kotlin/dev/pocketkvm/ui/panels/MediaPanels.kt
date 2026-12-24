package dev.pocketkvm.ui.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.pocketkvm.core.encoderHoldsBack
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.isUnplugged
import dev.pocketkvm.data.MuteHotkey
import dev.pocketkvm.data.Here
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.media.Plugged
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.session.ViewState
import dev.pocketkvm.system.Desktop
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.Ask
import dev.pocketkvm.ui.Buttons
import dev.pocketkvm.ui.ChoiceRow
import dev.pocketkvm.ui.Group
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.Level
import dev.pocketkvm.ui.Note
import dev.pocketkvm.ui.PickRow
import dev.pocketkvm.ui.Question
import dev.pocketkvm.ui.SliderRow
import dev.pocketkvm.ui.SwitchRow
import dev.pocketkvm.ui.Tone
import dev.pocketkvm.ui.microphone
import dev.pocketkvm.ui.webcam
import dev.pocketkvm.ui.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

@Composable
fun SoundPanel(kvm: Kvm, open: (Panel) -> Unit, selfView: @Composable (Modifier) -> Unit) {
    val s by kvm.settings.collectAsState()
    val m by kvm.media.collectAsState()
    val hw by kvm.hardware.collectAsState()
    val muted by kvm.micMuted.collectAsState()
    val state by kvm.state.collectAsState()
    if (state.streamer?.features?.h264 == false) return Note("Sound, microphone and camera come with H.264 video. This PiKVM has no H.264.")
    if (m.mode != VideoMode.WEBRTC) {
        Note("Sound, microphone and camera need the WebRTC video mode.")
        Buttons { Act("Switch to WebRTC", Modifier.weight(1f)) { kvm.configure { it.copy(videoMode = VideoMode.WEBRTC) } } }
        return
    }
    val f = m.features
    val micOff = f?.mic != false && state.isUnplugged(KvmClient.MICROPHONE)
    val cameraOff = f?.camera?.enabled != false && state.isUnplugged(KvmClient.CAMERA)

    /** What is plugged in, plus the chosen one if it isn't right now. */
    fun choices(all: List<Plugged>, usual: String?, chosen: String, first: String, none: String): List<Pair<String, String>> = buildList {
        add("" to (all.firstOrNull { it.id == usual }?.let { "$first (${it.name})" } ?: if (all.isEmpty()) none else first))
        all.forEach { add(it.id to it.name) }
        if (chosen.isNotEmpty() && all.none { it.id == chosen }) add(chosen to "Not plugged in")
    }

    Group("Sound from the computer") {
        if (f?.audio == false) Note("This PiKVM isn't set up to capture sound.")
        SwitchRow("Play sound", s.sound, f?.audio != false) { on -> kvm.configure { it.copy(sound = on) } }
        if (s.sound) {
            PickRow("Speaker", choices(hw.speakers, hw.defaultSpeaker, s.speakerId, "As in ${Here.name}", "None found"), s.speakerId, below = true) { v -> kvm.configure { it.copy(speakerId = v) } }
            SliderRow("Volume", s.volume, 0..100, 5, format = { "$it%" }) { v -> kvm.configure { it.copy(volume = v) } }
            Level(m.soundLevel, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).height(4.dp), "Sound level")
        }
    }
    Group("Microphone") {
        if (f?.mic == false) Note("The microphone isn't enabled on this PiKVM. See docs.pikvm.org/audio.")
        if (micOff) {
            Note("PiKVM's microphone is turned off, so the remote computer doesn't see one.", color = Ink.warn)
            UsbPortButton(open)
        }
        SwitchRow("Send my microphone", s.mic, f?.mic != false && (s.mic || !micOff), detail = "The computer sees it as a USB microphone") { kvm.microphone(it) }
        PickRow("Microphone", choices(hw.microphones, hw.defaultMicrophone, s.micId, "As in ${Here.name}", "None found"), s.micId, below = true) { v -> kvm.configure { it.copy(micId = v) } }
        if (s.mic) {
            if (hw.micBlocked) Blocked("microphone", "microphone")
            m.micProblem?.let { Note(it, color = Ink.bad) }
            SwitchRow("Mute", muted, detail = "Sends silence. Also in the tray" + if (Here.windows && s.muteHotkey != MuteHotkey.OFF) " and with ${s.muteHotkey.title}, in any program" else "") { kvm.setMicMuted(it) }
            Level(m.micLevel, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).height(4.dp), "Microphone level")
        }
        SwitchRow("Unprocessed microphone", s.micRaw, detail = "No noise reduction, echo cancelling or automatic volume. Better for music, with headphones.") { on -> kvm.configure { it.copy(micRaw = on) } }
    }
    Group("Camera") {
        if (f?.camera?.enabled == false) Note("The camera isn't enabled on this PiKVM. See docs.pikvm.org/camera.")
        if (cameraOff) {
            Note("PiKVM's camera is turned off, so the remote computer doesn't see one.", color = Ink.warn)
            UsbPortButton(open)
        }
        SwitchRow("Send my camera", s.camera, f?.camera?.enabled != false && (s.camera || !cameraOff), detail = "The computer sees it as a USB webcam") { kvm.webcam(it) }
        PickRow("Camera", choices(hw.cameras, hw.cameras.firstOrNull()?.id, s.cameraId, "Automatic", "None found"), s.cameraId, below = true) { v -> kvm.configure { it.copy(cameraId = v) } }
        if (s.camera && f?.camera?.enabled == true) {
            if (hw.cameraBlocked) Blocked("camera", "webcam")
            val req = m.cameraRequest
            Note(
                when {
                    m.cameraProblem != null -> m.cameraProblem!!
                    req == null -> "Ready. Your camera starts when a program on the computer opens the webcam."
                    m.cameraLive -> "On: ${req.resolution.width}×${req.resolution.height}, ${req.fps} frames a second"
                    else -> "Starting the camera"
                },
                color = if (m.cameraProblem != null) Ink.bad else if (m.cameraLive) Ink.on else Ink.soft,
            )
            if (m.cameraLive && req != null) {
                Box(
                    Modifier.padding(16.dp, 6.dp).fillMaxWidth().aspectRatio(req.resolution.width / req.resolution.height.toFloat())
                        .clip(MaterialTheme.shapes.medium).background(Ink.raised),
                ) { selfView(Modifier.matchParentSize()) }
            }
        }
    }
}

@Composable
private fun Blocked(what: String, setting: String) {
    Note("Windows doesn't let desktop apps use the $what. The switch is in its privacy settings.", color = Ink.bad)
    Buttons { Act("Open Windows settings", Modifier.weight(1f)) { Desktop.openPrivacySettings(setting) } }
}

@Composable
fun VideoPanel(kvm: Kvm, view: MutableStateFlow<ViewState>, fitWindow: () -> Unit) {
    val v by view.collectAsState()
    val s by kvm.settings.collectAsState()
    val state by kvm.state.collectAsState()
    val m by kvm.media.collectAsState()
    val st = state.streamer
    var ask by remember { mutableStateOf<Question?>(null) }
    fun set(what: String, block: suspend dev.pocketkvm.core.KvmClient.() -> Unit) = kvm.request(what, block)

    Group {
        Buttons {
            Act("Screenshot", Modifier.weight(1f), Icons.Filled.PhotoCamera, onClick = kvm::screenshot)
            Act("Restart video", Modifier.weight(1f), Icons.Filled.Refresh) {
                ask = Question("Restart the video?", "The picture disappears for a few seconds, for everyone who is connected.", "Restart") {
                    kvm.request("Restart video") { resetStreamer() }
                    kvm.retryVideo()
                }
            }
        }
    }
    Group("Size") {
        val p = v.viewport
        val own = if (p.width > 0) p.videoW / (p.width / p.scale) else 1f
        fun zoom(to: Float) = view.update { it.copy(viewport = it.viewport.zoomBy(to / it.viewport.scale, it.viewport.viewW / 2, it.viewport.viewH / 2)) }
        Buttons {
            Act("Fit", Modifier.weight(1f), tone = if (!p.zoomed) Tone.MAIN else Tone.PLAIN) { zoom(1f) }
            Act("Actual", Modifier.weight(1f), enabled = own > 1.01f) { zoom(own) }
            Act("2×", Modifier.weight(1f)) { zoom(2f) }
            Act("4×", Modifier.weight(1f)) { zoom(4f) }
        }
        Buttons { Act("Fit the window to the picture", Modifier.weight(1f)) { zoom(1f); fitWindow() } }
        if (p.zoomed) Note("Move the pointer to an edge to see more.")
    }
    val h264 = st?.features?.h264 != false
    Group("Connection") {
        ChoiceRow(null, VideoMode.entries.filter { h264 || it == VideoMode.MJPEG }.map { it to it.title }, m.mode) { v -> kvm.configure { it.copy(videoMode = v) } }
        Note(m.mode.detail)
    }
    if (st != null) Group("Quality") {
        val a = st.applied ?: st.params
        if (st.features.h264) {
            // Finer steps where they matter: at the low end
            SliderRow("Bitrate", a.bitrate ?: 5000, st.limits.bitrate.min..st.limits.bitrate.max, 25, format = { if (it >= 1000) "%.1f Mbps".format(it / 1000f) else "$it kbps" }) { v -> set("Bitrate") { setStreamParams(bitrate = v) } }
            SliderRow("Keyframe every", a.gop ?: 30, st.limits.gop.min..st.limits.gop.max, format = { if (it == 0) "only when needed" else "$it frames" }) { v -> set("Keyframes") { setStreamParams(gop = v) } }
            Note("0 gives the lowest delay on a good network.")
        }
        SliderRow("Frame rate limit", a.fps ?: 0, st.limits.fps.min..st.limits.fps.max, format = { if (it == 0) "none" else "$it fps" }) { v -> set("Frame rate") { setStreamParams(fps = v) } }
        if (m.mode != VideoMode.MJPEG && encoderHoldsBack(a.fps, m.width, m.height, m.fps)) {
            Note("PiKVM itself sends at most 30 fps in pictures over 1280×720. A V4 can be set up for 60, see docs.pikvm.org/video.")
        }
        if (st.features.quality) SliderRow("JPEG quality", a.quality ?: 80, 5..100, 5, format = { "$it%" }) { v -> set("Quality") { setStreamParams(quality = v) } }
        if (st.features.resolution) {
            PickRow("Resolution", (st.limits.resolutions + listOfNotNull(a.resolution)).distinct().map { it to it }, a.resolution) { v -> set("Resolution") { setStreamParams(resolution = v) } }
        }
    }
    if (m.mode != VideoMode.MJPEG) Group("Rotate the picture") {
        ChoiceRow(null, listOf(0 to "0°", 90 to "90°", 180 to "180°", 270 to "270°"), s.orientation) { v -> kvm.configure { it.copy(orientation = v) } }
    }
    Ask(ask) { ask = null }
}

