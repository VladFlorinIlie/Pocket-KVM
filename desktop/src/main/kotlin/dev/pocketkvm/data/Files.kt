package dev.pocketkvm.data

import dev.pocketkvm.core.KvmJson
import kotlinx.serialization.KSerializer
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText

val onWindows: Boolean = System.getProperty("os.name").startsWith("Windows")

/** What the screens say about the system they run on. Tests set it, so that their pictures are the same everywhere. */
object Here {
    var windows: Boolean = onWindows
    val name: String get() = if (windows) "Windows" else "Linux"
}

/** Everything the app remembers is in this one folder. */
object AppFolder {
    val path: Path by lazy {
        val chosen = System.getProperty("pocketkvm.data")
        when {
            chosen != null -> Path.of(chosen)
            onWindows -> Path.of(System.getenv("APPDATA") ?: System.getProperty("user.home"), "Pocket KVM")
            else -> Path.of(System.getenv("XDG_CONFIG_HOME") ?: (System.getProperty("user.home") + "/.config"), "pocket-kvm")
        }.also { it.createDirectories() }
    }
}

/** One value kept in a JSON file. */
class JsonFile<T>(private val file: Path, private val serializer: KSerializer<T>) {
    fun read(): T? {
        if (!file.exists()) return null
        return runCatching { KvmJson.decodeFromString(serializer, file.readText()) }.getOrElse {
            // Damaged: start over, but leave the old one where it can be looked at
            runCatching { Files.move(file, file.resolveSibling("${file.fileName}.damaged"), StandardCopyOption.REPLACE_EXISTING) }
            null
        }
    }

    /** Written beside the old one first, so a power cut can't leave half a file. */
    @Synchronized fun write(value: T) {
        val next = file.resolveSibling("${file.fileName}.new")
        Files.writeString(next, KvmJson.encodeToString(serializer, value))
        try {
            Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(next, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
