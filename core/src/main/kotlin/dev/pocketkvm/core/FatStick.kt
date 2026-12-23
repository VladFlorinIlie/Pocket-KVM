package dev.pocketkvm.core

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.BitSet

/**
 * Reads the image of a USB stick that another computer has written to. Its format is the one [FatImage] makes.
 *
 * Nothing in it is trusted. It may be damaged, because it was pulled out in the middle of something, or made to do harm. So
 * no name leads out of the target folder, nothing is read twice, and nothing goes round in circles.
 */
class FatStick(image: File, private val zone: ZoneId = ZoneId.systemDefault()) : Closeable {
    /** [damaged] are the names of files that couldn't be read whole. They were left out. */
    data class Copied(val files: Int, val bytes: Long, val damaged: List<String>)

    private val f = RandomAccessFile(image, "r")
    private val sector: Int
    private val cluster: Int
    private val data: Long
    private val root: Int
    private val table: IntArray
    private val taken: BitSet

    /** False when the other computer wasn't done writing. */
    val ejected: Boolean

    init {
        try {
            val start = partition()
            val b = at(start, 512)
            sector = b.getShort(11).toInt() and 0xFFFF
            val perCluster = b.get(13).toInt() and 0xFF
            val reserved = b.getShort(14).toInt() and 0xFFFF
            val fats = b.get(16).toInt() and 0xFF
            val fatSectors = b.getInt(36).toLong() and 0xFFFFFFFFL
            val sectors = b.getInt(32).toLong() and 0xFFFFFFFFL
            // The two shorts are used only by the older kinds of FAT
            if (sector !in setOf(512, 1024, 2048, 4096) || Integer.bitCount(perCluster) != 1 || reserved == 0 || fats !in 1..4 || fatSectors == 0L ||
                b.getShort(17).toInt() != 0 || b.getShort(22).toInt() != 0 || b.getShort(510) != 0xAA55.toShort()
            ) throw unknown()
            cluster = perCluster * sector
            val fat = start + reserved * sector.toLong()
            data = fat + fats * fatSectors * sector
            val end = minOf(f.length(), start + sectors * sector)
            val clusters = minOf((end - data) / cluster, fatSectors * sector / 4 - 2)
            if (clusters < 1 || clusters > MOST) throw unknown()
            table = IntArray(clusters.toInt() + 2)
            val raw = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
            f.seek(fat)
            var i = 0
            while (i < table.size) {
                val n = minOf(raw.capacity() / 4, table.size - i)
                f.readFully(raw.array(), 0, n * 4)
                for (k in 0 until n) table[i++] = raw.getInt(k * 4) and 0x0FFFFFFF
            }
            taken = BitSet(table.size)
            root = b.getInt(44)
            // Windows marks a stick in use in the table, Linux in the first sector
            ejected = table[1] and 0x08000000 != 0 && b.get(65).toInt() and 1 == 0
        } catch (e: java.io.EOFException) {
            f.close()
            throw unknown()
        } catch (e: IOException) {
            f.close()
            throw e
        }
    }

    override fun close() = f.close()

    /** Copies everything into [target], which has to be empty. [check] runs before each file and may throw. */
    fun copyTo(target: File, check: (done: Long) -> Unit = {}): Copied {
        var files = 0
        var entries = 0
        var bytes = 0L
        val damaged = ArrayList<String>()
        val buffer = ByteArray(cluster)

        fun folder(first: Int, into: File, path: String, depth: Int) {
            val names = HashSet<String>()
            val list = try { list(first) } catch (_: IOException) { damaged += path.ifEmpty { "The stick's own list of files" }; return }
            for (e in list) {
                if (depth == 0 && (e.name.lowercase() in SYSTEM || e.name.startsWith(".Trash"))) continue
                if (++entries > MOST_FILES) throw IOException("There are too many files on the stick")
                val name = FatImage.unique(FatImage.allowed(e.name), names)
                val shown = if (path.isEmpty()) name else "$path/$name"
                val to = File(into, name)
                check(bytes)
                if (e.folder) {
                    if (depth >= 60 || !to.mkdir()) { damaged += shown; continue }
                    folder(e.first, to, shown, depth + 1)
                } else try {
                    val chain = chain(e.first, (e.size + cluster - 1) / cluster)
                    var left = e.size
                    Files.newOutputStream(to.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).buffered(1 shl 16).use { out ->
                        for (c in chain) {
                            f.seek(place(c))
                            val n = minOf(left, cluster.toLong()).toInt()
                            f.readFully(buffer, 0, n)
                            out.write(buffer, 0, n)
                            left -= n
                        }
                    }
                    files++
                    bytes += e.size
                } catch (_: Damaged) {
                    damaged += shown
                }
                e.changed?.let { t -> runCatching { Files.setLastModifiedTime(to.toPath(), FileTime.from(t.atZone(zone).toInstant())) } }
            }
        }
        folder(root, target, "", 0)
        return Copied(files, bytes, damaged)
    }

    private class Damaged : IOException("Damaged")
    private class Entry(val name: String, val folder: Boolean, val first: Int, val size: Long, val changed: LocalDateTime?)

    private fun at(pos: Long, n: Int): ByteBuffer = ByteArray(n).let { f.seek(pos); f.readFully(it); ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
    private fun place(c: Int) = data + (c - 2L) * cluster
    private fun unknown() = IOException("The stick has another format now. Only FAT32, the one it came with, can be read here")

    /** Where the file system starts: in the first FAT32 partition, or right away when there are none. */
    private fun partition(): Long {
        val b = at(0, 512)
        if (b.getShort(510) != 0xAA55.toShort()) throw unknown()
        for (i in 0..3) {
            val p = 446 + i * 16
            if (b.get(p + 4).toInt() in setOf(0x0B, 0x0C)) return (b.getInt(p + 8).toLong() and 0xFFFFFFFFL) * 512
        }
        if (b.get(0).toInt() and 0xFF in setOf(0xEB, 0xE9) && String(b.array(), 82, 5, Charsets.ISO_8859_1) == "FAT32") return 0
        throw unknown()
    }

    /** The clusters of a file or folder. Each belongs to one of them only. With [need] there have to be at least that many. */
    private fun chain(first: Int, need: Long? = null): IntArray {
        if (need == 0L) return IntArray(0)
        if (need != null && need > table.size) throw Damaged()
        var out = IntArray(16)
        var n = 0
        var c = first
        while (need == null || n < need) {
            if (c < 2 || c >= table.size || taken.get(c)) {
                if (need == null && n > 0 && c >= END) break
                throw Damaged()
            }
            taken.set(c)
            if (n == out.size) out = out.copyOf(n * 2)
            out[n++] = c
            c = table[c]
        }
        return out.copyOf(n)
    }

    private fun list(first: Int): List<Entry> {
        val out = ArrayList<Entry>()
        val long = arrayOfNulls<String>(21)
        var parts = 0
        var check = -1
        for (c in chain(first)) {
            val t = at(place(c), cluster)
            for (p in 0 until cluster step 32) {
                val b0 = t.get(p).toInt() and 0xFF
                if (b0 == 0) return out
                val kind = t.get(p + 11).toInt() and 0x3F
                if (b0 == 0xE5) { parts = 0; continue }
                if (kind == 0x0F) {
                    // Parts of a long name, the last one first
                    val i = b0 and 0x3F
                    val sum = t.get(p + 13).toInt() and 0xFF
                    if (b0 and 0x40 != 0) { parts = i; check = sum; long.fill(null) }
                    if (i !in 1..20 || sum != check || parts == 0) { parts = 0; continue }
                    long[i] = String(CharArray(13) { k -> t.getChar(p + PLACES[k]) })
                    continue
                }
                val short = t.array().copyOfRange(p, p + 11)
                val whole = parts > 0 && (1..parts).all { long[it] != null } && check == FatImage.checksum(short)
                val name = if (whole) (1..parts).joinToString("") { long[it]!! }.substringBefore('\u0000') else short(short, t.get(p + 12).toInt())
                parts = 0
                if (kind and 0x08 != 0 || short[0] == '.'.code.toByte()) continue
                val start = (t.getShort(p + 20).toInt() and 0x0FFF shl 16) or (t.getShort(p + 26).toInt() and 0xFFFF)
                out += Entry(name, kind and 0x10 != 0, start, t.getInt(p + 28).toLong() and 0xFFFFFFFFL, time(t.getShort(p + 24).toInt(), t.getShort(p + 22).toInt()))
            }
        }
        return out
    }

    /** Names in 8 + 3 capitals. Two bits in [case] tell which part was written small. */
    private fun short(b: ByteArray, case: Int): String {
        if (b[0].toInt() == 0x05) b[0] = 0xE5.toByte()
        val name = String(b, 0, 8, Charsets.ISO_8859_1).trimEnd().let { if (case and 0x08 != 0) it.lowercase() else it }
        val end = String(b, 8, 3, Charsets.ISO_8859_1).trimEnd().let { if (case and 0x10 != 0) it.lowercase() else it }
        return if (end.isEmpty()) name else "$name.$end"
    }

    private fun time(day: Int, time: Int): LocalDateTime? = runCatching {
        LocalDateTime.of(1980 + (day shr 9 and 0x7F), day shr 5 and 0x0F, day and 0x1F, time shr 11 and 0x1F, time shr 5 and 0x3F, (time and 0x1F) * 2)
    }.getOrNull()

    private companion object {
        const val END = 0x0FFFFFF8
        /** Enough for 128 GB in the usual size. */
        const val MOST = 32L shl 20
        const val MOST_FILES = 200_000
        /** Where the 13 characters of a long name's part are. */
        val PLACES = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
        /** What systems put on every stick for themselves. */
        val SYSTEM = setOf("system volume information", "\$recycle.bin", "recycler", ".spotlight-v100", ".fseventsd", ".temporaryitems", ".documentrevisions-v100")
    }
}
