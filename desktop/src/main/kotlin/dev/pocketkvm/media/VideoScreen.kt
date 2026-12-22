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
import org.jetbrains.skia.Bitmap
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
import org.jetbrains.skia.Surface
import org.jetbrains.skia.impl.Library
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

    // The first picture can come before anything was drawn
    init { Library.staticLoad() }

    private var pixels: ByteBuffer? = null

    /**
     * Hands [fill] a buffer for [width] × [height] pixels of 4 bytes, blue first, and shows the result.
     * [rotation] is clockwise. One caller at a time.
     */
    fun show(width: Int, height: Int, rotation: Int = 0, fill: (ByteBuffer) -> Unit) {
        val need = width * height * 4
        // Kept and copied from, which is faster than new memory for every picture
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
    fun snapshot(): Image? = synchronized(lock) { image?.let { i -> Surface.makeRaster(i.imageInfo).use { s -> s.canvas.drawImage(i, 0f, 0f); s.makeImageSnapshot() } } }

    /** A part of the picture, turned as it is shown. The edges are shares of its width and height. Null without a picture. */
    fun part(left: Float, top: Float, right: Float, bottom: Float): BufferedImage? = synchronized(lock) {
        val i = image ?: return null
        val across = turned % 180 != 0
        val w = if (across) i.height else i.width
        val h = if (across) i.width else i.height
        val x = (left.coerceIn(0f, 1f) * w).toInt()
        val y = (top.coerceIn(0f, 1f) * h).toInt()
        val pw = ((right.coerceIn(0f, 1f) * w).toInt() - x).coerceAtLeast(1)
        val ph = ((bottom.coerceIn(0f, 1f) * h).toInt() - y).coerceAtLeast(1)
        Surface.makeRaster(ImageInfo(pw, ph, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)).use { s ->
            s.canvas.translate(-x.toFloat(), -y.toFloat())
            draw(s.canvas, i, w.toFloat(), h.toFloat())
            Bitmap().use { b ->
                b.allocPixels(s.imageInfo)
                s.readPixels(b, 0, 0)
                val bytes = b.readPixels()!!
                val ints = IntArray(pw * ph).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(it) }
                BufferedImage(pw, ph, BufferedImage.TYPE_INT_RGB).also { it.setRGB(0, 0, pw, ph, ints, 0, pw) }
            }
        }
    }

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
