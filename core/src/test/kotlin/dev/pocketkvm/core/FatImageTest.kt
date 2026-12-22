package dev.pocketkvm.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random

class FatImageTest {
    @get:Rule val folder = TemporaryFolder()
    private val zone = ZoneId.of("Europe/Bucharest")

    /** Reads an image the way another computer would, by its own numbers and not by what [FatImage] meant. */
    private class Stick(file: File) {
        private val f = RandomAccessFile(file, "r")
        private fun at(pos: Long, n: Int) = ByteArray(n).also { f.seek(pos); f.readFully(it) }.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
        private val start = at(446 + 8, 4).int.toLong() * 512
        private val boot = at(start, 512)
        private val cluster = boot.get(13) * 512
        private val fat = start + boot.getShort(14) * 512L
        private val data = fat + 2L * boot.getInt(36) * 512
        private fun next(c: Int) = at(fat + c * 4L, 4).int and 0x0FFFFFFF
        private fun chain(first: Int) = generateSequence(first.takeIf { it != 0 }) { c -> next(c).takeIf { it < 0x0FFFFFF8 } }.toList()
        private fun content(first: Int) = java.io.ByteArrayOutputStream().also { o -> chain(first).forEach { o.write(at(data + (it - 2L) * cluster, cluster).array()) } }.toByteArray()
        /** The last bytes of a file too big to read whole. */
        fun end(first: Int, size: Long, n: Int): ByteArray = at(data + (chain(first).last() - 2L) * cluster + (size - 1) % cluster + 1 - n, n).array()
        val firsts = HashMap<String, Int>()
        val clusterSize get() = cluster
        val dates = HashMap<String, Int>()

        fun files(dir: Int = boot.getInt(44), path: String = ""): Map<String, ByteArray?> {
            val out = LinkedHashMap<String, ByteArray?>()
            var long = ""
            val table = ByteBuffer.wrap(content(dir)).order(ByteOrder.LITTLE_ENDIAN)
            for (e in 0 until table.capacity() / 32) {
                val p = e * 32
                if (table.get(p).toInt() == 0) break
                val kind = table.get(p + 11).toInt()
                if (kind == 0x0F) {
                    long = ((1..9 step 2) + (14..24 step 2) + (28..30 step 2)).map { table.getChar(p + it) }.takeWhile { it != '\u0000' }.joinToString("") + long
                    continue
                }
                val short = String(table.array(), p, 8).trimEnd() + String(table.array(), p + 8, 3).trimEnd().let { if (it.isEmpty()) "" else ".$it" }
                val name = path + long.ifEmpty { short }
                long = ""
                if (kind and 8 != 0 || short == "." || short == "..") continue
                val first = (table.getShort(p + 20).toInt() shl 16) or (table.getShort(p + 26).toInt() and 0xFFFF)
                dates[name] = table.getInt(p + 22)
                firsts[name] = first
                if (kind and 0x10 != 0) { out["$name/"] = null; out += files(first, "$name/") }
                else out[name] = if (table.getInt(p + 28) > 50_000_000) null else content(first).copyOf(table.getInt(p + 28))
            }
            return out
        }
    }

    private fun write(i: FatImage) = File(folder.root, "stick-${System.nanoTime()}.img").also { f -> i.open().use { a -> f.outputStream().use { a.copyTo(it) } }; assertEquals(i.size, f.length()) }

    /** Linux's own checker, where there is one. */
    private fun approved(img: File) {
        val fsck = listOf("/usr/sbin/fsck.vfat", "/sbin/fsck.vfat").firstOrNull { File(it).exists() } ?: return
        val part = File(img.path + ".part")
        RandomAccessFile(img, "r").use { r -> r.seek(1L shl 20); part.outputStream().use { o -> val b = ByteArray(1 shl 20); while (true) { val n = r.read(b); if (n < 0) break; o.write(b, 0, n) } } }
        val p = ProcessBuilder(fsck, "-n", "-v", part.path).redirectErrorStream(true).start()
        val said = p.inputStream.readBytes().decodeToString()
        assertEquals(said, 0, p.waitFor())
        part.delete()
    }

    @Test fun `files and folders come out as they went in`() {
        val top = folder.newFolder("Things")
        val bytes = Random(1)
        val want = LinkedHashMap<String, ByteArray?>()
        fun put(path: String, size: Int) { val f = File(top, path); f.parentFile.mkdirs(); val b = bytes.nextBytes(size); f.writeBytes(b); want["Things/$path"] = b }
        put("README.TXT", 5)
        // Linux without a UTF-8 locale can't even create such a file
        val letters = File.separatorChar == '\\' || System.getProperty("sun.jnu.encoding").orEmpty().equals("UTF-8", true)
        put("a long name with spaces" + (if (letters) ", ăîșț and 日本語" else "") + ".txt", 70_000)
        put("empty", 0)
        put("exactly one.bin", 512)
        put(".hidden", 3)
        put("deep/er/and deeper/file.tar.gz", 1_500_000)
        repeat(300) { put("many/photo number $it.jpeg", it * 7) }
        File(top, "nothing in here").mkdirs()
        val image = FatImage(listOf(top), Instant.parse("2026-12-22T18:00:00Z"), zone)
        assertEquals(306, image.fileCount)
        val file = write(image)
        val got = Stick(file).files()
        assertEquals(want.keys, got.filterValues { it != null }.keys.sortedBy { want.keys.indexOf(it) }.toSet())
        want.forEach { (n, b) -> assertArrayEquals(n, b, got[n]) }
        assertTrue("Things/nothing in here/" in got)
        approved(file)
    }

    @Test fun `names that other systems can't use are changed, and stay apart`() {
        assumeTrue(File.separatorChar == '/')
        val d = folder.newFolder("odd")
        listOf("a:b", "a?b", "Same", "SAME", "dot.", "x".repeat(255)).forEach { File(d, it).writeText(it) }
        Files.createSymbolicLink(File(d, "round").toPath(), d.toPath())
        val file = write(FatImage(d.listFiles()!!.toList()))
        val got = Stick(file).files()
        assertEquals(6, got.size)
        assertEquals(6, got.keys.map { it.lowercase() }.toSet().size)
        assertEquals(setOf("a:b", "a?b", "Same", "SAME", "dot.", "x".repeat(255)), got.values.map { it!!.decodeToString() }.toSet())
        assertTrue(got.keys.none { n -> n.any { it in ":?*" } || n.endsWith(".") })
        approved(file)
    }

    @Test fun `bigger sticks use bigger clusters`() {
        val big = folder.newFile("big.bin")
        RandomAccessFile(big, "rw").use { it.setLength(300L shl 20); it.seek((300L shl 20) - 4); it.write(byteArrayOf(1, 2, 3, 4)) }
        val file = write(FatImage(listOf(big)))
        val s = Stick(file)
        assertEquals(setOf("big.bin"), s.files().keys)
        assertEquals(4096, s.clusterSize)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), s.end(s.firsts["big.bin"]!!, 300L shl 20, 4))
        approved(file)
    }

    @Test fun `stopping early leaves the other files alone`() {
        val d = folder.newFolder("many")
        repeat(50) { File(d, "file $it").writeText("x") }
        val image = FatImage(listOf(d))
        val input = image.open()
        input.readNBytes(1000)
        d.listFiles()!!.forEach { it.delete() } // Whoever opens one now fails
        input.close()
    }

    @Test fun `long names stay within the limit, however many are alike`() {
        assumeTrue(File.separatorChar == '/')
        val d = folder.newFolder("long")
        val sources = (1..120).map { n -> File(File(d, "$n").apply { mkdir() }, "n".repeat(250) + ".txt").apply { writeText("$n") } }
        val file = write(FatImage(sources))
        val got = Stick(file).files()
        assertEquals(120, got.size)
        assertEquals((1..120).map { "$it" }.toSet(), got.values.map { it!!.decodeToString() }.toSet())
        assertTrue("${got.keys.maxOf { it.length }}", got.keys.all { it.length <= 255 && it.endsWith(".txt") })
        approved(file)
    }

    @Test fun `names that Windows keeps for itself are changed`() {
        val d = folder.newFolder("reserved")
        val names = listOf("aux.c", "con", "NUL.tar.gz", "com1", "lpt9.txt", "console.log", "com10", "auxiliary")
        val made = names.mapNotNull { n -> File(d, n).takeIf { f -> runCatching { f.writeText(n) }.isSuccess && f.isFile } }
        val got = Stick(write(FatImage(made))).files().keys
        assertTrue("$got", got.none { it.substringBefore('.').lowercase() in setOf("aux", "con", "nul", "com1", "lpt9") })
        assertTrue("$got", listOf("console.log", "com10", "auxiliary").all { it in got })
    }

    @Test fun `times are local`() {
        val f = folder.newFile("a.txt").apply { writeText("x"); setLastModified(Instant.parse("2026-12-22T18:30:10Z").toEpochMilli()) }
        val s = Stick(write(FatImage(listOf(f), zone = zone))).also { it.files() }
        assertEquals(((46 shl 9 or (12 shl 5) or 22) shl 16) or (20 shl 11) or (30 shl 5) or 5, s.dates["a.txt"])
    }

    @Test fun `what can't work is said before anything is sent`() {
        assertThrows(IOException::class.java) { FatImage(emptyList()) }
        assertThrows(IOException::class.java) { FatImage(listOf(File(folder.root, "gone"))) }
        val huge = folder.newFile("huge.bin")
        RandomAccessFile(huge, "rw").use { it.setLength(5L shl 30) }
        assertTrue(assertThrows(IOException::class.java) { FatImage(listOf(huge)) }.message!!.contains("4 GB"))
        val shrinks = folder.newFile("shrinks.bin").apply { writeBytes(ByteArray(5000)) }
        val image = FatImage(listOf(shrinks))
        shrinks.writeBytes(ByteArray(10))
        assertThrows(IOException::class.java) { image.open().use { it.readAllBytes() } }
    }
}
