package dev.pocketkvm

import dev.onvoid.webrtc.media.video.VideoCaptureCapability
import dev.pocketkvm.core.MsdDrive
import dev.pocketkvm.core.MsdImage
import dev.pocketkvm.core.MsdPart
import dev.pocketkvm.core.MsdState
import dev.pocketkvm.core.MsdStorage
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.DeviceStore
import dev.pocketkvm.data.KeyFileSecrets
import dev.pocketkvm.data.MacroStore
import dev.pocketkvm.data.SavedMacro
import dev.pocketkvm.data.SettingsStore
import dev.pocketkvm.media.Pace
import dev.pocketkvm.media.bestMode
import dev.pocketkvm.session.Sticks
import dev.pocketkvm.system.HeldPointer
import dev.pocketkvm.system.SingleInstance
import dev.pocketkvm.ui.Notches
import dev.pocketkvm.ui.looksLikeImage
import dev.pocketkvm.ui.size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class PartsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val folder get() = tmp.root.toPath()

    /** A pointer on a screen of 2000 × 1000, which programs can move only when [movable]. */
    private class Pointer(var movable: Boolean) {
        var x = 500; var y = 500
        val held = HeldPointer({ java.awt.Point(x, y) }, { a, b -> if (movable) { x = a; y = b } }, {})
        fun push(dx: Int, dy: Int) { x = (x + dx).coerceIn(0, 1999); y = (y + dy).coerceIn(0, 999) }
        fun moved() = held.moved().let { it.x to it.y }
    }

    @Test fun `which USB stick a drop replaces`() {
        fun image(n: String, removable: Boolean = true) = n to MsdImage(n, 40, removable = removable)
        val images = mapOf(image("a 2026-12-20 10.00.00.img"), image("b 2026-12-21 10.00.00.img"), image("debian.iso"), image("disk 2026.img"), image("x/c 2026-12-19 10.00.00.img"))
        fun msd(chosen: String? = null, plugged: Boolean = false, free: Long = 1000) = MsdState(
            enabled = true, online = true, drive = MsdDrive(chosen?.let(images::get), plugged), storage = MsdStorage(images, mapOf("" to MsdPart(5000, free), "x" to MsdPart(5000, free))),
        )
        assertEquals("the newest", "b 2026-12-21 10.00.00.img", Sticks.swap(msd("debian.iso"), 40, "")!!.old.name)
        assertEquals("the chosen one", "a 2026-12-20 10.00.00.img", Sticks.swap(msd("a 2026-12-20 10.00.00.img", true), 40, "")!!.old.name)
        assertEquals("something else is plugged in", null, Sticks.swap(msd("debian.iso", true), 40, ""))
        assertEquals("never the user's own images", null, Sticks.swap(MsdState(storage = MsdStorage(mapOf(image("debian.iso"), image("disk 2026.img")))), 40, ""))
        assertEquals(false, Sticks.swap(msd(), 1000, "")!!.firstDelete)
        assertEquals("no room for both", true, Sticks.swap(msd(free = 30), 40, "")!!.firstDelete)
        assertEquals("deleting it frees nothing there", false, Sticks.swap(msd("x/c 2026-12-19 10.00.00.img", free = 30), 40, "")!!.firstDelete)
        assertEquals(true, Sticks.nameFor("my: notes?.txt").matches(Regex("my_ notes_ \\d{4}-.*\\.img")))
    }

    @Test fun `a held pointer tells how far the mouse went`() {
        val p = Pointer(true)
        assertTrue(p.held.hold(java.awt.Point(700, 400)))
        assertEquals(700 to 400, p.x to p.y)
        assertEquals(0 to 0, p.moved())
        p.push(12, -3); assertEquals(12 to -3, p.moved())
        assertEquals(700 to 400, p.x to p.y)
        assertEquals(0 to 0, p.moved())
    }

    @Test fun `a pointer that can't be held is left alone, and never runs away`() {
        val p = Pointer(false)
        assertFalse(p.held.hold(java.awt.Point(500, 500)))
        p.movable = true
        assertTrue(p.held.hold(java.awt.Point(700, 400)))
        p.movable = false
        p.push(30, 0)
        assertEquals(30 to 0, p.moved())
        repeat(100) { assertEquals("the hand is still", 0 to 0, p.moved()) }
        p.push(-5, 2)
        assertEquals(-5 to 2, p.moved())
    }

    @Test fun `a copied part of the picture is what the screen shows, also when turned`() {
        // Left half red, right half blue, with a green top left corner
        fun fill(b: java.nio.ByteBuffer) { for (y in 0 until 40) for (x in 0 until 80) { val c = if (x < 10 && y < 10) 0x00FF00 else if (x < 40) 0xFF0000 else 0x0000FF; b.put(c.toByte()).put((c shr 8).toByte()).put((c shr 16).toByte()).put(-1) } }
        fun java.awt.image.BufferedImage.at(x: Int, y: Int) = getRGB(x, y) and 0xFFFFFF
        val s = dev.pocketkvm.media.VideoScreen()
        assertNull(s.part(0f, 0f, 1f, 1f))
        s.show(80, 40, 0, ::fill)
        s.part(0f, 0f, 1f, 1f)!!.let { assertEquals(80 to 40, it.width to it.height); assertEquals(listOf(0x00FF00, 0xFF0000, 0x0000FF), listOf(it.at(2, 2), it.at(20, 20), it.at(70, 2))) }
        s.part(.5f, .5f, .75f, 1f)!!.let { assertEquals(20 to 20, it.width to it.height); assertEquals(0x0000FF, it.at(0, 0)) }
        s.show(80, 40, 90, ::fill) // Clockwise: the corner goes to the top right, red is above blue
        s.part(0f, 0f, 1f, 1f)!!.let { assertEquals(40 to 80, it.width to it.height); assertEquals(listOf(0x00FF00, 0xFF0000, 0x0000FF), listOf(it.at(37, 2), it.at(20, 20), it.at(20, 70))) }
        s.clear()
    }

    @Test fun `only disk images are uploaded as they are`() {
        assertTrue(listOf("debian.ISO", "a.b.img", "x.raw").all(::looksLikeImage))
        assertFalse(listOf("setup.exe", "photos.zip", "iso", "notes").any(::looksLikeImage))
    }

    @Test fun `a grabbed mouse has room in every direction`() {
        val area = java.awt.Rectangle(-1920, 100, 1200, 900)
        fun at(x: Int, y: Int) = roomToMove(java.awt.Point(x, y), area).let { it.x to it.y }
        assertEquals("the click itself, when there is room", -1300 to 500, at(-1300, 500))
        assertEquals(-1620 to 400, at(-1920, 100))
        assertEquals(-1020 to 700, at(-721, 999))
        val small = java.awt.Rectangle(0, 0, 300, 90)
        assertEquals(200 to 30, roomToMove(java.awt.Point(299, 0), small).let { it.x to it.y })
        assertEquals(0 to 0, roomToMove(java.awt.Point(0, 0), java.awt.Rectangle(0, 0, 1, 1)).let { it.x to it.y })
    }

    @Test fun `sizes and titles`() {
        assertEquals("790 MB", size(828375040))
        assertEquals("7.1 GB", size(7654604800))
        assertEquals("512 B", size(512))
        assertEquals("100.84.12.7", Device(address = "https://100.84.12.7/").title)
    }

    @Test fun `settings survive a restart, and a damaged file`() {
        SettingsStore(folder).update { it.copy(volume = 35, micId = "x") }
        assertEquals(35, SettingsStore(folder).flow.value.volume)
        folder.resolve("settings.json").writeText("{ \"volume\": 3")
        assertEquals(100, SettingsStore(folder).flow.value.volume)
        assertTrue("the old file is kept aside", folder.resolve("settings.json.damaged").exists())
    }

    @Test fun `settings of a newer version don't get in the way`() {
        folder.resolve("settings.json").writeText("""{"volume":20,"somethingNew":true}""")
        assertEquals(20, SettingsStore(folder).flow.value.volume)
    }

    @Test fun `passwords and tokens are never written in the clear`() {
        val s = DeviceStore(folder)
        val d = Device(name = "Lab", address = "https://10.0.0.2/")
        s.save(d, "hunter2-ă")
        s.setToken(d.id, "token-123")
        val text = folder.resolve("devices.json").readText()
        assertFalse("hunter2" in text || "token-123" in text)
        val again = DeviceStore(folder)
        assertEquals("hunter2-ă", again.password(again[d.id]!!))
        assertEquals("token-123", again.token(again[d.id]!!))
    }

    @Test fun `login and certificate belong to one address and account`() {
        val s = DeviceStore(folder)
        val d = Device(address = "https://a/")
        s.save(d, "p"); s.setToken(d.id, "t"); s.setPin(d.id, "AA")
        s.save(s[d.id]!!.copy(name = "New name"))
        assertEquals("t", s.token(s[d.id]!!))
        assertEquals("p", s.password(s[d.id]!!))
        s.save(s[d.id]!!.copy(user = "other"))
        assertNull(s.token(s[d.id]!!))
        assertEquals("AA", s[d.id]!!.pin)
        s.save(s[d.id]!!.copy(address = "https://b/"))
        assertNull(s[d.id]!!.pin)
    }

    @Test fun `key file encryption`() {
        val s = KeyFileSecrets(folder.resolve("k"))
        assertNotEquals("same text, different result", s.seal("x"), s.seal("x"))
        assertEquals("x", KeyFileSecrets(folder.resolve("k")).open(s.seal("x")))
        assertNull(KeyFileSecrets(folder.resolve("other")).open(s.seal("x")))
        assertNull(s.open("not base64!"))
    }

    @Test fun `macros are kept sorted and replaced by name`() {
        MacroStore(folder).apply { save(SavedMacro("b", "[]")); save(SavedMacro("A", "[]")); save(SavedMacro("b", "[1]")) }
        assertEquals(listOf(SavedMacro("A", "[]"), SavedMacro("b", "[1]")), MacroStore(folder).macros.value)
    }

    @Test fun `a second start wakes the first and gives up`() {
        val shown = CountDownLatch(1)
        val first = SingleInstance(folder)
        assertTrue(first.claim { shown.countDown() })
        // In one process Java refuses the lock with an exception, in two with null; both mean "taken"
        assertFalse(SingleInstance(folder).claim {})
        assertTrue(shown.await(3, TimeUnit.SECONDS))
        first.release()
        val next = SingleInstance(folder)
        assertTrue(next.claim {})
        next.release()
    }

    private fun mode(w: Int, h: Int, f: Int) = VideoCaptureCapability(w, h, f)

    @Test fun `camera mode`() {
        val all = listOf(mode(640, 480, 30), mode(1280, 720, 10), mode(1280, 720, 30), mode(1280, 960, 30), mode(1920, 1080, 30), mode(3840, 2160, 30))
        assertEquals(mode(1280, 720, 30), bestMode(all, 1280, 720, 30))
        assertEquals(mode(640, 480, 30), bestMode(all, 640, 480, 30))
        assertEquals("right shape before smaller size", mode(1280, 720, 30), bestMode(all, 960, 540, 30))
        assertEquals("nothing is big enough: the biggest", mode(640, 480, 30), bestMode(listOf(mode(320, 240, 30), mode(640, 480, 30)), 1280, 720, 30))
        assertEquals("size before speed", mode(1280, 720, 10), bestMode(listOf(mode(640, 480, 30), mode(1280, 720, 10)), 1280, 720, 30))
        assertNull(bestMode(emptyList(), 640, 480, 30))
    }

    @Test fun `camera frames are thinned out evenly`() {
        fun kept(cameraFps: Int, want: Int): Int { val p = Pace(want); return (0 until cameraFps * 2).count { p.take(it * 1_000_000_000L / cameraFps) } }
        assertEquals(60.0, kept(60, 30).toDouble(), 1.0)
        assertEquals("a slower camera loses nothing", 30, kept(15, 30))
        assertEquals("equal speeds lose nothing", 60, kept(30, 30))
        assertEquals(20.0, kept(30, 10).toDouble(), 1.0)
    }

    @Test fun `fine wheels add up to whole notches`() {
        val got = ArrayList<Pair<Int, Int>>()
        val n = Notches()
        repeat(10) { n.add(0f, 0.25f, 1) { x, y -> got += x to y } }
        assertEquals(listOf(0 to 1, 0 to 1), got)
        n.add(0f, -1f, 1) { x, y -> got += x to y }
        assertEquals("turning back counts at once", 0 to -1, got.last())
        n.add(0f, 1f, 3) { x, y -> got += x to y }
        assertEquals(0 to 3, got.last())
    }
}
