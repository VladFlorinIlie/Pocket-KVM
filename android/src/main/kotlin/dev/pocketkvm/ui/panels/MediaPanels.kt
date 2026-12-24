package dev.pocketkvm.ui.panels

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketkvm.core.encoderHoldsBack
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.isUnplugged
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.media.AudioRoute
import dev.pocketkvm.session.Kvm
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
import dev.pocketkvm.ui.Panel

/** Turns microphone and camera on, asking Android for permission first when needed. */
class CallControls(private val kvm: Kvm, private val ask: (List<String>, () -> Unit) -> Unit) {
    fun mic(on: Boolean) = with(Manifest.permission.RECORD_AUDIO, on) { kvm.configure { it.copy(mic = on) } }
    fun camera(on: Boolean) = with(Manifest.permission.CAMERA, on) { kvm.configure { it.copy(camera = on) } }
    fun both() = ask(listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)) { kvm.configure { it.copy(mic = true, camera = true) } }
    private fun with(p: String, on: Boolean, change: () -> Unit) = if (on) ask(listOf(p), change) else change()
}

@Composable
fun rememberCallControls(kvm: Kvm): CallControls {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        if (got.filterKeys { it != Manifest.permission.POST_NOTIFICATIONS && it != Manifest.permission.BLUETOOTH_CONNECT }.values.all { it }) pending?.invoke()
        else kvm.notice("Android didn't allow it. You can change that in the system settings for this app.")
        pending = null
    }
    return remember(kvm) {
        CallControls(kvm) { wanted, then ->
            fun has(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
            if (wanted.all(::has)) then() else {
                pending = then
                // Headsets need the Bluetooth permission and the running notice needs its own; both are optional
                val extra = buildList {
                    if (android.os.Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
                    if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }.filterNot(::has)
                launcher.launch((wanted + extra).toTypedArray())
            }
        }
    }
}

@Composable
fun SoundPanel(kvm: Kvm, controls: CallControls, route: AudioRoute?, open: (Panel) -> Unit, selfView: @Composable (Modifier) -> Unit) {
    val s by kvm.settings.collectAsStateWithLifecycle()
    val m by kvm.media.collectAsStateWithLifecycle()
    val state by kvm.state.collectAsStateWithLifecycle()
    if (state.streamer?.features?.h264 == false) return Note("Sound, microphone and camera come with H.264 video. This PiKVM has no H.264.")
    if (s.videoMode != VideoMode.WEBRTC) {
        Note("Sound, microphone and camera need the WebRTC video mode.")
        Buttons { Act("Switch to WebRTC", Modifier.weight(1f)) { kvm.configure { it.copy(videoMode = VideoMode.WEBRTC) } } }
        return
    }
    val f = m.features
    val micOff = f?.mic != false && state.isUnplugged(KvmClient.MICROPHONE)
    val cameraOff = f?.camera?.enabled != false && state.isUnplugged(KvmClient.CAMERA)
    Group("Sound from the computer") {
        if (f?.audio == false) Note("This PiKVM isn't set up to capture sound.")
        SwitchRow("Play sound", s.sound, f?.audio != false) { on -> kvm.configure { it.copy(sound = on) } }
        if (s.sound) {
            SliderRow("Volume", s.volume, 0..100, 5, format = { "$it%" }) { v -> kvm.configure { it.copy(volume = v) } }
            Level(m.soundLevel, Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(4.dp), "Sound level")
        }
    }
    Group("Microphone") {
        if (f?.mic == false) Note("The microphone isn't enabled on this PiKVM. See docs.pikvm.org/audio.")
        if (micOff) {
            Note("PiKVM's microphone is turned off, so the computer doesn't see one.", color = Ink.warn)
            UsbPortButton(open)
        }
        SwitchRow("Send my microphone", s.mic, f?.mic != false && (s.mic || !micOff), detail = "The computer sees it as a USB microphone", onChange = controls::mic)
        if (s.mic) {
            Level(m.micLevel, Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(4.dp), "Microphone level")
            SwitchRow("Unprocessed microphone", s.micRaw, detail = "No noise reduction, echo cancelling or automatic volume. Better for music, with headphones.") { on -> kvm.configure { it.copy(micRaw = on) } }
            val outputs = remember(m.micLive) { route?.outputs().orEmpty() }
            if (outputs.size > 1) {
                var chosen by remember(m.micLive) { mutableStateOf(route?.current()) }
                PickRow("Talk through", outputs.map { it.id to it.name }, chosen) { chosen = it; route?.select(it) }
            }
        }
    }
    Group("Camera") {
        if (f?.camera?.enabled == false) Note("The camera isn't enabled on this PiKVM. See docs.pikvm.org/camera.")
        if (cameraOff) {
            Note("PiKVM's camera is turned off, so the computer doesn't see one.", color = Ink.warn)
            UsbPortButton(open)
        }
        SwitchRow("Send my camera", s.camera, f?.camera?.enabled != false && (s.camera || !cameraOff), detail = "The computer sees it as a USB webcam", onChange = controls::camera)
        if (s.camera && f?.camera?.enabled == true) {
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
            Buttons {
                Act(if (s.cameraFront) "Use back camera" else "Use front camera", Modifier.weight(1f), Icons.Filled.Cameraswitch) { kvm.configure { it.copy(cameraFront = !it.cameraFront) } }
            }
        }
    }
}

@Composable
fun VideoPanel(kvm: Kvm, screenshot: () -> Unit) {
    val s by kvm.settings.collectAsStateWithLifecycle()
    val state by kvm.state.collectAsStateWithLifecycle()
    val m by kvm.media.collectAsStateWithLifecycle()
    val st = state.streamer
    var ask by remember { mutableStateOf<Question?>(null) }
    fun set(what: String, block: suspend dev.pocketkvm.core.KvmClient.() -> Unit) = kvm.request(what, block)

    Group {
        Buttons {
            Act("Screenshot", Modifier.weight(1f), Icons.Filled.PhotoCamera, onClick = screenshot)
            Act("Restart video", Modifier.weight(1f), Icons.Filled.Refresh) {
                ask = Question("Restart the video?", "The picture disappears for a few seconds, for everyone who is connected.", "Restart") {
                    kvm.request("Restart video") { resetStreamer() }
                    kvm.retryVideo()
                }
            }
        }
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

