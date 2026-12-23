package dev.pocketkvm.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.nio.file.Path

/** What is known about the exchange with one device. */
@Serializable
data class ExchangeNote(
    val folder: String,
    /** What the folder looked like when both sides last had the same. */
    val stamp: String? = null,
    /** When the image changed last, at that time. Null while the other computer has it, or had it since. */
    val changed: Double? = null,
    /** Keep the stick in PiKVM's memory, where there is a place for that. */
    val memory: Boolean = true,
    /** The last stick went there, so it is gone once PiKVM restarts. */
    val wasInMemory: Boolean = false,
)

/** Each device has a folder of its own in [base]. */
class ExchangeStore(folder: Path = AppFolder.path, private val base: Path = Path.of(System.getProperty("user.home"), "Pocket KVM exchange")) {
    private val file = JsonFile(folder.resolve("exchange.json"), MapSerializer(String.serializer(), ExchangeNote.serializer()))
    private val notes = HashMap(file.read().orEmpty())

    /** The folder keeps its name when the device gets another one. */
    @Synchronized fun of(d: Device): ExchangeNote = notes[d.id] ?: run {
        val name = d.title.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").trim('.', ' ').take(60).ifEmpty { "PiKVM" }
        val used = notes.values.map { it.folder.lowercase() }.toSet()
        val path = generateSequence(1) { it + 1 }.map { base.resolve(if (it == 1) name else "$name ($it)") }.first { it.toString().lowercase() !in used }
        ExchangeNote(path.toString())
    }

    @Synchronized fun save(id: String, note: ExchangeNote) {
        if (notes.put(id, note) != note) file.write(notes)
    }
}
