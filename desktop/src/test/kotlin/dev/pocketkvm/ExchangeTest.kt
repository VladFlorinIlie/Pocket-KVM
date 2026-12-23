package dev.pocketkvm

import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.MsdDrive
import dev.pocketkvm.core.MsdImage
import dev.pocketkvm.core.MsdState
import dev.pocketkvm.core.MsdStorage
import dev.pocketkvm.core.parseDeviceUrl
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.ExchangeNote
import dev.pocketkvm.data.ExchangeStore
import dev.pocketkvm.data.onWindows
import dev.pocketkvm.session.Exchange
import dev.pocketkvm.session.FolderContents
import dev.pocketkvm.session.Turn
import io.airlift.compress.zstd.ZstdInputStream
import io.airlift.compress.zstd.ZstdOutputStream
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files

/** The rules of the file exchange. Whole turns against PiKVM's own code are in [EndToEndTest]. */
class ExchangeTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun texts(d: File) = d.walk().filter { it.isFile }.associate { it.relativeTo(d).invariantSeparatorsPath to it.readText() }
    private fun File.put(vararg f: Pair<String, String>) = apply { f.forEach { (n, c) -> File(this, n).apply { parentFile.mkdirs() }.writeText(c) } }

    // ---- Whose turn it is ---------------------------------------------------------------------------------------

    private val ours = MsdImage(Exchange.NAME, 100, complete = true, inStorage = true, removable = true, modTs = 50.0)
    private val iso = MsdImage("debian.iso", 100, complete = true, inStorage = true)
    private fun msd(chosen: MsdImage? = null, plugged: Boolean = false, image: MsdImage? = ours, online: Boolean = true) =
        MsdState(true, online, false, MsdDrive(chosen, plugged), MsdStorage(listOfNotNull(image, iso).associateBy { it.name }))
    private fun turn(m: MsdState?, changed: Double? = 50.0) = Exchange.state(m, ExchangeNote("f", "s", changed)).let { it.turn to (it.obstacle == null) }

    @Test fun `whose turn it is comes from PiKVM`() {
        assertEquals(Turn.HERE to true, turn(msd()))
        assertEquals("chosen, but not plugged in", Turn.HERE to true, turn(msd(ours)))
        assertEquals(Turn.THERE to true, turn(msd(ours, true)))
        assertEquals("plugged in before the list has it", Turn.THERE to true, turn(msd(ours, true, image = null)))
        assertEquals("given, and unplugged elsewhere", Turn.WAITING to true, turn(msd(), changed = null))
        assertEquals("changed from another computer", Turn.WAITING to true, turn(msd(), changed = 49.0))
        assertEquals("never been there", Turn.HERE to true, turn(msd(image = null), changed = null))
        assertEquals("half an upload is worth nothing", Turn.HERE to true, turn(msd(image = ours.copy(complete = false)), changed = null))
    }

    @Test fun `another image in the drive is left alone`() {
        assertEquals(Turn.HERE to false, turn(msd(iso, true)))
        assertEquals(Turn.WAITING to false, turn(msd(iso, true), changed = null))
        assertEquals("chosen only, that harms nobody", Turn.HERE to true, turn(msd(iso, false)))
        assertEquals("stopped", Turn.HERE to false, turn(msd(online = false)))
        assertEquals("nothing known yet", Turn.HERE to false, turn(null))
    }

    // ---- The folder ---------------------------------------------------------------------------------------------

    @Test fun `new files come in, the ones from before stay next to it for one turn`() {
        val folder = tmp.newFolder("Rig").put("a" to "old", "sub/b" to "old")
        Exchange.swap(folder.toPath(), tmp.newFolder("one").put("a" to "new", "c/d" to "new").toPath())
        assertEquals(mapOf("a" to "new", "c/d" to "new"), texts(folder))
        assertEquals(mapOf("a" to "old", "sub/b" to "old"), texts(File(tmp.root, "Rig (before)")))
        Exchange.swap(folder.toPath(), tmp.newFolder("two").toPath())
        assertEquals("an empty stick empties the folder", emptyMap<String, String>(), texts(folder))
        assertEquals(mapOf("a" to "new", "c/d" to "new"), texts(File(tmp.root, "Rig (before)")))
    }

    @Test fun `when something is in the way, everything stays as it was`() {
        val folder = tmp.newFolder("Rig").put("a" to "1", "b/c" to "2", "z" to "3")
        val fresh = tmp.newFolder("fresh").put("new" to "4")
        if (onWindows) RandomAccessFile(File(folder, "z"), "rw").use { assertThrows(IOException::class.java) { Exchange.swap(folder.toPath(), fresh.toPath()) } }
        else {
            // Linux moves files that are open. So the new ones go missing halfway instead
            assertThrows(IOException::class.java) { Exchange.swap(folder.toPath(), File(tmp.root, "not there").toPath()) }
        }
        assertEquals(mapOf("a" to "1", "b/c" to "2", "z" to "3"), texts(folder))
        Exchange.swap(folder.toPath(), fresh.toPath())
        assertEquals(mapOf("new" to "4"), texts(folder))
    }

    @Test fun `links are never followed out of the folder`() {
        if (onWindows) return // Making links needs special rights there
        val precious = tmp.newFolder("precious").put("photo" to "mine")
        val folder = tmp.newFolder("Rig").put("a" to "1")
        Files.createSymbolicLink(File(folder, "link").toPath(), precious.toPath())
        assertEquals(FolderContents(1, 1), Exchange.contents(folder.toPath()))
        // Twice, so that the folder with the link in it gets deleted
        repeat(3) { Exchange.swap(folder.toPath(), tmp.newFolder("fresh$it").put("b" to "$it").toPath()) }
        assertEquals(mapOf("photo" to "mine"), texts(precious))
        Files.createSymbolicLink(File(precious, "round").toPath(), precious.toPath())
        Exchange.copy(precious.toPath(), folder.toPath())
        assertEquals("mine", File(folder, "precious/photo").readText())
        assertEquals(false, File(folder, "precious/round").exists())
    }

    @Test fun `the stamp notices every kind of change`() {
        val d = tmp.newFolder("Rig").put("a" to "1", "b/c" to "2")
        val seen = hashSetOf(Exchange.stamp(d.toPath()))
        assertEquals("nothing changed", seen.single(), Exchange.stamp(d.toPath()))
        fun changed(what: String, change: () -> Unit) { change(); assertTrue(what, seen.add(Exchange.stamp(d.toPath()))) }
        changed("longer") { d.put("a" to "12") }
        changed("same length, other time") { File(d, "a").setLastModified(1_000_000_000_000) }
        changed("new") { d.put("n" to "") }
        changed("renamed") { File(d, "n").renameTo(File(d, "m")) }
        changed("an empty folder") { File(d, "e").mkdir() }
        changed("deleted") { File(d, "b/c").delete() }
        assertNotEquals("", Exchange.stamp(File(tmp.root, "not there").toPath()))
    }

    @Test fun `adding files`() {
        val d = tmp.newFolder("Rig").put("a" to "1", "dir/x" to "1")
        val from = tmp.newFolder("from").put("a" to "2", "dir/y" to "2")
        assertEquals(listOf("a", "dir"), Exchange.taken(d.toPath(), listOf(File(from, "a"), File(from, "dir"), File(from, "zz"))))
        Exchange.copy(File(from, "a").toPath(), d.toPath())
        Exchange.copy(File(from, "dir").toPath(), d.toPath())
        assertEquals(mapOf("a" to "2", "dir/x" to "1", "dir/y" to "2"), texts(d))
        Exchange.copy(File(d, "a").toPath(), d.toPath())
        assertEquals("dropped on itself", "2", File(d, "a").readText())
        assertThrows("its own parent", IOException::class.java) { Exchange.copy(tmp.root.toPath(), d.toPath()) }
    }

    @Test fun `each device has its own folder and keeps it`() {
        val store = tmp.newFolder("store").toPath()
        val base = tmp.root.toPath().resolve("base")
        val a = Device("1", "Rig", "a"); val b = Device("2", "rig", "b")
        val s = ExchangeStore(store, base)
        s.save("1", s.of(a).copy(stamp = "x", changed = 12.5))
        assertEquals(base.resolve("Rig").toString(), s.of(a).folder)
        assertEquals("Windows takes both for the same", base.resolve("rig (2)").toString(), s.of(b).folder)
        assertEquals("..", 0, base.relativize(java.nio.file.Path.of(s.of(Device("3", "../../x", "c")).folder)).count { it.toString() == ".." })
        val again = ExchangeStore(store, base).of(a.copy(name = "Renamed"))
        assertEquals(ExchangeNote(base.resolve("Rig").toString(), "x", 12.5), again)
    }

    // ---- The way back -------------------------------------------------------------------------------------------

    @Test fun `packed for the way or not, the image is the same`() = runBlocking {
        val image = ByteArray(3_000_000) { if (it < 100_000) (it * 31 % 251).toByte() else 0 }
        val packed = ByteArrayOutputStream().also { o -> ZstdOutputStream(o).use { it.write(image) } }.toByteArray()
        assertTrue("${packed.size}", packed.size < 150_000)
        MockWebServer().use { server ->
            server.start()
            val client = KvmClient(parseDeviceUrl(server.url("/").toString())!!)
            // An old PiKVM doesn't know the wish and sends it plain. The last one is shorter than any header
            for ((sent, want) in listOf(packed to image, image to image, ByteArray(2) to ByteArray(2))) {
                server.enqueue(MockResponse.Builder().body(Buffer().write(sent)).build())
                val out = ByteArrayOutputStream()
                client.downloadImage("x.img", out, ::ZstdInputStream) { _, _ -> }
                assertArrayEquals(want, out.toByteArray())
                assertTrue("compress=zstd" in server.takeRequest().target)
            }
        }
    }
}
