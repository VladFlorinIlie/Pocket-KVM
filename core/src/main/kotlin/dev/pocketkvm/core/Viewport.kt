package dev.pocketkvm.core

/**
 * Where the picture sits inside the view. [scale] 1 means the whole picture fits; offsets are the
 * picture's top-left corner in view pixels.
 */
data class Viewport(
    val viewW: Float = 0f,
    val viewH: Float = 0f,
    val videoW: Float = 16f,
    val videoH: Float = 9f,
    val scale: Float = 1f,
    val x: Float = 0f,
    val y: Float = 0f,
) {
    private val fit: Float
        get() = if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) 0f
        else minOf(viewW / videoW, viewH / videoH)

    val width: Float get() = videoW * fit * scale
    val height: Float get() = videoH * fit * scale
    val zoomed: Boolean get() = scale > 1.01f

    fun withView(w: Float, h: Float): Viewport = keepCentre { copy(viewW = w, viewH = h) }
    fun withVideo(w: Float, h: Float): Viewport =
        if (w <= 0 || h <= 0) this else keepCentre { copy(videoW = w, videoH = h) }

    private inline fun keepCentre(change: () -> Viewport): Viewport {
        val (fx, fy) = if (width > 0) toVideo(viewW / 2, viewH / 2) else (0.5f to 0.5f)
        val next = change()
        return next.copy(x = next.viewW / 2 - fx * next.width, y = next.viewH / 2 - fy * next.height).clamped()
    }

    /** View point → fraction of the picture, clamped to its edges. */
    fun toVideo(vx: Float, vy: Float): Pair<Float, Float> =
        if (width <= 0) 0.5f to 0.5f
        else ((vx - x) / width).coerceIn(0f, 1f) to ((vy - y) / height).coerceIn(0f, 1f)

    fun toView(fx: Float, fy: Float): Pair<Float, Float> = x + fx * width to y + fy * height

    /** Zooms while keeping the picture point under ([cx], [cy]) in place. */
    fun zoomBy(factor: Float, cx: Float, cy: Float): Viewport {
        val next = (scale * factor).coerceIn(1f, MAX_SCALE)
        val k = next / scale
        return copy(scale = next, x = cx - (cx - x) * k, y = cy - (cy - y) * k).clamped()
    }

    fun panBy(dx: Float, dy: Float): Viewport = copy(x = x + dx, y = y + dy).clamped()

    /** Scrolls just enough to keep a picture point at least [margin] (fraction of the view) from the edge. */
    fun follow(fx: Float, fy: Float, margin: Float = 0.18f): Viewport {
        val (px, py) = toView(fx, fy)
        val mx = viewW * margin
        val my = viewH * margin
        val dx = if (px < mx) mx - px else if (px > viewW - mx) viewW - mx - px else 0f
        val dy = if (py < my) my - py else if (py > viewH - my) viewH - my - py else 0f
        return if (dx == 0f && dy == 0f) this else panBy(dx, dy)
    }

    fun reset(): Viewport = copy(scale = 1f).clamped()

    private fun clamped(): Viewport {
        fun axis(pos: Float, size: Float, view: Float) =
            if (size <= view) (view - size) / 2 else pos.coerceIn(view - size, 0f)
        return copy(x = axis(x, width, viewW), y = axis(y, height, viewH))
    }

    companion object { const val MAX_SCALE = 8f }
}
