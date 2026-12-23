package dev.pocketkvm.session

import dev.pocketkvm.core.MsdImage
import dev.pocketkvm.core.MsdState

/** The USB stick made from dropped files. There is only one, known by its name. */
object Sticks {
    const val NAME = "Pocket KVM files.img"

    /** The stick that is there already, which a new one replaces. With [plugged] the other computer has it right now. */
    data class Old(val images: List<MsdImage>, val plugged: Boolean)

    fun old(msd: MsdState?): Old? {
        // More than one only when the user has uploaded to different places
        val d = msd?.drive
        // Right after an upload the list doesn't have it yet
        val images = (msd?.storage?.images?.values.orEmpty() + listOfNotNull(d?.image?.takeIf { it.inStorage })).distinctBy { it.name }
            .filter { it.removable && it.name.substringAfterLast('/') == NAME }
        return if (images.isEmpty()) null else Old(images, d?.connected == true && images.any { it.name == d.image?.name })
    }
}
