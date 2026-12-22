package dev.pocketkvm.system

import java.awt.Image
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable

/** The clipboard. Another program can hold it for a moment, so it is asked more than once. */
object Clip {
    private fun <T> patiently(what: () -> T): T? {
        repeat(5) { runCatching { return what() }.onFailure { if (it !is IllegalStateException) return null }; Thread.sleep(20) }
        return null
    }

    fun text(): String? = patiently {
        val c = Toolkit.getDefaultToolkit().systemClipboard
        if (c.isDataFlavorAvailable(DataFlavor.stringFlavor)) c.getData(DataFlavor.stringFlavor) as? String else null
    }

    fun set(text: String) { patiently { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) } }

    fun set(image: Image) {
        val t = object : Transferable {
            override fun getTransferDataFlavors() = arrayOf(DataFlavor.imageFlavor)
            override fun isDataFlavorSupported(f: DataFlavor) = f == DataFlavor.imageFlavor
            override fun getTransferData(f: DataFlavor): Any = image
        }
        patiently { Toolkit.getDefaultToolkit().systemClipboard.setContents(t, null) }
    }
}
