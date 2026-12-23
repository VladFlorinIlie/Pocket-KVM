package dev.pocketkvm

import dev.onvoid.webrtc.media.FourCC
import dev.onvoid.webrtc.media.video.NativeI420Buffer
import dev.onvoid.webrtc.media.video.VideoBufferConverter
import dev.onvoid.webrtc.media.video.VideoFrame
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.TerminalSocket
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.DeviceStore
import dev.pocketkvm.data.MacroStore
import dev.pocketkvm.data.SettingsStore
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.media.CameraSource
import dev.pocketkvm.media.H264Decoder
import dev.pocketkvm.media.Hardware
import dev.pocketkvm.media.MediaState
import dev.pocketkvm.media.VideoScreen
import dev.pocketkvm.session.ActiveSession
import dev.pocketkvm.session.Sticks
import dev.pocketkvm.ui.panels.TerminalModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.toByteString
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The app's own connection against PiKVM's real server code, its Janus plugin included, started by testing/run-integration.sh.
 * Sound and microphone go through the system's sound devices, for which testing/sound.sh provides virtual ones.
 */
class EndToEndTest {
    @get:Rule val tmp = TemporaryFolder()
    private val address = System.getenv("KVMD_TEST_URL")
    private val run = File(System.getenv("KVMD_TEST_RUN") ?: "/tmp/pocketkvm-test")
    private val project = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testing").isDirectory }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var s: ActiveSession
    private val notices = CopyOnWriteArrayList<String>()

    /** Where someone else runs hostcam for 1280×720 and then 640×480, when this can't: a Windows program can't start it. */
    private val outside: String? = System.getenv("KVMD_TEST_CAMERA")

    /** Half orange, half blue, in a different size and shape than asked for. */
    private val testCamera = CameraSource { _, want, onFrame ->
        val b = NativeI420Buffer.allocate(1600, 1200)
        val px = ByteBuffer.allocateDirect(1600 * 1200 * 4)
        for (i in 0 until 1600 * 1200) px.put(if (i % 1600 < 800) byteArrayOf(0, 0x80.toByte(), 0xFF.toByte(), -1) else byteArrayOf(0xF0.toByte(), 0x40, 0x20, -1))
        px.flip()
        VideoBufferConverter.convertToI420(px, b, FourCC.ARGB)
        var on = true
        val t = thread { while (on) { onFrame(VideoFrame(b, System.nanoTime())); Thread.sleep(1000L / (want.fps * 2)) } }
        AutoCloseable { on = false; t.join() }
    }

    @Before fun connect() {
        assumeTrue("KVMD_TEST_URL is not set", address != null)
        val folder = tmp.root.toPath()
        val devices = DeviceStore(folder)
        val d = Device(name = "Rig", address = address!!)
        devices.save(d, "admin")
        s = ActiveSession(devices[d.id]!!, devices, SettingsStore(folder), MacroStore(folder), Hardware(scope), testCamera)
        s.screen.watch(true)
        scope.launch { s.messages.collect { notices += it } }
        runBlocking { withTimeout(10_000) { s.link.first { it == Link.Online } } }
    }

    @After fun disconnect() {
        if (::s.isInitialized) s.close()
        Thread.sleep(400)
        scope.cancel()
    }

    private fun media(seconds: Int = 15, what: (MediaState) -> Boolean): MediaState = runBlocking {
        runCatching { withTimeout(seconds * 1000L) { s.media.first(what) } }.getOrElse { throw AssertionError("Still ${s.media.value}, notices $notices") }
    }

    private val expected = Image.makeFromEncoded(EndToEndTest::class.java.getResource("/desktop.jpg")!!.readBytes())
    private fun colour(i: Image, fx: Float, fy: Float): Int = Bitmap.makeFromImage(i).getColor((fx * i.width).toInt(), (fy * i.height).toInt())
    private fun near(a: Int, b: Int, by: Int = 14) = listOf(0, 8, 16).all { abs((a shr it and 255) - (b shr it and 255)) <= by }

    /** Compares places away from the moving bar: sky, terminal, dialog, button, task bar. */
    private fun looksRight(screen: VideoScreen = s.screen) {
        val got = screen.snapshot() ?: throw AssertionError("No picture")
        for ((x, y) in listOf(.03f to .2f, .3f to .6f, .8f to .7f, .87f to .9f, .5f to .97f)) {
            assertTrue("at $x $y: %08x instead of %08x".format(colour(got, x, y), colour(expected, x, y)), near(colour(got, x, y), colour(expected, x, y)))
        }
    }

    @Test fun `WebRTC - picture, speed and delay`() {
        val m = media { it.live && it.fps > 20 && it.rttMs != null }
        assertEquals(1280 to 720, m.width to m.height)
        looksRight()
    }

    @Test fun `Direct H264, also turned`() {
        s.configure { it.copy(videoMode = VideoMode.DIRECT) }
        media { it.mode == VideoMode.DIRECT && it.live && it.fps > 20 }
        looksRight()
        s.configure { it.copy(orientation = 90) }
        media { it.live && it.width == 720 && it.height == 1280 }
    }

    @Test fun `MJPEG`() {
        s.configure { it.copy(videoMode = VideoMode.MJPEG) }
        media { it.mode == VideoMode.MJPEG && it.live && it.fps > 0 }
        looksRight()
    }

    private fun needsSound() = assumeTrue("No sound devices", runBlocking { runCatching { withTimeout(3000) { s.hardware.first { it.microphones.isNotEmpty() && it.speakers.isNotEmpty() } } }.isSuccess })

    @Test fun `sound is played`() {
        needsSound()
        media { it.live && it.soundLevel > 0.05f }
        s.configure { it.copy(sound = false) }
        media { it.live && it.soundLevel == 0f }
    }

    /** Strength of one tone in what the computer heard last, compared with everything else. */
    private fun heard(hz: Int): Double {
        val raw = File(run, "mic.raw").readBytes().takeLast(48000 / 2 * 4).toByteArray()
        val b = ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var re = 0.0; var im = 0.0; var all = 1.0
        val n = b.remaining() / 2
        for (i in 0 until n) { val v = b.get(i * 2).toDouble(); re += v * cos(2 * PI * hz * i / 48000); im += v * sin(2 * PI * hz * i / 48000); all += v * v }
        return hypot(re, im) * 2 / n / kotlin.math.sqrt(2 * all / n)
    }
    private fun loudness(): Int { val b = ByteBuffer.wrap(File(run, "mic.raw").readBytes().takeLast(4000 * 4).toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer(); return (0 until b.remaining()).maxOfOrNull { abs(b.get(it).toInt()) } ?: 0 }
    private fun eventually(seconds: Int, what: String, check: () -> Boolean) { repeat(seconds * 5) { if (check()) return; Thread.sleep(200) }; throw AssertionError(what) }

    @Test fun `microphone reaches the computer, and mute silences it at once`() {
        needsSound()
        media { it.live && it.features?.mic == true }
        // Noise reduction would rightly remove a steady tone
        s.configure { it.copy(mic = true, micRaw = true) }
        media { it.micLive && it.micLevel > 0.05f }
        eventually(8, "1000 Hz isn't there: ${heard(1000)}") { heard(1000) > 0.8 }
        s.setMicMuted(true)
        eventually(3, "Still ${loudness()} while muted") { loudness() < 40 }
        assertTrue("still connected", s.media.value.micLive)
        s.setMicMuted(false)
        eventually(4, "Not back after mute") { heard(1000) > 0.8 }
        s.configure { it.copy(mic = false) }
        media { it.live && !it.micLive }
    }

    @Test fun `camera is sent exactly as the computer asks`() {
        media { it.live }
        s.configure { it.copy(camera = true) }
        media { it.live && !it.cameraLive }
        for ((w, h) in listOf(1280 to 720, 640 to 480)) {
            val out = outside?.let { File(it, "cam-$w.h264") } ?: tmp.newFile("cam-$w.h264")
            val host = if (outside != null) null else ProcessBuilder(File(project, "testing/.kvmd/hostcam").path, "$w", "$h", "30", "9", out.path).redirectErrorStream(true).start()
            if (host != null) thread { host.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) }
            media(40) { it.cameraLive && it.cameraRequest?.resolution?.width == w }
            if (host != null) host.waitFor() else eventually(20, "hostcam didn't finish") { File(outside, "cam-$w.done").exists() }
            val sizes = HashSet<Pair<Int, Int>>()
            var pictures = 0
            var last: Image? = null
            val screen = VideoScreen().apply { watch(true) }
            val stream = out.readBytes()
            H264Decoder { pw, ph, fill -> sizes += pw to ph; pictures++; screen.show(pw, ph, 0, fill); last = screen.snapshot() }.use { d -> units(stream).forEach { d.decode(it.toByteString(), true) } }
            assertEquals("every frame, or PiKVM shows none", setOf(w to h), sizes)
            assertTrue("$pictures pictures", pictures > 60)
            assertTrue("%08x".format(colour(last!!, .2f, .5f)), near(colour(last!!, .2f, .5f), 0xFFFF8000.toInt(), 30))
            assertTrue("%08x".format(colour(last!!, .8f, .5f)), near(colour(last!!, .8f, .5f), 0xFF2040F0.toInt(), 30))
            // Baseline is what USB webcams on PiKVM promise: profile 66
            assertEquals(66, stream[(0 until stream.size - 5).first { stream[it] == 0.toByte() && stream[it + 1] == 0.toByte() && stream[it + 2] == 1.toByte() && stream[it + 3].toInt() and 31 == 7 } + 4].toInt())
            media { !it.cameraLive }
        }
        assertTrue("$notices", notices.isEmpty())
    }

    /** Splits a raw stream before each picture, so the decoder gets one at a time. */
    private fun units(b: ByteArray): List<ByteArray> {
        val starts = (0 until b.size - 4).filter { b[it] == 0.toByte() && b[it + 1] == 0.toByte() && b[it + 2] == 1.toByte() }
        val out = ArrayList<ByteArray>()
        var from = 0
        for ((n, i) in starts.withIndex()) {
            val type = b[i + 3].toInt() and 31
            if (type == 1 || type == 5) { val end = starts.getOrNull(n + 1) ?: b.size; out += b.copyOfRange(from, end); from = end }
        }
        return out
    }

    @Test fun `images go up and come back the same`() {
        runBlocking { withTimeout(5000) { s.state.first { it.msd != null } } }
        val up = tmp.newFile("test image ă.iso").apply { writeBytes(ByteArray(3_000_000) { (it * 31 % 251).toByte() }) }
        s.upload(up, "")
        runBlocking { withTimeout(8000) { s.state.first { it.msd!!.storage.images[up.name]?.complete == true } } }
        val back = File(tmp.root, "back.iso")
        eventually(5, "transfer didn't end") { s.transfer.value == null }
        s.download(up.name, back)
        eventually(8, "not downloaded: $notices") { back.exists() && s.transfer.value == null }
        assertArrayEquals(up.readBytes(), back.readBytes())
        assertTrue(File(back.path + ".part").exists().not())
        s.request("Delete") { removeImage(up.name) }
        eventually(5, "not deleted") { up.name !in s.state.value.msd!!.storage.images }
    }

    @Test fun `ordinary files arrive as a USB stick, ready to plug in`() {
        runBlocking { withTimeout(5000) { s.state.first { it.msd != null } } }
        val folder = tmp.newFolder("for the other computer").apply { resolve("notes.txt").writeText("hello"); resolve("data.bin").writeBytes(ByteArray(2_000_000) { (it % 253).toByte() }) }
        val stick = dev.pocketkvm.core.FatImage(listOf(folder))
        s.uploadFiles(stick, folder.name, "")
        eventually(20, "no stick: $notices") { s.transfer.value == null && s.state.value.msd!!.drive.run { image?.name?.startsWith("for the other computer ") == true && image?.complete == true && !cdrom } }
        val name = s.state.value.msd!!.drive.image!!.name
        val back = File(tmp.root, "stick.img")
        s.download(name, back)
        eventually(15, "not downloaded: $notices") { back.exists() && s.transfer.value == null }
        assertEquals(stick.size, back.length())
        assertEquals(-1L, java.nio.file.Files.mismatch(back.toPath(), File(tmp.root, "want.img").also { w -> stick.open().use { a -> w.outputStream().use { a.copyTo(it) } } }.toPath()))
        s.request("Plug in") { setDriveConnected(true) }
        eventually(5, "not plugged in") { s.state.value.msd!!.drive.connected }
        s.uploadFiles(stick, "again", "")
        eventually(5, "nothing said: $notices") { notices.any { "Unplug" in it } }
        assertEquals(null, s.transfer.value)

        // Replaced while it is plugged in
        fun msd() = s.state.value.msd!!
        s.uploadFiles(stick, "second", "", Sticks.swap(msd(), stick.size, "")!!.also { assertEquals(name to true, it.old.name to it.plugged) })
        eventually(20, "not replaced: $notices") { s.transfer.value == null && msd().drive.run { connected && image?.name?.startsWith("second ") == true } && name !in msd().storage.images }

        // Cut off in the middle, the old one comes back
        val second = msd().drive.image!!.name
        val big = dev.pocketkvm.core.FatImage(listOf(tmp.newFile("big.bin").apply { java.io.RandomAccessFile(this, "rw").use { it.setLength(900_000_000) } }))
        s.uploadFiles(big, "big", "", Sticks.swap(msd(), big.size, ""))
        eventually(10, "not started: $notices") { (s.transfer.value?.done ?: 0) > 0 }
        s.cancelTransfer()
        eventually(15, "the old one isn't back: $notices") { s.transfer.value == null && msd().drive.run { connected && image?.name == second } && !msd().busy }
        assertTrue(second in msd().storage.images)

        s.request("Unplug") { setDriveConnected(false); selectImage(""); setCdrom(true); msd().storage.images.keys.filter { it.startsWith("second ") || it.startsWith("big ") }.forEach { removeImage(it) } }
        eventually(5, "not deleted") { second !in msd().storage.images }
    }

    @Test fun `terminal`() {
        val path = runBlocking { withTimeout(5000) { s.state.first { it.terminalPath != null } } }.terminalPath!!
        val socket = TerminalSocket(s.client, path)
        val model = TerminalModel(socket::input)
        val job = scope.launch { socket.run(80, 24, model::feed) {} }
        eventually(5, "no prompt") { "$" in model.buffer.screenLines || "#" in model.buffer.screenLines }
        socket.input("echo $((40+2))ă\r".toByteArray())
        eventually(5, "no answer:\n${model.buffer.screenLines}") { model.buffer.screenLines.lines().any { it.trim() == "42ă" } }
        job.cancel()
        model.close()
    }

    @Test fun `with the window closed the stream stops, unless the microphone needs it`() {
        s.configure { it.copy(sound = false) }
        media { it.live }
        s.setVisible(false)
        media(16) { !it.live }
        assertEquals("controls stay connected", Link.Online, s.link.value)
        s.configure { it.copy(mic = true) }
        media { it.live }
        s.configure { it.copy(mic = false) }
        media { !it.live }
        s.setVisible(true)
        media { it.live }
    }

    /** What the whole process takes, machine code included; the leak Java's own numbers don't show. */
    private fun memoryMb(): Long? = File("/proc/self/status").takeIf { it.exists() }?.readLines()?.first { it.startsWith("VmRSS") }?.filter(Char::isDigit)?.toLong()?.div(1024)

    @Test fun `memory stays level while video runs`() {
        for (mode in listOf(VideoMode.WEBRTC, VideoMode.DIRECT, VideoMode.MJPEG)) {
            s.configure { it.copy(videoMode = mode) }
            media { it.mode == mode && it.live && it.fps > 0 }
            Thread.sleep(4000)
            System.gc()
            val before = memoryMb() ?: return
            Thread.sleep(8000)
            System.gc()
            val grown = memoryMb()!! - before
            assertTrue("$mode grew by $grown MB in 8 seconds", grown < 60) // One uncompressed picture is 1.4 MB, and there were 240
        }
    }

    @Test fun `many connections one after another leave nothing behind`() = runBlocking {
        repeat(12) { n -> s.configure { it.copy(mic = n % 2 == 0, micRaw = n % 3 == 0) }; delay(if (n % 4 == 0) 60 else 700) }
        s.configure { it.copy(mic = false) }
        media { it.live && !it.micLive }
        s.close()
        val until = System.nanoTime() + 10_000_000_000
        while (Thread.getAllStackTraces().keys.any { it.name == "webrtc-control" }) {
            assertTrue("The thread of a closed connection is still there", System.nanoTime() < until)
            delay(100)
        }
    }
}
