package dev.pocketkvm.session

import dev.pocketkvm.core.MsdImage
import dev.pocketkvm.core.MsdState
import dev.pocketkvm.data.ExchangeNote
import dev.pocketkvm.data.onWindows
import dev.pocketkvm.ui.size as fileSize
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.DosFileAttributeView
import java.security.MessageDigest
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.name
import kotlin.math.abs

/** Who may change the files right now. */
enum class Turn {
    HERE, THERE,
    /** The other computer had the stick, but its files haven't been taken back. */
    WAITING,
}

/**
 * [obstacle] says why nothing can be done at the moment. [inMemory] is where the next stick goes, null when PiKVM's card is the
 * only place. [lost] is set when a stick vanished together with files that hadn't been taken back.
 */
data class ExchangeState(
    val turn: Turn = Turn.HERE, val image: MsdImage? = null, val obstacle: String? = null, val folder: String = "",
    val inMemory: Boolean? = null, val lost: Boolean = false,
)

/** Files in the exchange folder. Links don't count, because they aren't copied either. */
data class FolderContents(val files: Int = 0, val bytes: Long = 0)

/**
 * A folder here and a stick there that hold the same files, in turns. Two computers must never have such a stick at once,
 * so whose turn it is comes from PiKVM and not from what this app did last: the drive can be changed in other places too.
 */
object Exchange {
    const val NAME = "Pocket KVM exchange.img"
    /** The storage that the guide has people make in PiKVM's memory. */
    const val MEMORY = "memory"
    private val places = listOf(NAME, "$MEMORY/$NAME")

    fun isStick(image: MsdImage?): Boolean = image != null && image.inStorage && image.name in places

    /**
     * All of them. There is more than one only when deleting the old one didn't work. PiKVM's list comes first: what it says about
     * the chosen image can be older, such as when it was changed last.
     */
    fun sticks(msd: MsdState?): List<MsdImage> =
        (msd?.storage?.images?.values.orEmpty() + listOfNotNull(msd?.drive?.image)).filter(::isStick).distinctBy { it.name }

    /** The storage for the next stick. */
    fun place(msd: MsdState?, note: ExchangeNote): String = if (note.memory && msd?.storage?.parts?.get(MEMORY)?.writable == true) MEMORY else ""

    /** Why a stick of [size] can't go to [place], or null. The old ones there make room for it. */
    fun tooBig(msd: MsdState?, place: String, size: Long): String? {
        val part = msd?.storage?.parts?.get(place) ?: return null
        val room = part.free + sticks(msd).filter { it.name.substringBeforeLast('/', "") == place }.sumOf { it.size }
        return when {
            size <= room -> null
            place == MEMORY -> "the stick needs ${fileSize(size)}, but PiKVM's memory has a place of ${fileSize(room)} for it. Keep it on the SD card, or pick a smaller size in App settings"
            else -> "the stick needs ${fileSize(size)}, which is more than PiKVM has free"
        }
    }

    fun state(msd: MsdState?, note: ExchangeNote): ExchangeState {
        val d = msd?.drive
        val there = d?.connected == true && isStick(d.image)
        val place = place(msd, note)
        val sticks = sticks(msd)
        val image = if (there) d.image else sticks.firstOrNull { it.name.substringBeforeLast('/', "") == place } ?: sticks.firstOrNull()
        val turn = when {
            there -> Turn.THERE
            // Half an upload is nothing worth keeping
            image == null || !image.complete -> Turn.HERE
            note.changed == null || abs(note.changed - image.modTs) > 0.01 -> Turn.WAITING
            else -> Turn.HERE
        }
        val obstacle = when {
            msd == null || !msd.online -> "The virtual drive is stopped or offline."
            d?.connected == true && !there -> "\"${d.image?.name ?: "Another image"}\" is plugged in as the virtual drive. Unplug it there first."
            else -> null
        }
        return ExchangeState(
            turn, image, obstacle, note.folder,
            inMemory = if (msd?.storage?.parts?.get(MEMORY)?.writable == true) place == MEMORY else null,
            lost = msd?.online == true && image == null && note.wasInMemory && note.stamp != null && note.changed == null,
        )
    }

    private inline fun walk(folder: Path, crossinline each: (Path, BasicFileAttributes) -> Unit) {
        if (!Files.isDirectory(folder)) return
        Files.walkFileTree(folder, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, a: BasicFileAttributes) = FileVisitResult.CONTINUE.also { if (dir != folder) each(dir, a) }
            override fun visitFile(file: Path, a: BasicFileAttributes) = FileVisitResult.CONTINUE.also { if (a.isRegularFile) each(file, a) }
            override fun visitFileFailed(file: Path, e: IOException) = FileVisitResult.CONTINUE
        })
    }

    fun contents(folder: Path): FolderContents {
        var files = 0
        var bytes = 0L
        walk(folder) { _, a -> if (a.isRegularFile) { files++; bytes += a.size() } }
        return FolderContents(files, bytes)
    }

    /** Changes when a file does. */
    fun stamp(folder: Path): String {
        val all = ArrayList<String>()
        walk(folder) { p, a -> all += "${folder.relativize(p)}\u0000${if (a.isDirectory) "" else "${a.size()} ${a.lastModifiedTime().toMillis()}"}" }
        val d = MessageDigest.getInstance("SHA-256")
        all.sorted().forEach { d.update(it.toByteArray()); d.update(10) }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    /** Where the files from before the last taking back are. */
    fun before(folder: Path): Path = folder.resolveSibling("${folder.name} (before)")

    /**
     * Puts what is in [fresh] into [folder]. What was there moves to [before]. The folder itself stays, since it may be open in a window.
     * All or nothing: a file that is in use elsewhere stops it, and then everything goes back to its place.
     */
    fun swap(folder: Path, fresh: Path) {
        val old = before(folder)
        Files.createDirectories(folder)
        // Whoever puts a link here doesn't mean to have its target emptied
        if (Files.exists(old, LinkOption.NOFOLLOW_LINKS)) try { remove(old) } catch (_: IOException) { throw IOException("a file in \"${old.name}\" is open in another program") }
        Files.createDirectories(old)
        val moved = ArrayList<Pair<Path, Path>>()
        fun move(from: Path, to: Path) { Files.move(from, to); moved += from to to }
        try {
            inside(folder).forEach { move(it, old.resolve(it.name)) }
            inside(fresh).forEach { move(it, folder.resolve(it.name)) }
        } catch (e: IOException) {
            moved.asReversed().forEach { (from, to) -> runCatching { Files.move(to, from) } }
            throw IOException("a file in the folder is open in another program. Close it and try again", e)
        }
    }

    private fun inside(p: Path): List<Path> = Files.newDirectoryStream(p).use { it.toList() }

    /** Windows doesn't let anybody replace or delete a read-only file, and everything from a CD is one. */
    private fun unlock(p: Path) { runCatching { Files.getFileAttributeView(p, DosFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)?.setReadOnly(false) } }

    @OptIn(ExperimentalPathApi::class)
    private fun remove(p: Path) {
        if (onWindows) { unlock(p); walk(p) { f, _ -> unlock(f) } }
        p.deleteRecursively()
    }

    private fun put(from: Path, to: Path) {
        if (Files.isDirectory(to, LinkOption.NOFOLLOW_LINKS)) remove(to) else if (onWindows) unlock(to)
        Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
        if (onWindows) unlock(to)
    }

    private fun putFolder(to: Path) {
        if (Files.exists(to, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(to)) remove(to)
        Files.createDirectories(to)
    }

    /** Copies a file or folder into [folder]. What is there with the same name is replaced. Someone who picks a link means what it leads to. */
    fun copy(picked: Path, folder: Path) {
        val from = if (Files.isSymbolicLink(picked)) picked.toRealPath() else picked
        if (from.toAbsolutePath().normalize().startsWith(folder.toAbsolutePath().normalize())) return
        if (folder.toAbsolutePath().normalize().startsWith(from.toAbsolutePath().normalize())) throw IOException("${from.name} contains the exchange folder itself")
        val top = folder.resolve(picked.name)
        if (Files.isRegularFile(from)) { put(from, top); return }
        putFolder(top)
        walk(from) { p, a ->
            val to = top.resolve(from.relativize(p).toString())
            if (a.isDirectory) putFolder(to) else put(p, to)
        }
    }

    /** The names in [files] that [folder] already has. */
    fun taken(folder: Path, files: List<File>): List<String> = files.map { it.name }.filter { Files.exists(folder.resolve(it), LinkOption.NOFOLLOW_LINKS) }
}
