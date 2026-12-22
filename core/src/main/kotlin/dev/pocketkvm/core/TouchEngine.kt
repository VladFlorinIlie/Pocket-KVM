package dev.pocketkvm.core

import kotlin.math.abs
import kotlin.math.hypot

enum class TouchMode { TRACKPAD, DIRECT }

data class Touch(val id: Long, val x: Float, val y: Float)

/** What a gesture does. Coordinates are view pixels. */
interface TouchActions {
    fun moveBy(dx: Float, dy: Float)
    fun moveTo(x: Float, y: Float)
    fun button(button: MouseButton, down: Boolean)
    fun scroll(x: Int, y: Int)
    fun pan(dx: Float, dy: Float)
    fun zoom(factor: Float, cx: Float, cy: Float)
    fun feedback() {}
}

/**
 * Gesture recogniser with no Android types, so every rule below is unit-tested.
 *
 * Trackpad: drag moves the pointer, a short tap clicks, tap-then-drag drags. A finger that rests, or
 *           moves even a little, never clicks. [tapToClick] turns all taps off.
 * Direct:   tap clicks where touched, hold right-clicks, hold-then-drag drags; a plain drag pans a
 *           zoomed picture and otherwise moves the pointer.
 * Both:     two-finger tap right-clicks, two-finger drag scrolls, pinch zooms, three-finger tap
 *           middle-clicks, three-finger drag pans.
 *
 * Feed it every change with [onTouches]; call [onTimeout] once [deadline] passes.
 */
class TouchEngine(
    private val density: Float,
    private val actions: TouchActions,
) {
    var mode: TouchMode = TouchMode.TRACKPAD
    var zoomed: Boolean = false
    /** Trackpad only: whether taps click. Moving, scrolling and zooming work either way. */
    var tapToClick: Boolean = true
    /** Wheel notches per 100 dp of finger travel. */
    var scrollSpeed: Int = 5

    /** Time of the next timed step (hold, or the end of a tap's button press), or null. */
    var deadline: Long? = null
        private set

    private enum class S { IDLE, PENDING, MOVING, HOLDING, DRAGGING, MULTI, SCROLL, ZOOM, PAN, DONE }

    private var state = S.IDLE
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var startTime = 0L
    private var fingers = 0
    private var multiSpan = 0f
    private var lastSpan = 0f
    private var scrollX = 0f
    private var scrollY = 0f

    /** A tap keeps the left button down briefly, so a finger returning in time continues it as a drag. */
    private var tapHeld = false
    private var tapReleaseAt = 0L
    private var continuesTap = false
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var lastTapAt = Long.MIN_VALUE / 2

    private val slop = SLOP_DP * density
    private val padSlop = PAD_SLOP_DP * density
    private val taps get() = mode == TouchMode.DIRECT || tapToClick

    fun onTouches(touches: List<Touch>, time: Long) {
        deadline?.let { if (time >= it) onTimeout(time) }
        if (touches.isEmpty()) return allUp(time)

        val cx = touches.map { it.x }.average().toFloat()
        val cy = touches.map { it.y }.average().toFloat()

        if (state == S.IDLE) {
            state = S.PENDING
            startTime = time
            startX = cx; startY = cy
            lastX = cx; lastY = cy
            fingers = 1
            continuesTap = tapHeld
            // Only the picture knows a hold. On a trackpad fingers rest before they move, and that must not press
            deadline = if (tapHeld || mode == TouchMode.TRACKPAD) null else time + HOLD_MS
            if (touches.size == 1) return
        }
        if (touches.size != fingers) return fingersChanged(touches, cx, cy)

        val dx = cx - lastX
        val dy = cy - lastY
        val far = hypot(cx - startX, cy - startY) > slop
        when (state) {
            S.PENDING -> if (far || (mode == TouchMode.TRACKPAD && hypot(cx - startX, cy - startY) > padSlop)) {
                deadline = null
                state = if (continuesTap) S.DRAGGING else S.MOVING
                lastX = cx; lastY = cy
                if (mode == TouchMode.DIRECT && !zoomed) actions.moveTo(cx, cy)
            }
            S.MOVING -> {
                when {
                    mode == TouchMode.TRACKPAD -> actions.moveBy(dx, dy)
                    zoomed -> actions.pan(dx, dy)
                    else -> actions.moveTo(cx, cy)
                }
                lastX = cx; lastY = cy
            }
            S.HOLDING -> if (far) { // Direct mode: hold, then drag
                actions.button(MouseButton.LEFT, true)
                state = S.DRAGGING
                actions.moveTo(cx, cy)
                lastX = cx; lastY = cy
            }
            S.DRAGGING -> {
                if (mode == TouchMode.TRACKPAD) actions.moveBy(dx, dy) else actions.moveTo(cx, cy)
                lastX = cx; lastY = cy
            }
            S.MULTI -> multiDecide(touches, cx, cy, far)
            S.SCROLL -> {
                scrollBy(dx, dy)
                lastX = cx; lastY = cy
            }
            S.ZOOM -> {
                val span = span(touches)
                if (lastSpan > 0 && span > 0) actions.zoom(span / lastSpan, cx, cy)
                actions.pan(dx, dy)
                lastSpan = span
                lastX = cx; lastY = cy
            }
            S.PAN -> {
                actions.pan(dx, dy)
                lastX = cx; lastY = cy
            }
            S.IDLE, S.DONE -> {}
        }
    }

    private fun fingersChanged(touches: List<Touch>, cx: Float, cy: Float) {
        val n = touches.size
        when (state) {
            S.PENDING, S.MULTI -> if (n > fingers) {
                // Another finger landed: whatever a single finger was about to do is off
                deadline = null
                releaseTap()
                state = S.MULTI
                fingers = n
                startX = cx; startY = cy
                multiSpan = span(touches)
            } // Fingers lifting one by one still count as one tap, so keep `fingers`
            S.MOVING -> { // A late second finger turns pointer movement into scrolling
                if (n > fingers) {
                    state = S.MULTI
                    fingers = n
                    startX = cx; startY = cy
                    startTime = Long.MIN_VALUE / 2 // Too late to be a tap
                    multiSpan = span(touches)
                }
            }
            S.DRAGGING, S.HOLDING -> {
                // Keep dragging with whichever finger is left; just avoid a jump
                fingers = n
                lastX = cx; lastY = cy
                startX = cx; startY = cy
            }
            else -> state = S.DONE
        }
        lastX = cx; lastY = cy
    }

    private fun multiDecide(touches: List<Touch>, cx: Float, cy: Float, far: Boolean) {
        val span = span(touches)
        when {
            fingers >= 3 -> if (far) state = S.PAN
            abs(span - multiSpan) > slop * 1.6f && abs(span - multiSpan) > hypot(cx - startX, cy - startY) -> state = S.ZOOM
            far -> state = S.SCROLL
        }
        if (state != S.MULTI) {
            lastX = cx; lastY = cy
            lastSpan = span
            scrollX = 0f; scrollY = 0f
        }
    }

    private fun scrollBy(dx: Float, dy: Float) {
        val notch = 100f * density / scrollSpeed.coerceAtLeast(1)
        scrollX += dx
        scrollY += dy
        val nx = (scrollX / notch).toInt()
        val ny = (scrollY / notch).toInt()
        if (nx != 0 || ny != 0) {
            scrollX -= nx * notch
            scrollY -= ny * notch
            actions.scroll(nx, ny)
        }
    }

    private fun allUp(time: Long) {
        deadline = null
        val quick = time - startTime < TAP_MS
        when (state) {
            S.PENDING -> when {
                mode == TouchMode.DIRECT -> directTap(time)
                continuesTap -> { // Second tap of a double click
                    releaseTap()
                    if (time - startTime < PAD_TAP_MS) {
                        actions.button(MouseButton.LEFT, true)
                        actions.button(MouseButton.LEFT, false)
                    }
                }
                taps && time - startTime < PAD_TAP_MS -> {
                    actions.button(MouseButton.LEFT, true)
                    tapHeld = true
                    tapReleaseAt = time + TAP_DRAG_MS
                    deadline = tapReleaseAt
                }
            }
            S.MULTI -> if (quick && taps) {
                val b = if (fingers >= 3) MouseButton.MIDDLE else MouseButton.RIGHT
                if (mode == TouchMode.DIRECT) actions.moveTo(startX, startY)
                actions.button(b, true)
                actions.button(b, false)
            }
            S.HOLDING -> {
                actions.button(MouseButton.RIGHT, true)
                actions.button(MouseButton.RIGHT, false)
            }
            S.DRAGGING -> {
                tapHeld = false
                actions.button(MouseButton.LEFT, false)
            }
            else -> {}
        }
        state = S.IDLE
        fingers = 0
        continuesTap = false
    }

    private fun directTap(time: Long) {
        // A second tap lands on the first one's spot, or the host would not see a double click
        val again = time - lastTapAt < DOUBLE_TAP_MS && hypot(startX - lastTapX, startY - lastTapY) < 32 * density
        if (!again) {
            lastTapX = startX; lastTapY = startY
        }
        actions.moveTo(lastTapX, lastTapY)
        actions.button(MouseButton.LEFT, true)
        actions.button(MouseButton.LEFT, false)
        lastTapAt = time
    }

    fun onTimeout(time: Long) {
        val due = deadline ?: return
        if (time < due) return
        deadline = null
        if (state == S.IDLE) return releaseTap()
        if (state != S.PENDING) return
        actions.feedback()
        actions.moveTo(startX, startY)
        state = S.HOLDING
    }

    private fun releaseTap() {
        if (tapHeld) {
            tapHeld = false
            actions.button(MouseButton.LEFT, false)
        }
    }

    /** Drops the gesture in progress and releases the button it may be holding. */
    fun cancel() {
        if (state == S.DRAGGING && !tapHeld) actions.button(MouseButton.LEFT, false)
        releaseTap()
        state = S.IDLE
        fingers = 0
        continuesTap = false
        deadline = null
    }

    private fun span(t: List<Touch>): Float =
        if (t.size < 2) 0f else hypot(t[0].x - t[1].x, t[0].y - t[1].y)

    companion object {
        const val SLOP_DP = 8f
        const val PAD_SLOP_DP = 5f
        const val PAD_TAP_MS = 220L
        const val HOLD_MS = 420L
        const val TAP_MS = 300L
        const val TAP_DRAG_MS = 170L
        const val DOUBLE_TAP_MS = 350L
    }
}
