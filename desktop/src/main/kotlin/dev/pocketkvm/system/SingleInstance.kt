package dev.pocketkvm.system

import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.WatchService
import kotlin.concurrent.thread

/**
 * Starting the app a second time brings the first one to the front. Two copies would fight over the settings
 * and the microphone. A lock on a file decides who is first; the second copy leaves a note, which the first
 * one is watching for.
 */
class SingleInstance(private val folder: Path) {
    private var lock: FileLock? = null
    private var watcher: WatchService? = null
    private val note = folder.resolve("show-window")

    /** True for the first copy. Otherwise the first one has been told to show itself. */
    fun claim(onShow: () -> Unit): Boolean {
        val file = FileChannel.open(folder.resolve("app.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        lock = runCatching { file.tryLock() }.getOrNull()
        if (lock == null) {
            file.close()
            Desktop.allowOthersToFront()
            runCatching { Files.deleteIfExists(note); Files.createFile(note) }
            return false
        }
        runCatching {
            Files.deleteIfExists(note)
            val w = folder.fileSystem.newWatchService()
            folder.register(w, ENTRY_CREATE)
            watcher = w
            thread(name = "second-start", isDaemon = true) {
                runCatching {
                    while (true) {
                        val key = w.take()
                        key.pollEvents()
                        key.reset()
                        if (Files.deleteIfExists(note)) onShow()
                    }
                }
            }
        }
        return true
    }

    fun release() {
        runCatching { watcher?.close() }
        runCatching { lock?.release() }
    }
}
