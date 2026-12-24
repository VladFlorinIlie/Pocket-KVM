package dev.pocketkvm.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.ZoneId
import java.util.zip.GZIPInputStream
import kotlin.random.Random

class FatStickTest {
    @get:Rule val folder = TemporaryFolder()
    private val zone = ZoneId.of("Europe/Bucharest")

    private fun image(i: FatImage) = File(folder.root, "stick-${System.nanoTime()}.img").also { f -> i.open().use { a -> f.outputStream().use { a.copyTo(it) } } }
    private fun empty() = File(folder.root, "out-${System.nanoTime()}").apply { mkdirs() }
    private fun tree(d: File) = d.walkTopDown().filter { it != d }.associate { it.relativeTo(d).path.replace('\\', '/') to if (it.isFile) it.readBytes() else null }
    private fun assertSame(want: Map<String, ByteArray?>, got: Map<String, ByteArray?>) {
        assertEquals(want.keys.sorted(), got.keys.sorted())
        want.forEach { (n, b) -> assertArrayEquals(n, b, got[n]) }
    }

    /** Changes an image in place. Positions are found the way the format says. */
    private class Edit(file: File) : AutoCloseable {
        val f = RandomAccessFile(file, "rw")
        fun get(pos: Long, n: Int): ByteBuffer = ByteArray(n).let { f.seek(pos); f.readFully(it); ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
        fun put(pos: Long, b: ByteArray) { f.seek(pos); f.write(b) }
        fun int(pos: Long, v: Int) = put(pos, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        val start = 1L shl 20
        private val boot = get(start, 512)
        val cluster = boot.get(13) * 512
        val fat = start + boot.getShort(14) * 512L
        val fatBytes = boot.getInt(36) * 512L
        val data = fat + 2 * fatBytes
        fun next(c: Int, to: Int) { int(fat + c * 4L, to); int(fat + fatBytes + c * 4L, to) }
        fun next(c: Int) = get(fat + c * 4L, 4).int
        /** Where the entry with this short name lies in the top folder. */
        fun entry(short: String): Long = (data until data + 64 * 32 step 32).first { String(get(it, 11).array()) == short.padEnd(11) }
        fun first(e: Long) = get(e + 26, 2).short.toInt()
        override fun close() = f.close()
    }

    @Test fun `comes back as it was`() {
        val top = folder.newFolder("in")
        val r = Random(4)
        listOf("a.txt" to 5, "nothing" to 0, "exact.bin" to 512, "deep/er/file with a long name.tar.gz" to 700_000, "UPPER.TXT" to 3, "many/x" to 9).forEach { (n, s) ->
            File(top, n).apply { parentFile.mkdirs(); writeBytes(r.nextBytes(s)); setLastModified(Instant.parse("2026-11-05T10:20:30Z").toEpochMilli()) }
        }
        repeat(400) { File(top, "many/number $it of them.jpeg").writeBytes(r.nextBytes(it)) }
        File(top, "empty folder").mkdirs()
        for (room in listOf(0L, 128L shl 20)) {
            val out = empty()
            FatStick(image(FatImage(top.listFiles()!!.toList(), zone = zone, room = room)), zone).use { s ->
                assertTrue(s.ejected)
                val c = s.copyTo(out)
                assertEquals(406, c.files)
                assertEquals(tree(top).values.sumOf { it?.size ?: 0 }.toLong(), c.bytes)
                assertEquals(emptyList<String>(), c.damaged)
            }
            assertSame(tree(top), tree(out))
            assertEquals(Instant.parse("2026-11-05T10:20:30Z").toEpochMilli(), File(out, "a.txt").lastModified())
        }
    }

    @Test fun `a stick with room is as big as asked for, and may be empty`() {
        for (mb in listOf(64L, 128L, 256L, 300L, 1024L, 4096L)) {
            val i = FatImage(emptyList(), room = mb shl 20)
            val start = i.open().use { s -> String(s.readNBytes(4 shl 20), Charsets.ISO_8859_1) }
            assertTrue("the name says nothing about where it is from", "USB DRIVE  FAT32" in start && !start.contains("kvm", ignoreCase = true) && !start.contains("exchange", ignoreCase = true))
            assertTrue("$mb MB: ${i.size}", i.size <= mb shl 20 && i.size > (mb shl 20) - 100_000)
        }
        val out = empty()
        FatStick(image(FatImage(emptyList(), room = 64L shl 20))).use { assertEquals(0, it.copyTo(out).files) }
        assertThrows(IOException::class.java) { FatImage(emptyList()) }
        val big = folder.newFile("big").apply { RandomAccessFile(this, "rw").use { it.setLength(80L shl 20) } }
        assertTrue("grows when it has to", FatImage(listOf(big), room = 64L shl 20).size > 80L shl 20)
    }

    /** Made with mkfs.vfat and mtools: written by other hands, in pieces, with deleted files between them. */
    @Test fun `a stick that other programs wrote`() {
        val img = File(folder.root, "foreign.img").also { f -> GZIPInputStream(javaClass.getResourceAsStream("/stick-by-mtools.img.gz")!!).use { a -> f.outputStream().use { a.copyTo(it) } } }
        fun content(k: Int, n: Int) = ByteArray(n) { (it * k + it / 256).toByte() }
        val want = HashMap<String, ByteArray?>()
        want["filler"] = null
        for (i in 0 until 40 step 2) want["filler/f$i.bin"] = content(i, 3000)
        want["fragmented.bin"] = content(7, 90_000)
        want["short.txt"] = content(1, 5)
        want["UPPER.TXT"] = content(2, 513)
        want["empty.dat"] = ByteArray(0)
        want["Folder with spaces"] = null
        want["Folder with spaces/Deeper"] = null
        want["Folder with spaces/Deeper/still deeper.tar.gz"] = content(5, 20_000)
        val out = empty()
        FatStick(img).use { s -> assertEquals(emptyList<String>(), s.copyTo(out).damaged) }
        val got = tree(out).toMutableMap()
        // A system without UTF-8 file names shows this one differently
        val odd = got.keys.single { it.startsWith("Ein l") }
        if (System.getProperty("sun.jnu.encoding").orEmpty().equals("UTF-8", true)) assertEquals("Ein längerer Name, 日本語 și ăâîșț – ok.txt", odd)
        assertArrayEquals(content(3, 1300), got.remove(odd))
        assertSame(want, got)
    }

    @Test fun `another computer still had it`() {
        val a = folder.newFile("a.txt").apply { writeText("hello") }
        val windows = image(FatImage(listOf(a)))
        Edit(windows).use { it.next(1, 0x07FFFFFF) }
        FatStick(windows).use { assertFalse(it.ejected) }
        val linux = image(FatImage(listOf(a)))
        Edit(linux).use { it.put(it.start + 65, byteArrayOf(1)) }
        FatStick(linux).use { assertFalse(it.ejected) }
    }

    @Test fun `no name leads out of the folder`() {
        val a = folder.newFolder("names")
        val names = listOf("AAAAAAAA", "BBBBBBBB", "CCCCCCCC", "DDDDDDDD", "EEEEEEEE", "FFFFFFFF")
        names.forEach { File(a, it).writeText(it) }
        val img = image(FatImage(a.listFiles()!!.toList()))
        Edit(img).use { e ->
            listOf("..", "../UP", "/ROOT", "..\\UP", "C:X", "NUL").zip(names).forEach { (bad, n) -> e.put(e.entry(n), bad.padEnd(11).toByteArray()) }
        }
        val out = File(empty(), "in here").apply { mkdirs() }
        FatStick(img).use { it.copyTo(out) }
        assertEquals(listOf("in here"), out.parentFile.list()!!.toList())
        // A short name that starts with a dot can only be the folder itself or the one above
        assertEquals(listOf("C_X", "_NUL", "_ROOT"), out.list()!!.sorted())
    }

    @Test fun `long names can't lead out either`() {
        val a = folder.newFolder("long")
        File(a, "0123456789abcdef.text").writeText("x")
        val img = image(FatImage(a.listFiles()!!.toList()))
        Edit(img).use { e ->
            // The last part of the name comes first; the one with its start is right before the short entry
            val p = (e.data until e.data + 640 step 32).last { e.get(it, 32).get(11).toInt() == 0x0F }
            "../../../evil".forEachIndexed { i, c -> e.put(p + intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)[i], byteArrayOf(c.code.toByte(), 0)) }
        }
        val out = File(empty(), "a/b/c/d").apply { mkdirs() }
        FatStick(img).use { it.copyTo(out) }
        assertEquals(listOf(".._.._.._evildef.text"), out.list()!!.toList())
        assertEquals(5, out.parentFile.parentFile.parentFile.parentFile.walk().count { it.isDirectory })
    }

    @Test fun `damaged files are named and left out, the others come along`() {
        val a = folder.newFolder("damaged")
        File(a, "GOOD").writeBytes(ByteArray(5000) { 1 })
        File(a, "LOOP").writeBytes(ByteArray(5000) { 2 })
        File(a, "SHORT").writeBytes(ByteArray(5000) { 3 })
        File(a, "HUGE").writeBytes(ByteArray(5000) { 4 })
        File(a, "SHARED").writeBytes(ByteArray(5000) { 5 })
        File(a, "SELF").mkdirs()
        val img = image(FatImage(a.listFiles()!!.toList()))
        Edit(img).use { e ->
            val loop = e.first(e.entry("LOOP")); e.next(loop + 1, loop)
            val short = e.first(e.entry("SHORT")); e.next(short + 1, 0x0FFFFFFF)
            e.int(e.entry("HUGE") + 28, -1)
            e.put(e.entry("SHARED") + 26, e.get(e.entry("GOOD") + 26, 2).array())
            // A folder that contains the top folder
            e.put(e.entry("SELF") + 26, byteArrayOf(2, 0))
        }
        val out = empty()
        val c = FatStick(img).use { it.copyTo(out) }
        assertEquals(listOf("HUGE", "LOOP", "SELF", "SHARED", "SHORT"), c.damaged.sorted())
        assertArrayEquals(ByteArray(5000) { 1 }, File(out, "GOOD").readBytes())
        assertEquals(1, c.files)
        assertEquals("nothing half", setOf("GOOD", "SELF"), out.list()!!.toSet())
    }

    @Test fun `other formats are refused, not guessed at`() {
        fun refused(what: String, change: (Edit) -> Unit) {
            val img = image(FatImage(emptyList(), room = 40L shl 20))
            Edit(img).use(change)
            val e = assertThrows(what, IOException::class.java) { FatStick(img).close() }
            assertTrue("$what: ${e.message}", "FAT32" in e.message!!)
        }
        refused("exFAT or NTFS") { it.put(450, byteArrayOf(7)) }
        refused("no partition table") { it.put(510, ByteArray(2)) }
        refused("wiped") { it.put(it.start, ByteArray(512)) }
        refused("odd sectors") { it.put(it.start + 11, byteArrayOf(7, 0)) }
        refused("no clusters") { it.put(it.start + 13, byteArrayOf(0)) }
        refused("cut off") { it.f.setLength(1L shl 20) }
        refused("cut off in the table") { it.f.setLength((1L shl 20) + 20_000) }
        assertThrows(IOException::class.java) { FatStick(folder.newFile("nothing")).close() }
    }

    @Test fun `without a partition table it works too`() {
        val a = folder.newFile("a.txt").apply { writeText("hello") }
        val whole = image(FatImage(listOf(a)))
        val bare = File(folder.root, "bare.img")
        whole.inputStream().use { i -> i.skipNBytes(1L shl 20); bare.outputStream().use { i.copyTo(it) } }
        val out = empty()
        FatStick(bare).use { it.copyTo(out) }
        assertEquals("hello", File(out, "a.txt").readText())
    }

    /** Whatever is in it: it ends, it stays in its folder, and at worst it says that something is damaged. */
    @Test(timeout = 240_000) fun `hundreds of sticks with random damage`() {
        val a = folder.newFolder("random")
        val r = Random(20261223)
        repeat(30) { File(a, "d${it % 5}/e${it % 3}").mkdirs(); File(a, "d${it % 5}/e${it % 3}/file number $it.txt").writeBytes(r.nextBytes(it * 97)) }
        val original = image(FatImage(a.listFiles()!!.toList()))
        val (fat, data) = Edit(original).use { it.fat to it.data }
        val used = 150 * 512
        val saved = Edit(original).use { e -> listOf(0L, e.start, fat, data).associateWith { p -> e.get(p, if (p == data) used else 1024).array() } }
        val cage = empty()
        var whole = 0
        repeat(600) { round ->
            Edit(original).use { e ->
                saved.forEach { (p, b) -> e.put(p, b) }
                repeat(1 + r.nextInt(12)) {
                    val pos = when (r.nextInt(10)) { 0 -> e.start + r.nextInt(90); 1 -> 446L + r.nextInt(16); in 2..5 -> fat + r.nextInt(800); else -> data + r.nextInt(used) }
                    e.put(pos, byteArrayOf(if (r.nextBoolean()) r.nextInt().toByte() else listOf(0, -1, 0x0F, 0x10, 0x2E, 0x2F, 0x5C)[r.nextInt(7)].toByte()))
                }
            }
            val out = File(cage, "out").apply { mkdirs() }
            try {
                val c = FatStick(original).use { it.copyTo(out) }
                if (c.damaged.isEmpty() && c.files == 30) whole++
                assertTrue("round $round: more than the stick can hold", c.bytes <= original.length())
            } catch (_: IOException) {
            }
            assertEquals("round $round", listOf("out"), cage.list()!!.toList())
            out.deleteRecursively()
        }
        assertTrue("only $whole unharmed: not much was read then", whole in 20..580)
    }
}
