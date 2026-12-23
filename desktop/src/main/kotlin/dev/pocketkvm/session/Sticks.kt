package dev.pocketkvm.session

import dev.pocketkvm.core.MsdImage
import dev.pocketkvm.core.MsdState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The images made from dropped files. They are known by the time in their name. */
object Sticks {
    private val ours = Regex(""".+ (\d{4}-\d\d-\d\d \d\d\.\d\d\.\d\d)\.img""")

    fun nameFor(file: String): String =
        file.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").trim('.', ' ').take(60).ifEmpty { "Files" } +
            " " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date()) + ".img"

    private fun madeAt(i: MsdImage): String? = ours.matchEntire(i.name.substringAfterLast('/'))?.groupValues?.get(1)

    /**
     * A new stick in place of an old one. With [firstDelete] there isn't room for both at a time.
     * With [plugged] the other computer has the old one right now, and gets the new one in its place.
     */
    data class Swap(val old: MsdImage, val plugged: Boolean, val firstDelete: Boolean)

    /** The stick that is chosen, or else the newest one. Null when there is none, or when something else is plugged in. */
    fun swap(msd: MsdState?, size: Long, partition: String): Swap? {
        val d = msd?.drive ?: return null
        val all = msd.storage.images.values.filter { it.removable && madeAt(it) != null }
        val chosen = all.firstOrNull { d.image?.inStorage == true && it.name == d.image?.name }
        val old = chosen ?: (if (d.connected) null else all.maxByOrNull { madeAt(it)!! }) ?: return null
        val free = msd.storage.parts[partition]?.free
        return Swap(old, d.connected, free != null && size > free && old.name.substringBeforeLast('/', "") == partition)
    }
}
