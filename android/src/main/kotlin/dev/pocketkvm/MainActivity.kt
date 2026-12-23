package dev.pocketkvm

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Context
import android.content.ContentValues
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Rational
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.MouseButton
import dev.pocketkvm.core.TouchMode
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.media.PlayerView
import dev.pocketkvm.media.WebRtcView
import dev.pocketkvm.session.ActiveSession
import dev.pocketkvm.ui.AppSettingsScreen
import dev.pocketkvm.ui.DevicesScreen
import dev.pocketkvm.ui.EditDeviceScreen
import dev.pocketkvm.ui.Hooks
import dev.pocketkvm.ui.KvmScreen
import dev.pocketkvm.ui.LockScreen
import dev.pocketkvm.ui.PocketTheme
import dev.pocketkvm.ui.ScreenArea
import dev.pocketkvm.ui.SystemLock
import dev.pocketkvm.ui.TextFocus
import dev.pocketkvm.ui.keyName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val app get() = application as PocketApp
    private val session: ActiveSession? get() = app.session.value
    private var inPip by mutableStateOf(false)
    private val systemLock by lazy { SystemLock(this) }

    private var shownSize = 100
    private var systemDpi = 0

    /** Changing the density here, and not in the theme, reaches dialogs and menus too. */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        shownSize = (base.applicationContext as? PocketApp ?: return).settings.flow.value.interfaceSize
        systemDpi = base.resources.configuration.densityDpi
        // A font scale of 0 means "leave it"; old versions of Android would otherwise reset it
        if (shownSize != 100) applyOverrideConfiguration(Configuration().apply { fontScale = 0f; densityDpi = systemDpi * shownSize / 100 })
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The other screen of a foldable, or a monitor: the size has to be worked out again
        if (shownSize != 100 && baseContext.resources.configuration.densityDpi != systemDpi) recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, whatever the system theme
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        window.decorView.setOnCapturedPointerListener { _, e -> capturedMouse(e) }
        setContent { PocketTheme { Surface(Modifier.fillMaxSize()) { Root() } } }
    }

    @Composable
    private fun Root() {
        val devices by app.devices.devices.collectAsStateWithLifecycle()
        val s by app.session.collectAsStateWithLifecycle()
        var editing by rememberSaveable { mutableStateOf<String?>(null) } // Device id, or "" for a new one
        var settingsOpen by rememberSaveable { mutableStateOf(false) }
        val settings by app.settings.flow.collectAsStateWithLifecycle()
        val locked by app.lock.locked.collectAsStateWithLifecycle()
        val current = s

        SessionWindow(current)
        LaunchedEffect(settings.interfaceSize) { if (settings.interfaceSize != shownSize) recreate() }
        LaunchedEffect(settings.lock) {
            // Keeps the remote screen out of screenshots and the recent apps view
            if (settings.lock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        when {
            locked && settings.lock && !inPip -> LockScreen(systemLock, app.lock::unlocked)
            settingsOpen && current == null -> AppSettingsScreen(settings, systemLock, app.settings::update) { settingsOpen = false }
            editing != null -> key(editing) {
                EditDeviceScreen(
                    app.devices[editing!!],
                    save = { d, pw -> app.devices.save(d, pw); editing = null; if (current?.device?.id == d.id) app.reopenSession() },
                    remove = { d -> if (current?.device?.id == d.id) app.closeSession(); app.devices.remove(d.id); editing = null },
                    back = { editing = null },
                )
            }
            current == null -> DevicesScreen(devices, { app.openSession(it.id) }, { editing = it?.id ?: "" }, { settingsOpen = true })
            else -> key(current) {
                if (inPip) ScreenArea(current, current.view, { Video(current, it) }, TouchMode.TRACKPAD, {}, Modifier.fillMaxSize(), interactive = false)
                else KvmScreen(
                    current, current.view,
                    Hooks(
                        leave = app::closeSession,
                        editDevice = { editing = current.device.id },
                        trust = { current.trust(it); app.reopenSession() },
                        screenshot = { screenshot(current) },
                        lock = systemLock,
                        grabMouse = { window.decorView.requestPointerCapture(); current.notice("Mouse captured. Press Esc to release it.") },
                    ),
                    current.route,
                    selfView = { m -> AndroidView({ WebRtcView(it, current.webrtc.selfView) }, m, onRelease = WebRtcView::dispose) },
                ) { Video(current, it) }
            }
        }
    }

    @Composable
    private fun Video(s: ActiveSession, modifier: Modifier) {
        val media by s.media.collectAsStateWithLifecycle()
        // A surface can serve only one kind of producer, so each mode gets its own view
        key(media.mode) {
            if (media.mode == VideoMode.WEBRTC) AndroidView({ WebRtcView(it, s.webrtc.screen) }, modifier, onRelease = WebRtcView::dispose)
            else AndroidView({ PlayerView(it, s.surface) }, modifier)
        }
    }

    /** Screen-on flag, system bars and floating window, which all depend on what is open. */
    @Composable
    private fun SessionWindow(s: ActiveSession?) {
        val settings by app.settings.flow.collectAsStateWithLifecycle()
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val link = s?.link?.collectAsStateWithLifecycle()?.value
        val media = s?.media?.collectAsStateWithLifecycle()?.value
        val connected = link == Link.Online
        LaunchedEffect(connected, settings.keepScreenOn) {
            if (connected && settings.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        LaunchedEffect(s != null, landscape) {
            WindowCompat.getInsetsController(window, window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (s != null && landscape) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
            }
        }
        val locked = app.lock.locked.collectAsStateWithLifecycle().value
        val pip = connected && media?.live == true && settings.pictureInPicture && !locked
        LaunchedEffect(pip, media?.width, media?.height) {
            pipAllowed = pip && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
            if (Build.VERSION.SDK_INT >= 31) runCatching { setPictureInPictureParams(pipParams()) }
        }
    }

    // ---- Floating window --------------------------------------------------------------------------------

    private var pipAllowed = false

    private fun pipParams(): PictureInPictureParams = PictureInPictureParams.Builder().apply {
        val m = session?.media?.value
        if (m != null && m.width > 0 && m.height > 0) {
            // Android accepts shapes between 1:2.39 and 2.39:1
            val ratio = (m.width.toFloat() / m.height).coerceIn(0.42f, 2.38f)
            setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        }
        if (Build.VERSION.SDK_INT >= 31) { setAutoEnterEnabled(pipAllowed); setSeamlessResizeEnabled(true) }
    }.build()

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && pipAllowed) runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    // ---- Visibility ---------------------------------------------------------------------------------------

    override fun onStart() {
        super.onStart()
        app.lock.shown()
        app.setVisible(true)
    }

    override fun onStop() {
        super.onStop()
        // Rotating, resizing or another button size doesn't count as leaving
        if (isChangingConfigurations) return
        app.lock.hidden()
        app.setVisible(false)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Switching apps with Alt+Tab would otherwise leave Alt held down on the computer
        if (!hasFocus) session?.input?.releaseAll()
    }

    // ---- Hardware keyboard and mouse ------------------------------------------------------------------------

    @SuppressLint("RestrictedApi") // Lint mistakes this public method of Activity for a library internal
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val s = session
        if (s == null || s.link.value != Link.Online || inPip || app.lock.locked.value) return super.dispatchKeyEvent(e)
        val down = e.action == KeyEvent.ACTION_DOWN
        if (e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || e.keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (!s.settings.value.volumeKeysClick) return super.dispatchKeyEvent(e)
            if (e.repeatCount == 0) s.input.button(if (e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) MouseButton.LEFT else MouseButton.RIGHT, down)
            return true
        }
        val physical = e.device?.let { !it.isVirtual && it.supportsSource(InputDevice.SOURCE_KEYBOARD) } == true
        if (!physical || TextFocus.active || e.keyCode in LEFT_TO_ANDROID) return super.dispatchKeyEvent(e)
        val name = keyName(e) ?: return super.dispatchKeyEvent(e)
        if (name == "Escape" && down && window.decorView.hasPointerCapture()) {
            window.decorView.releasePointerCapture()
            return true
        }
        // Held keys repeat on the computer by themselves
        if (e.repeatCount == 0) s.input.hardwareKey(name, down, e.isCapsLockOn)
        return true
    }

    private var capturedButtons = 0

    private fun capturedMouse(e: MotionEvent): Boolean {
        val s = session?.takeUnless { app.lock.locked.value } ?: return false
        s.input.moveBy(e.x, e.y)
        if (e.actionMasked == MotionEvent.ACTION_SCROLL) {
            s.input.scroll(e.getAxisValue(MotionEvent.AXIS_HSCROLL).toInt(), e.getAxisValue(MotionEvent.AXIS_VSCROLL).toInt())
        }
        for ((bit, b) in BUTTONS) {
            val now = e.buttonState and bit != 0
            if (now != (capturedButtons and bit != 0)) s.input.button(b, now)
        }
        capturedButtons = e.buttonState
        return true
    }

    // ---- Screenshot ---------------------------------------------------------------------------------------------

    private fun screenshot(s: ActiveSession) {
        lifecycleScope.launch {
            try {
                val jpeg = s.client.snapshot()
                withContext(Dispatchers.IO) {
                    val name = "PiKVM ${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())}.jpg"
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Pocket KVM")
                    }
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
                    contentResolver.openOutputStream(uri)!!.use { it.write(jpeg) }
                }
                s.notice("Screenshot saved to your gallery")
            } catch (e: java.io.IOException) {
                s.notice("Screenshot: ${e.message}")
            }
        }
    }

    private companion object {
        val LEFT_TO_ANDROID = setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH, KeyEvent.KEYCODE_VOLUME_MUTE)
        val BUTTONS = listOf(
            MotionEvent.BUTTON_PRIMARY to MouseButton.LEFT, MotionEvent.BUTTON_SECONDARY to MouseButton.RIGHT, MotionEvent.BUTTON_TERTIARY to MouseButton.MIDDLE,
            MotionEvent.BUTTON_BACK to MouseButton.BACK, MotionEvent.BUTTON_FORWARD to MouseButton.FORWARD,
        )
    }
}
