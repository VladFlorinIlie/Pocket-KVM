package dev.pocketkvm.core

/**
 * Phone keyboards revise the word being typed. This works out the smallest set of backspaces and
 * new characters that brings the text already sent in line with the revision.
 */
class ImeBuffer(private val backspace: (Int) -> Unit, private val type: (String) -> Unit) {
    private var composing = ""

    fun compose(text: String) = replaceWith(text).also { composing = text }

    fun commit(text: String) = replaceWith(text).also { composing = "" }

    fun finish() { composing = "" }

    /** Backspace pressed outside of a revision. */
    fun delete(count: Int) {
        composing = composing.dropLast(count)
        if (count > 0) backspace(count)
    }

    private fun replaceWith(text: String) {
        var same = composing.commonPrefixWith(text).length
        // Never split a surrogate pair
        if (same > 0 && composing[same - 1].isHighSurrogate()) same--
        val gone = composing.substring(same)
        if (gone.isNotEmpty()) backspace(gone.codePointCount(0, gone.length))
        if (same < text.length) type(text.substring(same))
    }
}
