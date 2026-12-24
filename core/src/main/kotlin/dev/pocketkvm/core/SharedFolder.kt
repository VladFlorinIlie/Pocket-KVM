package dev.pocketkvm.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** A file or folder in the shared folder. */
data class SharedItem(val name: String, val folder: Boolean, val size: Long = 0, val changed: Instant? = null)

/** What is in one folder. [size] and [free] are about the whole shared folder. */
data class SharedList(val items: List<SharedItem>, val size: Long, val free: Long)

/**
 * The folder that kvmd-mtp (see `pikvm/kvmd-mtp`) puts on PiKVM. The other computer sees it as a phone-like device, and both sides
 * can use it at the same time. The files go through PiKVM's own web server.
 */
class SharedFolder(private val client: KvmClient) {
    companion object {
        /** The name of the function that plugs it in, and of its switch. */
        const val SWITCH = "ffs.usb0"
        private const val FILES = "mtp-api/files/"
        private val HTTP_DATE = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US).withZone(ZoneOffset.UTC)
        // Down to upper and lower case: PiKVM sends them in any order, and which one of "A" and "a" gets a number on Windows may not depend on that
        private val ORDER = compareBy<SharedItem> { !it.folder }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.name }

        /** A name that every system can have, and that leads nowhere else. With [taken] it gets a number when that already has it. */
        fun safeName(name: String, taken: HashSet<String> = HashSet()): String = FatImage.unique(FatImage.allowed(name), taken)
    }

    @Serializable private data class Function(
        val name: String, val description: String = "", val slots: Int = 0, val plugged: Boolean = false, @SerialName("second_mouse") val secondMouse: Boolean = false,
    )
    @Serializable private data class State(val version: Int, val slots: Int, val functions: List<Function>)
    @Serializable private data class Entry(val name: String, val folder: Boolean, val size: Long = 0, val changed: Long? = null)
    @Serializable private data class Listing(val items: List<Entry>, val size: Long, val free: Long)

    /**
     * Null when PiKVM has no such folder, or when the service for it isn't running. Without the folder, some versions of PiKVM answer
     * with a page instead of "not found".
     */
    private suspend inline fun <reified T> ask(path: String, vararg query: Pair<String, Any?>): T? {
        val text = try {
            client.text(client.url(path, *query))
        } catch (e: KvmException) {
            if (e.status == 404 || e.status == 502) return null else throw e
        }
        return try { KvmJson.decodeFromString<T>(text) } catch (_: IllegalArgumentException) { null }
    }

    /** What is on PiKVM's USB port. */
    suspend fun port(): UsbPort? = ask<State>("mtp-api/state")?.run { UsbPort(functions.map { UsbFunction(it.name, it.description, it.slots, it.plugged, it.secondMouse) }, slots) }

    /** What is in a folder. Null also when that folder is gone. */
    suspend fun list(path: List<String> = emptyList()): SharedList? = ask<Listing>("mtp-api/list", "path" to path.joinToString("/"))?.run {
        SharedList(items.map { e -> SharedItem(e.name, e.folder, e.size, e.changed?.let(Instant::ofEpochMilli)) }.sortedWith(ORDER), size, free)
    }

    private fun url(path: List<String>, folder: Boolean = false): HttpUrl =
        client.url(FILES.dropLast(1)).newBuilder().apply { path.forEach { addPathSegment(it) }; if (folder) addPathSegment("") }.build()

    /** The other computer sees a file only once it is complete, and one with the same name until then. */
    suspend fun put(path: List<String>, size: Long, changed: Instant?, open: () -> InputStream, progress: (Long) -> Unit) {
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = size
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) = open().use { input ->
                val buf = ByteArray(128 * 1024)
                var total = 0L
                while (total < size) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), size - total).toInt())
                    if (n < 0) throw IOException("${path.last()} got shorter while it was read")
                    sink.write(buf, 0, n)
                    total += n
                    progress(total)
                }
            }
        }
        val req = Request.Builder().url(url(path)).put(body).apply { if (changed != null) header("Date", HTTP_DATE.format(changed)) }.build()
        try {
            client.send(req, patient = true)
        } catch (e: KvmException) {
            throw when (e.status) {
                500, 507 -> KvmException(e.status, "there is no room left in the shared folder")
                409 -> KvmException(e.status, "the folder it goes into is gone, or has something else with the name ${path.last()}")
                else -> e
            }
        }
    }

    /** Succeeds as well when the folder is there already. */
    suspend fun makeFolder(path: List<String>) {
        try {
            client.send(Request.Builder().url(url(path, folder = true)).method("MKCOL", null).build())
        } catch (e: KvmException) {
            if (e.status != 405 || list(path) == null) throw e
        }
    }

    suspend fun delete(path: List<String>, folder: Boolean) {
        try {
            client.send(Request.Builder().url(url(path, folder)).delete().build())
        } catch (e: KvmException) {
            if (e.status != 404) throw e // Somebody was faster
        }
    }

    /** Fails when the other computer changes the file meanwhile, since nobody could use such a mixture. */
    suspend fun get(path: List<String>, out: OutputStream, progress: (Long) -> Unit): Instant? {
        val (size, changed) = client.copy(Request.Builder().url(url(path)).build(), out, progress)
        val after = client.head(Request.Builder().url(url(path)).head().build())
        if (after != size to changed) throw IOException("the remote computer is still writing ${path.last()}")
        return changed?.let { runCatching { ZonedDateTime.parse(it, HTTP_DATE).toInstant() }.getOrNull() }
    }
}
