package dev.pocketkvm

import dev.onvoid.webrtc.media.FourCC
import dev.onvoid.webrtc.media.video.NativeI420Buffer
import dev.onvoid.webrtc.media.video.VideoBufferConverter
import dev.onvoid.webrtc.media.video.VideoFrame
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.TerminalSocket
import dev.pocketkvm.core.driveSwitch
import dev.pocketkvm.core.folderSwitch
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.isUnplugged
import dev.pocketkvm.core.usbCable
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
import dev.pocketkvm.session.Turn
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse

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
        s = ActiveSession(devices[d.id]!!, devices, SettingsStore(folder), MacroStore(folder), Hardware(scope), dev.pocketkvm.data.ExchangeStore(folder, folder.resolve("exchange")), testCamera)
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
    private fun eventually(seconds: Int, what: String, check: () -> Boolean) { repeat(seconds * 5) { if (check()) return; Thread.sleep(200) }; throw AssertionError("$what\nNotices: $notices\nDrive: ${s.state.value.msd}") }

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

    // ---- File exchange ------------------------------------------------------------------------------------------

    private val exchanged get() = listOf("msd", "msd/memory").map { File(run, "$it/${dev.pocketkvm.session.Exchange.NAME}") }.let { l -> l.firstOrNull { it.exists() } ?: l[0] }

    /** The other computer changes the stick: from now on it holds exactly these files. */
    private fun overThere(ejected: Boolean = true, vararg files: Pair<String, String>) {
        val d = java.nio.file.Files.createTempDirectory(tmp.root.toPath(), "there").toFile()
        files.forEach { (n, c) -> File(d, n).apply { parentFile.mkdirs() }.writeText(c) }
        val i = dev.pocketkvm.core.FatImage(d.listFiles()!!.toList(), room = 128L shl 20)
        assertEquals("the same stick", exchanged.length(), i.size)
        java.io.RandomAccessFile(exchanged, "rw").use { o ->
            i.open().use { a -> val b = ByteArray(1 shl 20); while (true) { val n = a.read(b); if (n < 0) break; o.write(b, 0, n) } }
            // Windows' sign that it isn't done
            if (!ejected) { o.seek((1L shl 20) + 32 * 512 + 7); o.write(7) }
        }
    }

    private fun texts(d: File) = d.walk().filter { it.isFile }.associate { it.relativeTo(d).invariantSeparatorsPath to it.readText() }
    private fun turn(t: Turn, why: String) = eventually(12, "$why: not $t but ${s.exchange.value}") { s.exchange.value.turn == t && s.transfer.value == null }

    /** Whatever a test before this one left behind. */
    private fun startExchange() {
        runBlocking { withTimeout(5000) { s.state.first { it.msd?.storage?.images?.isNotEmpty() == true } } }
        if (s.state.value.msd!!.drive.connected) s.request("Unplug") { setDriveConnected(false) }
        eventually(5, "still plugged in") { !s.state.value.msd!!.drive.connected }
        s.deleteExchange()
        eventually(12, "not deleted") { s.exchange.value.run { image == null && turn == Turn.HERE } && !exchanged.exists() }
    }

    @Test fun `two changes to the exchange at the same moment both count`() {
        startExchange()
        for (i in 1..300) {
            val memory = i % 2 == 0
            s.deleteExchange()
            Thread.sleep(0, i * 7_000 % 900_000)
            s.keepInMemory(memory)
            Thread.sleep(5)
            eventually(1, "round $i: keep in memory $memory was forgotten") { s.exchange.value.inMemory == memory }
        }
    }

    @Test fun `files go there and back, in turns`() {
        startExchange()
        s.keepInMemory(false)
        val folder = File(s.exchange.value.folder)
        val before = File(folder.path + " (before)")
        fun drive() = s.state.value.msd!!.drive
        fun plugged() = drive().run { connected && !cdrom && rw && image?.name == dev.pocketkvm.session.Exchange.NAME }
        File(folder, "sub").mkdirs()
        File(folder, "a.txt").writeText("from here")
        File(folder, "sub/b.txt").writeText("stays")

        s.give()
        turn(Turn.THERE, "given")
        eventually(5, "not plugged in") { plugged() }
        val out = tmp.newFolder("their view")
        dev.pocketkvm.core.FatStick(exchanged).use { it.copyTo(out) }
        assertEquals(mapOf("a.txt" to "from here", "sub/b.txt" to "stays"), texts(out))
        assertEquals("of the size in the settings", 128.0, exchanged.length() / 1048576.0, .1)

        // Changed there, taken back
        overThere(true, "a.txt" to "changed there", "sub/b.txt" to "stays", "new/c.txt" to "new")
        File(folder, "written meanwhile.txt").writeText("not lost")
        s.takeBack()
        turn(Turn.HERE, "taken back")
        assertEquals(mapOf("a.txt" to "changed there", "sub/b.txt" to "stays", "new/c.txt" to "new"), texts(folder))
        assertEquals(mapOf("a.txt" to "from here", "sub/b.txt" to "stays", "written meanwhile.txt" to "not lost"), texts(before))
        assertTrue("$notices", notices.last() == "3 files are back")
        assertFalse("the next image isn't writable by accident", drive().connected || drive().rw)
        assertEquals("nothing left lying around", setOf(folder.name, before.name), folder.parentFile.list()!!.toSet())

        // Given again without a change: nothing is uploaded
        val time = exchanged.lastModified()
        s.give()
        turn(Turn.THERE, "given again")
        assertEquals(time, exchanged.lastModified())

        // Unplugged in the drive menu, with changes on it that nobody has fetched
        overThere(true, "a.txt" to "precious")
        s.request("Unplug") { setDriveConnected(false) }
        turn(Turn.WAITING, "unplugged elsewhere")
        s.give()
        turn(Turn.THERE, "given again, as it is")
        dev.pocketkvm.core.FatStick(exchanged).use { it.copyTo(tmp.newFolder("still there")) }
        assertEquals("precious", File(tmp.root, "still there/a.txt").readText())

        // Pulled out instead of ejected
        overThere(false, "a.txt" to "half done")
        s.takeBack()
        turn(Turn.HERE, "taken back without ejecting")
        assertTrue("$notices", "wasn't ejected" in notices.last())
        assertEquals("half done", File(folder, "a.txt").readText())
        // Nothing changed here, and still that stick isn't handed out again
        s.give()
        turn(Turn.THERE, "given after that")
        dev.pocketkvm.core.FatStick(exchanged).use { assertTrue("a new one", it.ejected) }
        s.takeBack()
        turn(Turn.HERE, "taken back once more")

        // Another image in the drive: the exchange keeps its hands off
        s.request("Other") { selectImage("memtest86-usb.img"); setDriveConnected(true) }
        eventually(5, "not plugged in") { drive().connected && s.exchange.value.obstacle != null }
        s.give(); s.takeBack()
        Thread.sleep(500)
        assertEquals("memtest86-usb.img" to true, drive().image?.name to drive().connected)
        assertTrue("$notices", "memtest86" in notices.last())
        s.request("Other") { setDriveConnected(false) }
        eventually(5, "not unplugged") { !drive().connected }

        // Deleted in the drive menu
        s.request("Delete") { removeImage(dev.pocketkvm.session.Exchange.NAME) }
        eventually(5, "still there") { s.exchange.value.image == null }
        assertEquals(Turn.HERE, s.exchange.value.turn)
        s.give()
        turn(Turn.THERE, "made anew")

        // Replaced on purpose
        overThere(true, "a.txt" to "unwanted")
        s.request("Unplug") { setDriveConnected(false) }
        turn(Turn.WAITING, "unplugged again")
        s.give(replace = true)
        turn(Turn.THERE, "replaced")
        val now = tmp.newFolder("replaced")
        dev.pocketkvm.core.FatStick(exchanged).use { it.copyTo(now) }
        assertEquals("half done", File(now, "a.txt").readText())

        // Sent again, but cancelled: no stick, and nobody is told that PiKVM lost one
        s.give(replace = true)
        eventually(8, "not started") { (s.transfer.value?.done ?: 0) > 0 || s.exchange.value.turn != Turn.THERE }
        s.cancelTransfer()
        eventually(15, "still busy") { s.transfer.value == null && !s.state.value.msd!!.busy }
        assertFalse(s.exchange.value.lost)
        assertEquals("half done", File(folder, "a.txt").readText())
        if (s.exchange.value.turn != Turn.THERE) { s.give(replace = true); turn(Turn.THERE, "given after the cut") }

        // Changed here and sent again while it is over there
        File(folder, "a.txt").writeText("second version")
        s.give()
        Thread.sleep(300)
        assertEquals("not without being told to", null, s.transfer.value)
        s.give(replace = true)
        eventually(5, "not started") { s.transfer.value != null }
        turn(Turn.THERE, "sent again")
        eventually(5, "not plugged in") { plugged() }
        val again = tmp.newFolder("again")
        dev.pocketkvm.core.FatStick(exchanged).use { it.copyTo(again) }
        assertEquals(mapOf("a.txt" to "second version"), texts(again))

        // Too much for it
        s.takeBack()
        turn(Turn.HERE, "back once more")
        java.io.RandomAccessFile(File(folder, "big.bin"), "rw").use { it.setLength(200L shl 20) }
        s.give()
        eventually(5, "nothing said: $notices") { "App settings" in notices.last() }
        assertEquals(Turn.HERE, s.exchange.value.turn)
        assertFalse(drive().connected)

        s.request("Clean up") { removeImage(dev.pocketkvm.session.Exchange.NAME); setCdrom(true) }
        eventually(5, "not deleted") { s.exchange.value.image == null }
    }

    @Test fun `the stick can live in PiKVM's memory`() {
        startExchange()
        val card = File(run, "msd/${dev.pocketkvm.session.Exchange.NAME}")
        val memory = File(run, "msd/memory/${dev.pocketkvm.session.Exchange.NAME}")
        val folder = File(s.exchange.value.folder).apply { mkdirs() }
        File(folder, "a.txt").writeText("one")
        eventually(5, "no place in memory") { s.exchange.value.inMemory == true }

        s.give()
        turn(Turn.THERE, "given in memory")
        assertEquals(true to false, memory.exists() to card.exists())
        overThere(true, "a.txt" to "two")
        s.takeBack()
        turn(Turn.HERE, "taken back")
        assertEquals("two", File(folder, "a.txt").readText())
        eventually(5, "memory isn't free again") { !memory.exists() && s.exchange.value.image == null }
        assertFalse(s.exchange.value.lost)

        // Not ejected: something may be missing, so the stick stays
        s.give(); turn(Turn.THERE, "given again")
        overThere(false, "a.txt" to "three")
        s.takeBack(); turn(Turn.HERE, "taken back without ejecting")
        assertTrue(memory.exists())

        // Moved to the card, and back
        s.keepInMemory(false)
        eventually(5, "not chosen") { s.exchange.value.inMemory == false }
        s.give(); turn(Turn.THERE, "given on the card")
        assertEquals(false to true, memory.exists() to card.exists())
        s.keepInMemory(true)
        assertEquals("not while it is over there", false, s.exchange.value.inMemory)
        s.takeBack(); turn(Turn.HERE, "back from the card")
        assertTrue("the card keeps it, to save a write", card.exists())
        s.keepInMemory(true)
        eventually(5, "not chosen") { s.exchange.value.inMemory == true }
        s.give(); turn(Turn.THERE, "moved into memory")
        assertEquals(true to false, memory.exists() to card.exists())

        // PiKVM restarts: nothing is plugged in any more, and its memory is empty
        overThere(true, "a.txt" to "never seen again")
        s.request("Restart") { setDriveConnected(false); selectImage("") }
        eventually(5, "still plugged in") { !s.state.value.msd!!.drive.connected }
        memory.delete()
        eventually(8, "not noticed") { s.exchange.value.lost }
        assertEquals(Turn.HERE, s.exchange.value.turn)
        assertEquals("the folder is untouched", "three", File(folder, "a.txt").readText())
        s.give(); turn(Turn.THERE, "given after the restart")
        assertFalse(s.exchange.value.lost)

        s.request("Unplug") { setDriveConnected(false); setCdrom(true) }
        turn(Turn.WAITING, "unplugged")
        s.deleteExchange()
        eventually(12, "not deleted") { s.exchange.value.image == null && !memory.exists() }
        assertFalse("deleted on purpose", s.exchange.value.lost)
    }

    @Test fun `an interrupted exchange loses nothing`() {
        startExchange()
        s.keepInMemory(false)
        val folder = File(s.exchange.value.folder).apply { mkdirs() }
        File(folder, "a.txt").writeText("here")
        // Cancelled on the way there
        s.give()
        eventually(5, "not started") { (s.transfer.value?.done ?: 0) > 0 || s.exchange.value.turn == Turn.THERE }
        s.cancelTransfer()
        eventually(10, "still busy") { s.transfer.value == null && !s.state.value.msd!!.busy }
        assertEquals("here", File(folder, "a.txt").readText())
        if (s.exchange.value.turn != Turn.THERE) { s.give(); turn(Turn.THERE, "given at the second try") }

        // Cancelled on the way back
        val noise = kotlin.random.Random(1).nextBytes(60_000_000)
        overThere(true, "a.txt" to "there", "noise.bin" to String(noise, Charsets.ISO_8859_1))
        s.takeBack()
        eventually(8, "not started: ${s.transfer.value}") { (s.transfer.value?.done ?: 0) > 0 || s.exchange.value.turn == Turn.HERE }
        s.cancelTransfer()
        eventually(10, "still busy") { s.transfer.value == null && !s.state.value.msd!!.busy }
        if ("Take back cancelled" in notices) {
            turn(Turn.WAITING, "cancelled")
            assertEquals(mapOf("a.txt" to "here"), texts(folder))
            assertEquals("no leftovers", listOf(folder.name), folder.parentFile.list()!!.toList())
            s.takeBack()
        }
        turn(Turn.HERE, "taken back at the second try")
        assertEquals("there", File(folder, "a.txt").readText())
        s.request("Clean up") { removeImage(dev.pocketkvm.session.Exchange.NAME); setCdrom(true) }
        eventually(5, "not deleted") { s.exchange.value.image == null }
    }

    @Test fun `a stick waits while PiKVM is busy with another upload`() {
        startExchange()
        s.keepInMemory(false)
        File(s.exchange.value.folder).apply { mkdirs() }.resolve("a.txt").writeText("here")
        val u = java.net.URI(address!!)
        java.net.Socket(u.host, u.port).use { other ->
            other.getOutputStream().apply {
                write("POST /api/msd/write?image=other.img&remove_incomplete=1 HTTP/1.1\r\nHost: ${u.host}\r\nCookie: auth_token=${s.client.cookies.token}\r\nContent-Type: application/octet-stream\r\nContent-Length: 50000000\r\n\r\n".toByteArray())
                write(ByteArray(3_000_000)); flush()
            }
            eventually(5, "the other upload didn't start") { s.state.value.msd!!.busy }
            s.give()
            Thread.sleep(2000)
            assertTrue("it can't be there yet: ${s.exchange.value} ${s.transfer.value} $notices", s.exchange.value.turn == Turn.HERE && s.transfer.value != null)
        }
        turn(Turn.THERE, "given once the other one ended")
        s.request("Unplug") { setDriveConnected(false) }
        s.deleteExchange()
        eventually(12, "not deleted") { s.exchange.value.image == null }
    }

    @Test fun `the virtual drive stops and starts`() {
        fun now() = s.state.value.run { msd?.online to driveSwitch?.run { state && !busy } }
        eventually(5, "no switch: ${now()}") { now() == (true to true) }
        repeat(2) {
            s.request("Stop") { stopDrive(false) }
            eventually(10, "not stopped: ${now()} $notices") { s.state.value.run { msd?.online == false && driveSwitch?.run { !state && !busy } == true } }
            s.request("Start") { startDrive() }
            eventually(10, "not started: ${now()} $notices") { now() == (true to true) && s.state.value.msd!!.storage.images.isNotEmpty() }
        }
    }

    // ---- Shared folder ------------------------------------------------------------------------------------------

    private val share = File(run, "mtp/share")
    private fun plugged() = File(run, "sys/kernel/config/usb_gadget/kvmd/configs/c.1").list()!!.toSet()
    private fun shareDone(why: String) = eventually(30, "$why: $notices") { !s.usbBusy.value && s.transfer.value == null }
    private fun view(vararg path: String) = runBlocking { s.shared.view(path.toList()) }

    /** The port is full: keyboard, two mice, microphone, camera, drive. */
    @Test fun `everything on the USB port but keyboard and mouse can be turned on and off, and never too much`() {
        val before = plugged()
        assertTrue("$before", before.containsAll(listOf("hid.usb0", "hid.usb1", "hid.usb2", "uac2.usb0", "uvc.usb0", "mass_storage.usb0")) && "ffs.usb0" !in before)
        eventually(5, "no switches") { s.state.value.folderSwitch != null && s.state.value.driveSwitch != null }
        val port = runBlocking { s.usb.port() }!!
        assertEquals("9 of 9, 3 missing", listOf(9, 9, 3), listOf(port.used, port.slots, port.missing(port.folder!!)))
        assertEquals(listOf("mass_storage.usb0", "hid.usb2", "uac2.usb0", "uvc.usb0", "ffs.usb0").toSet(), port.functions.filter(s.usb::canSwitch).map { it.name }.toSet())

        fun turn(name: String, on: Boolean, vararg now: String) { s.turnUsb(name, on); shareDone("$name $on"); assertEquals("$name $on: $notices", now.toSet(), before - plugged()) }
        fun refused(name: String, on: Boolean, why: String) { val was = plugged(); notices.clear(); s.turnUsb(name, on); shareDone(""); assertTrue("$notices", notices.any { why in it }); assertEquals("nothing was touched", was, plugged()) }
        refused("ffs.usb0", true, "needs 3 slots on PiKVM's USB port, and 0 are free. Turn something else off")
        refused("hid.usb0", false, "Keyboard has to stay on")
        turn("uvc.usb0", false, "uvc.usb0")
        eventually(5, "not known") { s.state.value.isUnplugged(KvmClient.CAMERA) }
        refused("ffs.usb0", true, "2 are free")
        turn("hid.usb2", false, "uvc.usb0", "hid.usb2")
        turn("ffs.usb0", true, "uvc.usb0", "hid.usb2")
        assertTrue("ffs.usb0" in plugged())
        eventually(5, "not shown") { s.state.value.folderSwitch?.state == true }
        refused("uvc.usb0", true, "Camera needs 2 slots")

        // The drive's own menu can't put too much there either
        runBlocking { s.request("Stop the drive") { stopDrive(false) } }
        eventually(20, "drive not off") { "mass_storage.usb0" !in plugged() && s.state.value.driveSwitch?.run { !busy && !state } == true }
        turn("hid.usb2", true, "uvc.usb0", "mass_storage.usb0")
        notices.clear()
        s.request("Start the drive") { startDrive() }
        eventually(5, "nothing said") { notices.any { "Virtual drive needs 2 slots" in it } }

        turn("ffs.usb0", false, "uvc.usb0", "mass_storage.usb0")
        turn("uvc.usb0", true, "mass_storage.usb0")
        s.request("Start the drive") { startDrive() }
        eventually(20, "not as before: $notices") { plugged() == before }
        eventually(10, "no images: $notices") { s.state.value.msd?.run { online && storage.images.isNotEmpty() } == true }
    }

    @Test fun `files go into the shared folder and come out of it`() {
        share.listFiles()!!.forEach { it.deleteRecursively() }
        val from = tmp.newFolder("from here")
        val time = java.time.Instant.parse("2024-02-29T10:20:30Z")
        fun File.old() = also { java.nio.file.Files.setLastModifiedTime(it.toPath(), java.nio.file.attribute.FileTime.from(time)) }
        val big = File(from, "big.bin").apply { writeBytes(ByteArray(20_000_000) { (it % 251).toByte() }) }.old()
        val odd = File(from, "ș ț ü 文 & + % # %41 'q' [1];.txt").apply { writeText("odd") }.old()
        val empty = File(from, "empty").apply { createNewFile() }
        val folder = File(from, "folder").apply { resolve("in/deep").mkdirs(); resolve("in/deep/a.txt").writeText("a"); resolve("b.txt").writeText("b"); resolve("nothing").mkdir() }
        java.nio.file.Files.createSymbolicLink(folder.toPath().resolve("link"), java.nio.file.Path.of("/etc/passwd"))

        s.addToShared(listOf(big, odd, empty, folder)); shareDone("not added")
        assertEquals(notices.toString(), setOf("big.bin", odd.name, "empty", "folder"), share.list()!!.toSet())
        assertTrue(File(share, "big.bin").readBytes().contentEquals(big.readBytes()))
        assertEquals("odd", File(share, odd.name).readText())
        assertEquals(time.toEpochMilli(), File(share, "big.bin").lastModified())
        assertEquals("links stay here", setOf("in", "b.txt", "nothing"), File(share, "folder").list()!!.toSet())
        assertEquals("a", File(share, "folder/in/deep/a.txt").readText())
        assertEquals("nothing half done is left", emptyList<String>(), File(run, "mtp/tmp").list()!!.toList())
        val v = view()!!
        assertEquals(listOf("folder", "big.bin", "empty", odd.name), v.items.map { it.name })
        assertTrue("$v", v.free in 1 until v.size)
        assertEquals(time, v.items.first { it.name == "big.bin" }.changed)
        File(share, ".hidden").writeText("h")
        assertTrue("names with a dot count too", view()!!.items.any { it.name == ".hidden" })

        // Into the folder that is open, over what is there
        s.sharedPath.value = listOf("folder")
        s.addToShared(listOf(File(tmp.newFolder(), "b.txt").apply { writeText("newer") }, File(tmp.newFolder(), "in").apply { mkdir(); resolve("c.txt").writeText("c") })); shareDone("not replaced")
        assertEquals("newer", File(share, "folder/b.txt").readText())
        assertEquals("folders are joined", setOf("deep", "c.txt"), File(share, "folder/in").list()!!.toSet())
        s.sharedPath.value = emptyList()

        // Windows can't tell these from what is there
        s.addToShared(listOf(File(tmp.newFolder(), "FOLDER").apply { resolve("IN").mkdirs(); resolve("B.TXT").writeText("newest"); resolve("IN/C.TXT").writeText("C"); resolve("IN/more").writeText("m") })); shareDone("not replaced")
        assertEquals("one folder", listOf("folder"), share.list()!!.filter { it.equals("folder", true) })
        assertEquals("newest", File(share, "folder/b.txt").readText())
        assertEquals("C", File(share, "folder/in/c.txt").readText())
        assertEquals(setOf("deep", "c.txt", "more"), File(share, "folder/in").list()!!.toSet())

        // Back out, with names that the other computer thought up
        File(share, "theirs").apply { mkdir(); resolve("..\\up.txt").writeText("1"); resolve("CON").writeText("2"); resolve("a:b?.txt").writeText("3"); resolve("A").writeText("4"); resolve("a").writeText("5"); resolve("sub").mkdir(); resolve("sub/.env").writeText("6") }
        val to = tmp.newFolder("to here")
        fun item(n: String) = view()!!.items.first { it.name == n }
        s.takeFromShared(item("theirs"), File(to, "theirs")); shareDone("folder not taken")
        assertEquals(notices.toString(), mapOf(".._up.txt" to "1", "_CON" to "2", "a_b_.txt" to "3", "A" to "4", "a (2)" to "5", "sub/.env" to "6"), texts(File(to, "theirs")))
        s.takeFromShared(item("big.bin"), File(to, "mine.bin")); shareDone("file not taken")
        assertTrue(File(to, "mine.bin").readBytes().contentEquals(big.readBytes()))
        assertEquals(time.toEpochMilli(), File(to, "mine.bin").lastModified())
        s.takeFromShared(item(odd.name), File(to, "mine.bin")); shareDone("not replaced")
        assertEquals("odd", File(to, "mine.bin").readText())
        assertEquals("nothing else is left", setOf("theirs", "mine.bin"), to.list()!!.toSet())
        notices.clear()
        s.takeFromShared(item("theirs"), File(to, "theirs")); shareDone("")
        assertTrue("a folder is never replaced: $notices", notices.any { "already" in it } && texts(File(to, "theirs")).size == 6)

        s.deleteFromShared(item("folder")); s.deleteFromShared(item(odd.name)); s.deleteFromShared(item("empty"))
        eventually(5, "not deleted: $notices") { share.list()!!.toSet() == setOf("big.bin", "theirs", ".hidden") }
        s.deleteFromShared(dev.pocketkvm.core.SharedItem("gone already", false))

        // Nothing is left out without a word
        notices.clear()
        val chain = List(62) { "d" }.joinToString("/")
        s.addToShared(listOf(File(from, "deep").apply { resolve(chain).mkdirs() })); shareDone("")
        assertTrue("$notices", notices.any { "too many folders" in it } && "deep" !in share.list()!!)
        notices.clear()
        File(share, "deep/$chain").mkdirs()
        s.takeFromShared(item("deep"), File(to, "deep")); shareDone("")
        assertTrue("$notices", notices.any { "too many folders" in it } && "deep" !in to.list()!!)
        s.deleteFromShared(item("deep"))
        eventually(5, "not deleted: $notices") { "deep" !in share.list()!! }

        // Too much, and cut off in the middle
        notices.clear()
        val huge = File(from, "huge").apply { java.io.RandomAccessFile(this, "rw").use { it.setLength(1L shl 43) } }
        s.addToShared(listOf(huge)); shareDone("")
        assertTrue("$notices", notices.any { "don't fit" in it } && "huge" !in share.list()!!)
        java.io.RandomAccessFile(huge, "rw").use { it.setLength(900L shl 20) }
        s.addToShared(listOf(huge))
        eventually(10, "not started: $notices") { (s.transfer.value?.done ?: 0) > 0 || s.transfer.value == null }
        s.cancelTransfer(); shareDone("not cancelled")
        eventually(5, "half of it is left") { File(run, "mtp/tmp").list()!!.isEmpty() }
        assertTrue("huge" !in share.list()!! || File(share, "huge").length() == 900L shl 20)
        share.listFiles()!!.forEach { it.deleteRecursively() }
        assertEquals(null, view("no such folder"))
    }

    @Test fun `a file that is still being written is not taken`() {
        val f = File(share, "growing.log").apply { writeBytes(ByteArray(40_000_000)) } // Big enough to grow while it is copied
        val on = java.util.concurrent.atomic.AtomicBoolean(true)
        val t = kotlin.concurrent.thread { while (on.get()) { f.appendText("x".repeat(200_000)); Thread.sleep(1) } }
        val to = File(tmp.root, "growing.log")
        try {
            notices.clear()
            s.takeFromShared(view()!!.items.first { it.name == "growing.log" }, to); shareDone("")
        } finally {
            on.set(false); t.join(); f.delete()
        }
        assertTrue("$notices", notices.any { "still writing" in it } && !to.exists())
    }

    @Test fun `the shared folder is only for who is signed in, and never runs a page from it`() {
        share.listFiles()!!.forEach { it.deleteRecursively() }
        File(share, "page.html").writeText("<script>1</script>"); File(share, "index.html").writeText("<script>2</script>")
        fun ask(path: String, method: String = "GET", token: Boolean = true) = (java.net.URI("$address/$path").toURL().openConnection() as java.net.HttpURLConnection).apply {
            instanceFollowRedirects = false; requestMethod = method
            if (token) setRequestProperty("Cookie", "auth_token=${s.client.cookies.token}")
            if (method == "PUT") { doOutput = true; outputStream.use { it.write(1) } }
        }
        for ((m, p) in listOf("GET" to "mtp-api/files/", "GET" to "mtp-api/files/page.html", "PUT" to "mtp-api/files/evil", "DELETE" to "mtp-api/files/page.html", "GET" to "mtp-api/state", "GET" to "mtp-api/list"))
            assertEquals("$m $p", 401, ask(p, m, false).responseCode)
        assertEquals(302, ask("mtp-share/", token = false).responseCode)
        assertEquals(setOf("page.html", "index.html"), share.list()!!.toSet())
        ask("mtp-api/files/page.html").run {
            assertEquals(200, responseCode); assertEquals("nosniff", getHeaderField("X-Content-Type-Options"))
            assertTrue(contentType, contentType.startsWith("application/octet-stream"))
            assertTrue(getHeaderField("Content-Security-Policy").run { "sandbox" in this && "allow-scripts" !in this })
            assertEquals("attachment", getHeaderField("Content-Disposition"))
        }
        // The page itself is always the add-on's own, see testing/test_page.py
        ask("mtp-share/").run { assertEquals(200, responseCode); assertTrue(getHeaderField("Content-Security-Policy").startsWith("default-src 'none'; script-src 'self'")); assertTrue("<h1>Shared folder</h1>" in inputStream.reader().readText()) }
        assertEquals("nothing of the folder is there", 404, ask("mtp-share/page.html").responseCode)
        for ((m, p) in listOf("PUT" to "mtp-share/evil", "DELETE" to "mtp-share/page.html", "DELETE" to "mtp-api/files/", "PUT" to "mtp-api/list", "GET" to "mtp-api/list?path=..", "GET" to "mtp-api/list?path=../../../../etc", "GET" to "mtp-api/list?path=%00", "GET" to "mtp-api/list?path=%ff", "PUT" to "mtp-api/files/%2e%2e/evil", "GET" to "mtp-api/files../info.json"))
            assertTrue("$m $p", ask(p, m).responseCode in 300..499)
        assertTrue(!File(run, "mtp/evil").exists() && share.isDirectory)
        share.listFiles()!!.forEach { it.delete() }
    }

    /** What the pretended computer noticed. */
    private fun events(): List<String> {
        val body = java.net.URI("$address/api/test/events").toURL().readText()
        val list = dev.pocketkvm.core.KvmJson.parseToJsonElement(body).jsonObject["result"]!!.jsonObject["events"]!!.jsonArray
        return list.map { e -> e.jsonArray.joinToString(" ") { it.toString().trim('"') } }
    }

    @Test fun `ordinary files arrive as a USB stick, ready to plug in`() {
        runBlocking { withTimeout(5000) { s.state.first { it.msd != null } } }
        java.net.URI("$address/api/test/events").toURL().openConnection().let { (it as java.net.HttpURLConnection).requestMethod = "DELETE"; it.responseCode }
        val folder = tmp.newFolder("for the other computer").apply { resolve("notes.txt").writeText("hello"); resolve("data.bin").writeBytes(ByteArray(2_000_000) { (it % 253).toByte() }) }
        val stick = dev.pocketkvm.core.FatImage(listOf(folder))
        val name = Sticks.NAME
        s.uploadFiles(stick, "")
        eventually(20, "no stick: $notices") { s.transfer.value == null && s.state.value.msd!!.drive.run { image?.name == name && image?.complete == true && !cdrom } }
        eventually(5, "not in the list") { s.state.value.msd!!.storage.images[name]?.run { this.name == name && complete } == true }
        val back = File(tmp.root, "stick.img")
        s.download(name, back)
        eventually(15, "not downloaded: $notices") { back.exists() && s.transfer.value == null }
        assertEquals(stick.size, back.length())
        assertEquals(-1L, java.nio.file.Files.mismatch(back.toPath(), File(tmp.root, "want.img").also { w -> stick.open().use { a -> w.outputStream().use { a.copyTo(it) } } }.toPath()))
        // The computer has seen a CD drive so far, so USB is reconnected once
        fun usb() = events().filter { it.startsWith("usb ") }
        eventually(5, "no USB switch") { s.state.value.usbCable != null }
        s.request("Plug in") { plugDriveIn(false, s.state.value.usbCable) }
        eventually(8, "not plugged in: $notices") { s.state.value.msd!!.drive.connected && usb() == listOf("usb stick") && s.state.value.usbCable != null }

        // Replaced while it is plugged in
        fun msd() = s.state.value.msd!!
        val bigger = dev.pocketkvm.core.FatImage(listOf(tmp.newFile("more.bin").apply { writeBytes(ByteArray(50_000_000)) }))
        assertEquals(true, Sticks.old(msd())!!.plugged)
        s.uploadFiles(bigger, "")
        eventually(20, "not replaced: $notices") { s.transfer.value == null && msd().drive.run { connected && !cdrom && image?.name == name && image?.size == bigger.size } }
        assertEquals("a stick for a stick needs no reconnecting", listOf("usb stick"), usb())

        // Cut off in the middle, and then once more
        val big = dev.pocketkvm.core.FatImage(listOf(tmp.newFile("big.bin").apply { java.io.RandomAccessFile(this, "rw").use { it.setLength(900_000_000) } }))
        s.uploadFiles(big, "")
        eventually(10, "not started: $notices") { (s.transfer.value?.done ?: 0) > 0 }
        s.cancelTransfer()
        eventually(15, "still busy: $notices") { s.transfer.value == null && !msd().busy && !msd().drive.connected }
        s.uploadFiles(stick, "")
        eventually(20, "not after a cut: $notices") { s.transfer.value == null && msd().drive.image?.run { this.name == name && complete && size == stick.size } == true && name in msd().storage.images }

        // Something else is plugged in
        val iso = tmp.newFile("other.iso").apply { writeBytes(ByteArray(1_000_000)) }
        s.upload(iso, "")
        eventually(10, "no image: $notices") { s.transfer.value == null && msd().storage.images["other.iso"]?.complete == true && msd().drive.image?.name == "other.iso" }
        s.request("Plug in") { setDriveConnected(true) }
        eventually(5, "not plugged in: $notices") { msd().drive.connected }
        notices.clear()
        s.uploadFiles(stick, "")
        eventually(5, "nothing said: $notices") { notices.any { "Unplug" in it } }
        assertEquals(null, s.transfer.value)

        s.request("Unplug") { setDriveConnected(false); selectImage(""); setCdrom(true); removeImage(name); removeImage("other.iso") }
        eventually(5, "not deleted") { name !in msd().storage.images }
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
