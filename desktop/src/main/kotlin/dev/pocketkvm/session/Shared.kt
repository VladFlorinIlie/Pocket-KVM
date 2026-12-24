package dev.pocketkvm.session

import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.SharedFolder
import dev.pocketkvm.core.SharedItem
import dev.pocketkvm.core.SharedList
import dev.pocketkvm.core.UsbControl
import dev.pocketkvm.ui.size as fileSize
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** What the menu asks about the shared folder. */
interface SharedLook {
    /** Null when PiKVM has no such folder, or when [path] is gone. */
    suspend fun view(path: List<String>): SharedList?
}

/** The folder that both computers use at the same time, see [SharedFolder]. */
class Shared(client: KvmClient) : SharedLook {
    private val folder = client.folder

    override suspend fun view(path: List<String>): SharedList? = folder.list(path)

    private class Up(val path: List<String>, val file: Path?, val size: Long, val changed: Instant?)

    /** Copies files and folders of this computer into [into]. What is there with the same names is replaced. Returns how many files went. */
    suspend fun add(files: List<File>, into: List<String>, progress: (Long, Long) -> Unit): Int {
        val job = currentCoroutineContext()
        val all = ArrayList<Up>()
        fun walk(from: List<Pair<String, Path>>, path: List<String>, depth: Int) {
            val names = HashSet<String>()
            for ((name, p) in from) {
                job.ensureActive()
                val to = path + SharedFolder.safeName(name, names)
                val changed = runCatching { Files.getLastModifiedTime(p).toInstant() }.getOrNull()
                when {
                    Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) -> all += Up(to, p, Files.size(p), changed)
                    Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) -> {
                        if (depth >= DEEPEST) throw IOException(TOO_DEEP)
                        all += Up(to, null, 0, changed)
                        walk(Files.newDirectoryStream(p).use { s -> s.map { it.fileName.toString() to it }.sortedBy { it.first } }, to, depth + 1)
                    }
                }
            }
        }
        // Someone who picks a link means what it leads to
        withContext(kotlinx.coroutines.Dispatchers.IO) { walk(files.map { f -> f.name to f.toPath().let { if (Files.isSymbolicLink(it)) it.toRealPath() else it } }, into, 0) }
        if (all.size > MOST_ITEMS) throw IOException("that are more than $MOST_ITEMS files. Pack them into one first")
        val total = all.sumOf { it.size }
        val now = view(into) ?: throw IOException(if (into.isEmpty() || view(emptyList()) == null) UsbControl.NO_ADD_ON else "the folder it goes into is gone")
        // A file that takes the place of another needs room for both until it is there
        if (total > now.free) throw IOException("${fileSize(total)} don't fit. The shared folder has ${fileSize(now.free)} free")
        // PiKVM tells "A" from "a", but Windows can't have both. So what is there keeps its name, also in the folders that are there
        val places = hashMapOf(into to into)
        val there = hashMapOf(into to now.items)
        var before = 0L
        progress(0, total)
        for (u in all) {
            val place = places.getValue(u.path.dropLast(1))
            val same = there[place].orEmpty().filter { it.name.equals(u.path.last(), ignoreCase = true) }
            val old = same.firstOrNull { it.name == u.path.last() } ?: same.firstOrNull()
            val to = place + (old?.name ?: u.path.last())
            if (u.file == null) {
                folder.makeFolder(to)
                places[u.path] = to
                if (old != null) there[to] = view(to)?.items.orEmpty()
            } else folder.put(to, u.size, u.changed, { Files.newInputStream(u.file) }) { progress(before + it, total) }
            before += u.size
        }
        return all.count { it.file != null }
    }

    /** Copies a file or a whole folder to [to]. Returns how many files came. */
    @OptIn(ExperimentalPathApi::class)
    suspend fun take(path: List<String>, item: SharedItem, to: File, progress: (Long, Long) -> Unit): Int {
        var files = 0
        var done = 0L
        suspend fun file(from: List<String>, into: Path, total: Long) {
            val changed = Files.newOutputStream(into).buffered(1 shl 16).use { out -> folder.get(from, out) { progress(done + it, total) } }
            done += Files.size(into)
            files++
            if (changed != null) runCatching { Files.setLastModifiedTime(into, FileTime.from(changed)) }
        }
        // The names come from the other computer. Here they must not lead anywhere else, or be ones that Windows can't have
        suspend fun all(from: List<String>, into: Path, depth: Int) {
            Files.createDirectory(into)
            val names = HashSet<String>()
            for (i in folder.list(from)?.items ?: throw IOException("${from.last()} is gone")) {
                val name = SharedFolder.safeName(i.name, names)
                if (i.folder && depth >= DEEPEST) throw IOException(TOO_DEEP)
                if (i.folder) all(from + i.name, into.resolve(name), depth + 1) else file(from + i.name, into.resolve(name), 0)
            }
        }
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            // Somewhere else until it is whole
            val work = Files.createTempDirectory(to.toPath().toAbsolutePath().parent, ".pocketkvm")
            val part = work.resolve("part")
            try {
                if (item.folder) {
                    if (Files.exists(to.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IOException("there is something with the name ${to.name} already")
                    all(path + item.name, part, 0)
                    Files.move(part, to.toPath())
                } else {
                    file(path + item.name, part, item.size)
                    Files.move(part, to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                runCatching { work.deleteRecursively() }
            }
        }
        return files
    }

    suspend fun delete(path: List<String>, item: SharedItem) = folder.delete(path + item.name, item.folder)

    companion object {
        private const val MOST_ITEMS = 5000
        private const val DEEPEST = 60
        private const val TOO_DEEP = "there are too many folders inside each other. Pack them into one file first"
    }
}
