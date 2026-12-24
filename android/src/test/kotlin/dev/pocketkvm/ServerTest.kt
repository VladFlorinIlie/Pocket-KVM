package dev.pocketkvm

import android.graphics.BitmapFactory
import android.security.keystore.KeyGenParameterSpec
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.Mjpeg
import dev.pocketkvm.core.driveSwitch
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.session.ActiveSession
import dev.pocketkvm.session.ViewState
import dev.pocketkvm.ui.Hooks
import dev.pocketkvm.ui.KvmScreen
import dev.pocketkvm.ui.Panel
import dev.pocketkvm.ui.PocketTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey

/** The whole app against PiKVM's own server code, with the add-on and without it. `testing/run-android.sh` starts both. Skipped otherwise. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PocketApp::class, qualifiers = "w411dp-h891dp-port-420dpi")
class ServerTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val address: String? = System.getenv("KVMD_TEST_URL")
    private val addOn = System.getenv("KVMD_TEST_ADDON") != "no"
    private val scope = CoroutineScope(Dispatchers.Default)
    private val notices = CopyOnWriteArrayList<String>()
    private val app get() = rule.activity.application as PocketApp
    private lateinit var s: ActiveSession

    @Before fun connect() {
        assumeTrue("KVMD_TEST_URL is not set", address != null)
        Security.addProvider(PhoneKeys())
        app.settings.update { it.copy(videoMode = VideoMode.MJPEG) } // The others need the phone's own decoders
        app.devices.save(Device(id = "rig", name = "Rig", address = address!!), "admin")
        app.setVisible(true)
        app.openSession("rig")
        s = app.session.value!!
        scope.launch { s.messages.collect { notices += it } }
        eventually("not connected") { s.link.value == Link.Online }
        eventually("PiKVM's state is missing") { s.state.value.run { hid != null && msd?.storage != null && atx != null && streamer != null && gpio != null && info.system != null } }
    }

    @After fun disconnect() {
        if (address != null) app.closeSession()
        scope.cancel()
        Security.removeProvider("AndroidKeyStore")
    }

    private fun eventually(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!check()) {
            if (System.currentTimeMillis() > end) throw AssertionError("$what: ${s.link.value}, ${s.media.value}, $notices")
            rule.waitForIdle(); Thread.sleep(50)
        }
    }
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun events(clear: Boolean = false): String = (URI("$address/api/test/events").toURL().openConnection() as HttpURLConnection).run {
        if (clear) requestMethod = "DELETE"
        inputStream.use { it.readBytes().decodeToString() }
    }

    @Test fun `picture, input, drive and every menu`() {
        // Drawing it needs a phone's screen
        assertEquals(VideoMode.MJPEG, s.media.value.mode)
        val picture = CompletableDeferred<ByteArray>()
        val stream = scope.launch { Mjpeg.run(s.client) { picture.complete(it) } }
        val jpeg = runBlocking { withTimeout(10_000) { picture.await() } }
        stream.cancel()
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size).run { assertEquals(1280 to 720, width to height) }

        events(clear = true)
        s.input.key("KeyA", true); s.input.key("KeyA", false); s.input.moveTo(.5f, .5f)
        eventually("nothing arrived") { events().let { "KeyA" in it && "move" in it } }

        val panel = mutableStateOf(Panel.MENU)
        rule.setContent { PocketTheme { key(panel.value) { KvmScreen(s, MutableStateFlow(ViewState()), Hooks(), startPanel = panel.value) { Box(it) } } } }
        for (p in Panel.entries) {
            panel.value = p
            rule.waitForIdle()
            when (p) {
                Panel.MENU -> { eventually("menu") { shown("Virtual drive") }; assertEquals("the USB port menu comes with the add-on", addOn, shown("USB port")) }
                Panel.USB -> eventually("USB port") { shown(if (addOn) "slots in use" else "doesn't have the add-on") }
                Panel.DRIVE -> { eventually("drive") { shown("memtest86-usb.img") }; assertEquals("the drive's switch, too", addOn, s.state.value.driveSwitch != null) }
                Panel.POWER -> eventually("power") { shown("The computer is on") }
                else -> {}
            }
        }

        val drive = { s.state.value.msd!!.drive }
        if (addOn) runBlocking { s.client.startDrive() }
        eventually("the drive isn't ready") { s.state.value.msd!!.online }
        runBlocking { s.client.selectImage("memtest86-usb.img"); s.client.setCdrom(false); s.client.setDriveConnected(true) }
        eventually("not plugged in") { drive().connected && drive().image?.name == "memtest86-usb.img" }
        runBlocking { s.client.setDriveConnected(false) }
        eventually("not unplugged") { !drive().connected }
        assertTrue("$notices", notices.isEmpty())
    }

    /** The phone's store for keys, which this Java doesn't have. */
    class PhoneKeys : Provider("AndroidKeyStore", 1.0, "") {
        init { put("KeyStore.AndroidKeyStore", Store::class.java.name); put("KeyGenerator.AES", Maker::class.java.name) }

        class Maker : KeyGeneratorSpi() {
            private lateinit var alias: String
            override fun engineInit(random: SecureRandom?) = Unit
            override fun engineInit(size: Int, random: SecureRandom?) = Unit
            override fun engineInit(spec: AlgorithmParameterSpec, random: SecureRandom?) { alias = (spec as KeyGenParameterSpec).keystoreAlias }
            override fun engineGenerateKey(): SecretKey = KeyGenerator.getInstance("AES", Security.getProviders("KeyGenerator.AES").first { it.name != "AndroidKeyStore" }).generateKey().also { keys[alias] = it }
        }

        class Store : KeyStoreSpi() {
            override fun engineGetKey(alias: String, password: CharArray?): Key? = keys[alias]
            override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
            override fun engineAliases() = Collections.enumeration(keys.keys)
            override fun engineContainsAlias(alias: String) = alias in keys
            override fun engineSize() = keys.size
            override fun engineIsKeyEntry(alias: String) = alias in keys
            override fun engineIsCertificateEntry(alias: String) = false
            override fun engineGetCertificate(alias: String): Certificate? = null
            override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
            override fun engineGetCertificateAlias(cert: Certificate): String? = null
            override fun engineGetCreationDate(alias: String): Date? = null
            override fun engineDeleteEntry(alias: String) { keys.remove(alias) }
            override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<out Certificate>?) = Unit
            override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<out Certificate>?) = Unit
            override fun engineSetCertificateEntry(alias: String, cert: Certificate) = Unit
            override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        }

        private companion object { val keys = HashMap<String, SecretKey>() }
    }
}
