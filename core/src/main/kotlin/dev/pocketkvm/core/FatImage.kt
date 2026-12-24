package dev.pocketkvm.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A USB stick with copies of [sources] on it, as an image: one FAT32 partition, which every system can read.
 *
 * Nothing is written to this computer. The layout is worked out first, and [open] then makes up the bytes as they are
 * read, so gigabytes can go straight to PiKVM. That works because every file lies in one piece, one after the other.
 * Links are left out, because they could lead anywhere, or round in circles.
 *
 * With [room] the stick gets as big as that, or bigger if the files need it. It may be empty then.
 */
class FatImage(
    sources: List<File>, private val now: Instant = Instant.now(), private val zone: ZoneId = ZoneId.systemDefault(),
    private val room: Long = 0,
) {
    /** A file or folder. [name] is valid and unique in its folder. */
    private class Node(val name: String, val short: ByteArray, val file: File, val children: List<Node>?, val bytes: Long, val changed: Instant) {
        var cluster = 0
        val entries: Int get() = if (isPlain) 1 else 1 + (name.length + 12) / 13
        /** Needs no long name beside the short one. */
        val isPlain: Boolean get() = name == plainName(short)
    }

    private val top = nodes(sources, 0)
    private val folders = ArrayList<Node>().also { all -> fun add(l: List<Node>) { l.filter { it.children != null }.forEach { all += it; add(it.children!!) } }; add(top) }
    private val plain = ArrayList<Node>().also { all -> fun add(l: List<Node>) { l.forEach { if (it.children == null) all += it else add(it.children) } }; add(top) }

    val fileCount: Int get() = plain.size
    /** What the other computer calls the stick. */
    private val name = "USB DRIVE".padEnd(11)
    /** What the files take up by themselves. */
    val contentBytes: Long = plain.sumOf { it.bytes }

    private val sectorsPerCluster: Int
    private val clusters: Int
    private val fatSectors: Int
    /** Where each folder and file lies: first cluster and how many, in order, from cluster 2 on without gaps. */
    private val pieces: List<IntArray>

    init {
        if (room == 0L && plain.isEmpty() && folders.isEmpty()) throw IOException("There is nothing to copy")
        var perCluster = 0
        var count = 0L
        for ((sectors, limit) in SIZES) {
            val size = sectors * SECTOR.toLong()
            fun need(bytes: Long) = (bytes + size - 1) / size
            // Some room to spare, should somebody make the stick writable
            val used = need(tableBytes(top, true)) + folders.sumOf { need(tableBytes(it.children!!, false)) } + plain.sumOf { need(it.bytes) }
            perCluster = sectors
            // Each cluster also takes up four bytes in both tables
            val wanted = (room / SECTOR - START - RESERVED - 4) * SECTOR / (size + 8)
            count = maxOf(used + need(8L shl 20), FEWEST_CLUSTERS, wanted)
            if (count * size <= limit) break
        }
        // The partition table counts sectors in 32 bits
        if (count > MOST_CLUSTERS || count * perCluster > 0xF0000000L) throw IOException("That is too much for one USB stick")
        sectorsPerCluster = perCluster
        clusters = count.toInt()
        fatSectors = (((clusters + 2L) * 4 + SECTOR - 1) / SECTOR).toInt()

        val size = sectorsPerCluster * SECTOR.toLong()
        val list = ArrayList<IntArray>()
        var next = 2
        fun place(bytes: Long): Int {
            val n = ((bytes + size - 1) / size).toInt()
            if (n == 0) return 0 // Empty files own nothing
            list += intArrayOf(next, n)
            return next.also { next += n }
        }
        place(tableBytes(top, true))
        folders.forEach { it.cluster = place(tableBytes(it.children!!, false)) }
        plain.forEach { it.cluster = place(it.bytes) }
        pieces = list
    }

    private val partitionSectors: Long = RESERVED + 2L * fatSectors + clusters.toLong() * sectorsPerCluster
    val size: Long = (START + partitionSectors) * SECTOR

    // ---- The image, piece by piece ------------------------------------------------------------------------------

    fun open(): InputStream {
        val clusterBytes = sectorsPerCluster * SECTOR.toLong()
        val used = pieces.sumOf { it[1].toLong() }
        val parts = sequence {
            yield(ByteArrayInputStream(head()))
            repeat(2) { yield(Table()) }
            yield(padded(table(top, null, 0), clusterBytes))
            suspend fun SequenceScope<InputStream>.tables(l: List<Node>, parent: Int) {
                for (f in l.filter { it.children != null }) { yield(padded(table(f.children!!, f, parent), clusterBytes)); tables(f.children, f.cluster) }
            }
            tables(top, 0)
            for (f in plain) if (f.bytes > 0) {
                yield(Content(f.file, f.bytes))
                yield(Zeros((clusterBytes - f.bytes % clusterBytes) % clusterBytes))
            }
            yield(Zeros((clusters - used) * clusterBytes))
        }.iterator()
        return Chain(parts)
    }

    private fun padded(b: ByteArray, unit: Long): InputStream = Chain(listOf(ByteArrayInputStream(b), Zeros((unit - b.size % unit) % unit)).iterator())

    /** One after the other. Java's own class for this opens everything that is left when it gets closed early. */
    private class Chain(private val parts: Iterator<InputStream>) : InputStream() {
        private var now: InputStream? = null
        private var closed = false
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (!closed) {
                val p = now ?: (if (parts.hasNext()) parts.next() else return -1).also { now = it }
                val n = p.read(b, off, len)
                if (n > 0) return n
                p.close()
                now = null
            }
            throw IOException("Closed")
        }
        override fun close() { closed = true; now?.close(); now = null }
    }

    /** Everything before the first allocation table: the partition table, and the partition's own first sectors. */
    private fun head(): ByteArray {
        val b = ByteBuffer.allocate((START + RESERVED) * SECTOR).order(ByteOrder.LITTLE_ENDIAN)
        val serial = (now.toEpochMilli() / 10).toInt()
        // Partition table: one entry, not bootable
        b.putInt(440, serial)
        b.position(446)
        b.put(byteArrayOf(0, -2, -1, -1, 0x0C, -2, -1, -1)) // Positions as heads and cylinders are long past; this says "look at the numbers"
        b.putInt(START).putInt(partitionSectors.toInt())
        b.putShort(510, 0xAA55.toShort())

        val boot = ByteBuffer.allocate(SECTOR).order(ByteOrder.LITTLE_ENDIAN)
        boot.put(byteArrayOf(0xEB.toByte(), 0x58, 0x90.toByte())).put("MSWIN4.1".toByteArray())
        boot.putShort(SECTOR.toShort()).put(sectorsPerCluster.toByte()).putShort(RESERVED.toShort()).put(2)
        boot.putShort(0).putShort(0).put(0xF8.toByte()).putShort(0).putShort(63).putShort(255).putInt(START).putInt(partitionSectors.toInt())
        boot.putInt(fatSectors).putShort(0).putShort(0).putInt(2).putShort(INFO.toShort()).putShort(BACKUP.toShort())
        boot.position(64)
        boot.put(0x80.toByte()).put(0).put(0x29).putInt(serial).put(name.toByteArray()).put("FAT32   ".toByteArray())
        boot.put(byteArrayOf(0xF4.toByte(), 0xEB.toByte(), 0xFD.toByte())) // Halts, should somebody start from it
        boot.putShort(510, 0xAA55.toShort())

        val used = pieces.sumOf { it[1] }
        val info = ByteBuffer.allocate(SECTOR).order(ByteOrder.LITTLE_ENDIAN)
        info.putInt(0, 0x41615252).putInt(484, 0x61417272).putInt(488, clusters - used).putInt(492, 2 + used).putInt(508, 0xAA550000.toInt())
        for (at in listOf(0, BACKUP)) {
            b.position((START + at) * SECTOR)
            b.put(boot.array()).put(info.array())
            b.position((START + at + 2) * SECTOR)
            b.putInt(b.position() + 508, 0xAA550000.toInt())
        }
        return b.array()
    }

    /** The allocation table: each cluster names the next one of its file. */
    private inner class Table : InputStream() {
        private val total = fatSectors * SECTOR.toLong()
        private var at = 0L
        private var piece = 0

        private fun entry(i: Int): Int {
            if (i == 0) return 0x0FFFFFF8
            if (i == 1) return -1 ushr 4
            while (piece < pieces.size && i >= pieces[piece][0] + pieces[piece][1]) piece++
            val p = pieces.getOrNull(piece) ?: return 0
            return if (i == p[0] + p[1] - 1) 0x0FFFFFFF else i + 1
        }

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= total) return -1
            val n = minOf(len.toLong(), total - at).toInt()
            for (k in 0 until n) {
                val i = ((at + k) / 4).toInt()
                if (k == 0 || (at + k) % 4 == 0L) now = entry(i)
                b[off + k] = (now ushr (((at + k) % 4) * 8).toInt()).toByte()
            }
            at += n
            return n
        }
        private var now = 0
    }

    private class Zeros(private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else { left--; 0 }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = minOf(len.toLong(), left).toInt()
            b.fill(0, off, off + n)
            left -= n
            return n
        }
    }

    /** Exactly as many bytes as planned. A file that got shorter meanwhile would shift everything after it. */
    private class Content(private val file: File, private var left: Long) : InputStream() {
        private val input = try { file.inputStream() } catch (_: IOException) { throw IOException("${file.name} can't be read") }
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw IOException("${file.name} changed while it was copied")
            left -= n
            return n
        }
        override fun close() = input.close()
    }

    // ---- Folders ------------------------------------------------------------------------------------------------

    private fun tableBytes(l: List<Node>, isTop: Boolean): Long = ((if (isTop) 1 else 2) + l.sumOf { it.entries }) * 32L

    private fun table(l: List<Node>, self: Node?, parent: Int): ByteArray {
        val out = ByteArrayOutputStream()
        if (self == null) out.write(entry(name.toByteArray(), 0x08, 0, 0, now)) else {
            out.write(entry(".          ".toByteArray(), 0x10, self.cluster, 0, self.changed))
            out.write(entry("..         ".toByteArray(), 0x10, parent, 0, self.changed))
        }
        for (n in l) {
            if (!n.isPlain) longName(n).forEach(out::write)
            out.write(entry(n.short, if (n.children != null) 0x10 else 0x20, n.cluster, n.bytes, n.changed))
        }
        return out.toByteArray()
    }

    private fun entry(short: ByteArray, kind: Int, cluster: Int, bytes: Long, changed: Instant): ByteArray {
        val t = changed.atZone(zone).let { if (it.year < 1980) FIRST_DAY else if (it.year > 2107) it.withYear(2107) else it }
        val time = ((t.hour shl 11) or (t.minute shl 5) or (t.second / 2)).toShort()
        val day = (((t.year - 1980) shl 9) or (t.monthValue shl 5) or t.dayOfMonth).toShort()
        return ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).put(short).put(kind.toByte()).put(0).put(0).putShort(time).putShort(day).putShort(day)
            .putShort((cluster ushr 16).toShort()).putShort(time).putShort(day).putShort(cluster.toShort()).putInt(bytes.toInt()).array()
    }

    /** Long names are spread over extra entries of 13 characters, last part first. */
    private fun longName(n: Node): List<ByteArray> {
        val check = checksum(n.short)
        val parts = n.name.chunked(13)
        return parts.indices.reversed().map { i ->
            val c = CharArray(13) { k -> parts[i].getOrElse(k) { if (k == parts[i].length) '\u0000' else '\uFFFF' } }
            val b = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).put(((i + 1) or (if (i == parts.lastIndex) 0x40 else 0)).toByte())
            for (k in 0..4) b.putChar(c[k])
            b.put(0x0F).put(0).put(check.toByte())
            for (k in 5..10) b.putChar(c[k])
            b.putShort(0)
            for (k in 11..12) b.putChar(c[k])
            b.array()
        }
    }

    internal companion object {
        private const val SECTOR = 512
        /** The partition starts at 1 MB, as usual. */
        private const val START = 2048
        private const val RESERVED = 32
        private const val INFO = 1
        private const val BACKUP = 6
        /** With fewer it would count as FAT16. */
        private const val FEWEST_CLUSTERS = 65_600L
        private const val MOST_CLUSTERS = 0x0FFFFFF0L
        private const val MOST_ENTRIES = 65_536
        private const val LONGEST = 255
        /** Windows takes these for devices, whatever comes after the dot. */
        private val DEVICES = setOf("con", "prn", "aux", "nul") + (1..9).flatMap { listOf("com$it", "lpt$it") }
        /** Sectors per cluster, and up to which size. The usual ones. */
        private val SIZES = listOf(1 to (260L shl 20), 8 to (8L shl 30), 16 to (16L shl 30), 32 to (32L shl 30), 64 to Long.MAX_VALUE)
        private val FIRST_DAY: ZonedDateTime = ZonedDateTime.of(1980, 1, 1, 0, 0, 0, 0, ZoneId.of("UTC"))

        private fun nodes(files: List<File>, depth: Int): List<Node> {
            if (depth > 60) throw IOException("The folders are nested too deeply")
            val names = HashSet<String>()
            val shorts = HashSet<String>()
            val out = ArrayList<Node>()
            for (f in files.sortedBy { it.name.lowercase() }) {
                val a = runCatching { Files.readAttributes(f.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) }.getOrNull() ?: throw IOException("${f.name} can't be read")
                if (!a.isDirectory && !a.isRegularFile || a.isOther) continue
                if (a.isRegularFile && a.size() > 0xFFFFFFFFL) throw IOException("${f.name} is bigger than 4 GB, which such a stick can't hold")
                val name = unique(allowed(f.name), names)
                val inside = if (a.isDirectory) nodes(f.listFiles()?.toList() ?: throw IOException("${f.name} can't be read"), depth + 1) else null
                out += Node(name, short(name, shorts), f, inside, if (a.isDirectory) 0 else a.size(), a.lastModifiedTime().toInstant())
            }
            if (out.sumOf { it.entries } + 2 > MOST_ENTRIES) throw IOException("There are too many files in one folder")
            return out
        }

        /** Ties the parts of a long name to the short one. */
        fun checksum(short: ByteArray): Int = short.fold(0) { sum, b -> (((sum and 1) shl 7) + (sum ushr 1) + (b.toInt() and 0xFF)) and 0xFF }

        /** Other systems allow names that Windows can't open. */
        fun allowed(n: String): String =
            n.map { if (it < ' ' || it in "\"*/:<>?\\|") '_' else it }.joinToString("").take(LONGEST).trimEnd('.', ' ').trimStart(' ').ifEmpty { "_" }
                .let { if (it.substringBefore('.').trimEnd(' ').lowercase() in DEVICES) "_$it".take(LONGEST) else it }

        fun unique(n: String, taken: HashSet<String>): String {
            var name = n
            var i = 2
            // An ending longer than this isn't one
            val dot = n.lastIndexOf('.').takeIf { it > 0 && n.length - it <= 32 } ?: n.length
            while (!taken.add(name.lowercase())) { val number = " (${i++})"; name = n.take(minOf(dot, LONGEST - number.length - (n.length - dot))) + number + n.drop(dot) }
            return name
        }

        /** The name for very old systems, 8 + 3 characters, such as `LETTER~1TXT`. */
        private fun short(name: String, taken: HashSet<String>): ByteArray {
            fun clean(s: String) = s.uppercase().filter { it != ' ' && it != '.' }.map { if (it in 'A'..'Z' || it in '0'..'9' || it in "!#$%&'()-@^_`{}~") it else '_' }.joinToString("")
            val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            val base = clean(name.take(dot)).ifEmpty { "_" }
            val end = clean(name.drop(dot)).take(3)
            if (base.length <= 8 && base + (if (end.isEmpty()) "" else ".$end") == name && taken.add("$base.$end")) return (base.padEnd(8) + end.padEnd(3)).toByteArray()
            var i = 1
            while (true) {
                val tail = "~${i++}"
                val b = base.take(8 - tail.length) + tail
                if (taken.add("$b.$end")) return (b.padEnd(8) + end.padEnd(3)).toByteArray()
            }
        }

        private fun plainName(short: ByteArray): String = String(short, 0, 8).trimEnd() + String(short, 8, 3).trimEnd().let { if (it.isEmpty()) "" else ".$it" }
    }
}
