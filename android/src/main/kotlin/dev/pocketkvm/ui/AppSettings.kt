package dev.pocketkvm.ui

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.pocketkvm.data.Settings

/** Asks the person holding the device to prove it is theirs. */
interface LockAccess {
    /** Null when it can be used, otherwise what is missing. */
    fun problem(): String?
    fun confirm(title: String, onResult: (Boolean) -> Unit)

    object None : LockAccess {
        override fun problem() = "Not available"
        override fun confirm(title: String, onResult: (Boolean) -> Unit) = onResult(false)
    }
}

/** Android's own prompt: fingerprint or secure face unlock, with the phone's PIN, pattern or password as the way back in. */
class SystemLock(private val activity: Activity) : LockAccess {
    override fun problem(): String? {
        val secure = activity.getSystemService(KeyguardManager::class.java).isDeviceSecure
        return if (secure) null else "Set up a screen lock in Android's settings first."
    }

    override fun confirm(title: String, onResult: (Boolean) -> Unit) {
        val prompt = BiometricPrompt.Builder(activity).setTitle(title).apply {
            if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            else @Suppress("DEPRECATION") setDeviceCredentialAllowed(true)
        }.build()
        prompt.authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onResult(true)
            // A finger that isn't recognised only makes the prompt try again; this is a cancel or a lockout
            override fun onAuthenticationError(code: Int, text: CharSequence) = onResult(false)
        })
    }
}

@Composable
fun AppSettings(s: Settings, lock: LockAccess, configure: ((Settings) -> Settings) -> Unit) {
    var problem by remember { mutableStateOf<String?>(null) }
    Group("Privacy") {
        SwitchRow("Fingerprint lock", s.lock, detail = "Asks for your fingerprint, or the device's PIN, before showing anything") { on ->
            problem = if (on) lock.problem() else null
            // Turning it off needs the finger too, or anyone holding the unlocked phone could
            if (problem == null) lock.confirm(if (on) "Turn on the lock" else "Turn off the lock") { ok -> if (ok) configure { it.copy(lock = on) } }
        }
        problem?.let { Note(it, color = Ink.warn) }
        if (s.lock) {
            PickRow("Lock again", listOf(0 to "Right away", 60 to "After 1 minute", 300 to "After 5 minutes", 1800 to "After 30 minutes"), s.lockAfter) { v -> configure { it.copy(lockAfter = v) } }
            Note("Counts from when you leave the app. The recent apps view shows it blank, and screenshots are blocked. The microphone and camera, if on, keep running behind the lock.")
        }
    }
    Group("Display") {
        PickRow("Size of buttons and text", listOf(70, 80, 90, 100, 110, 125, 150).map { it to "$it%" }, s.interfaceSize) { v -> configure { it.copy(interfaceSize = v) } }
    }
    Group("While connected") {
        SwitchRow("Keep the screen on", s.keepScreenOn) { on -> configure { it.copy(keepScreenOn = on) } }
        SwitchRow("Small floating window", s.pictureInPicture, detail = "Shows the picture on top when you leave the app") { on -> configure { it.copy(pictureInPicture = on) } }
        SwitchRow("Stay connected in the background", s.keepInBackground, detail = "Happens anyway while the microphone or camera is on, or a file is copied") { on -> configure { it.copy(keepInBackground = on) } }
    }
}

@Composable
fun AppSettingsScreen(s: Settings, lock: LockAccess, configure: ((Settings) -> Settings) -> Unit, back: () -> Unit) {
    BackHandler(onBack = back)
    Box(Modifier.fillMaxSize().background(Ink.ground).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text("App settings", style = MaterialTheme.typography.titleLarge)
            }
            Column(Modifier.verticalScroll(rememberScrollState())) { AppSettings(s, lock, configure) }
        }
    }
}

@Composable
fun LockScreen(lock: LockAccess, unlocked: () -> Unit) {
    var problem by remember { mutableStateOf<String?>(null) }
    fun ask() {
        // The device's own screen lock may have been removed since
        problem = lock.problem()
        if (problem == null) lock.confirm("Unlock Pocket KVM") { if (it) unlocked() }
    }
    LaunchedEffect(Unit) { ask() }
    Box(Modifier.fillMaxSize().background(Ink.ground).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 360.dp).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(Icons.Filled.Fingerprint, null, Modifier.size(56.dp), tint = Ink.accent)
            Text("Pocket KVM is locked", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Ink.warn, textAlign = TextAlign.Center) }
            Act("Unlock", Modifier.fillMaxWidth(), tone = Tone.MAIN, onClick = ::ask)
        }
    }
}
