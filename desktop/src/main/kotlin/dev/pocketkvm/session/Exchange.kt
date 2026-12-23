package dev.pocketkvm.session

import dev.pocketkvm.core.MsdImage
import dev.pocketkvm.core.MsdState
import dev.pocketkvm.data.ExchangeNote
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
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

/** [obstacle] says why nothing can be done at the moment. */
data class ExchangeState(val turn: Turn = Turn.HERE, val image: MsdImage? = null, val obstacle: String? = null, val folder: String = "")

/** Files in the exchange folder. Links don't count, because they aren't copied either. */
data class FolderContents(val files: Int = 0, val bytes: Long = 0)

/**
 * A folder here and a stick there that hold the same files, in turns. Two computers must never have such a stick at once,
 * so whose turn it is comes from PiKVM and not from what this app did last: the drive can be changed in other places too.
 */
object Exchange {
    const val NAME = "Pocket KVM exchange.img"

    fun state(msd: MsdState?, note: ExchangeNote): ExchangeState {
        val d = msd?.drive
        val image = msd?.storage?.images?.get(NAME) ?: d?.image?.takeIf { it.inStorage && it.name == NAME }
        val there = d?.connected == true && d.image?.name == NAME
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
        return ExchangeState(turn, image, obstacle, note.folder)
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
    @OptIn(ExperimentalPathApi::class)
    fun swap(folder: Path, fresh: Path) {
        val old = before(folder)
        Files.createDirectories(folder)
        // Whoever puts a link here doesn't mean to have its target emptied
        if (Files.exists(old, LinkOption.NOFOLLOW_LINKS)) try { old.deleteRecursively() } catch (_: IOException) { throw IOException("a file in \"${old.name}\" is open in another program") }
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

    /** Copies a file or folder into [folder]. What is there with the same name is replaced. */
    fun copy(from: Path, folder: Path) {
        if (from.toAbsolutePath().normalize().startsWith(folder.toAbsolutePath().normalize())) return
        if (folder.toAbsolutePath().normalize().startsWith(from.toAbsolutePath().normalize())) throw IOException("${from.name} contains the exchange folder itself")
        val top = folder.resolve(from.name)
        if (Files.isRegularFile(from)) { Files.copy(from, top, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES); return }
        Files.createDirectories(top)
        walk(from) { p, a ->
            val to = top.resolve(from.relativize(p).toString())
            if (a.isDirectory) Files.createDirectories(to) else Files.copy(p, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
        }
    }

    /** The names in [files] that [folder] already has. */
    fun taken(folder: Path, files: List<File>): List<String> = files.map { it.name }.filter { Files.exists(folder.resolve(it), LinkOption.NOFOLLOW_LINKS) }
}
