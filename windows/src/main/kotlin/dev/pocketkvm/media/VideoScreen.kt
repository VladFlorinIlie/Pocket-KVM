package dev.pocketkvm.media

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import com.sun.jna.Native
import com.sun.jna.Pointer
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Pixmap
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** Holds the newest frame and draws it in whichever windows show it. Older frames are simply replaced. */
class VideoScreen {
    private val lock = Any()
    private var image: Image? = null
    private var turned = 0
    private val shown = mutableLongStateOf(0)
    private val viewers = AtomicInteger()

    /** Frames nobody looks at needn't be converted. */
    val watched: Boolean get() = viewers.get() > 0

    /** Something other than [View] wants the frames. */
    internal fun watch(on: Boolean) { if (on) viewers.incrementAndGet() else viewers.decrementAndGet() }

    private var pixels: ByteBuffer? = null

    /**
     * Hands [fill] a buffer for [width] × [height] pixels of 4 bytes, blue first, and shows the result.
     * [rotation] is clockwise. One caller at a time.
     */
    fun show(width: Int, height: Int, rotation: Int = 0, fill: (ByteBuffer) -> Unit) {
        val need = width * height * 4
        val buf = pixels?.takeIf { it.capacity() == need } ?: ByteBuffer.allocateDirect(need).also { pixels = it }
        buf.clear()
        fill(buf)
        val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        Pixmap.make(info, Pointer.nativeValue(Native.getDirectBufferPointer(buf)), width * 4).use { show(Image.makeFromPixmap(it), rotation) }
    }

    fun show(next: Image, rotation: Int = 0) {
        val old = synchronized(lock) { image.also { image = next; turned = rotation } }
        old?.close()
        shown.longValue++
    }

    fun clear() {
        synchronized(lock) { image.also { image = null } }?.close()
        shown.longValue++
    }

    /** Copy of what is on screen, for tests. */
    fun snapshot(): Image? = synchronized(lock) { image?.let { i -> org.jetbrains.skia.Surface.makeRaster(i.imageInfo).use { s -> s.canvas.drawImage(i, 0f, 0f); s.makeImageSnapshot() } } }

    @Composable
    fun View(modifier: Modifier) {
        DisposableEffect(Unit) { watch(true); onDispose { watch(false) } }
        Canvas(modifier) {
            shown.longValue // Draw again when this changes
            drawIntoCanvas { c -> synchronized(lock) { image?.let { draw(c.skiaCanvas, it, size.width, size.height) } } }
        }
    }

    private fun draw(c: org.jetbrains.skia.Canvas, i: Image, w: Float, h: Float) {
        val across = turned % 180 != 0
        val scale = w / (if (across) i.height else i.width)
        val sampling: SamplingMode = when {
            abs(scale - 1f) < 0.001f -> SamplingMode.DEFAULT // Pixel for pixel stays sharp
            scale < 0.6f -> FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR) // Small, or thin lines would vanish
            else -> FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)
        }
        c.save()
        c.translate(w / 2, h / 2)
        c.rotate(turned.toFloat())
        val a = if (across) h else w
        val b = if (across) w else h
        c.drawImageRect(i, Rect.makeWH(i.width.toFloat(), i.height.toFloat()), Rect.makeXYWH(-a / 2, -b / 2, a, b), sampling, null, true)
        c.restore()
    }
}
