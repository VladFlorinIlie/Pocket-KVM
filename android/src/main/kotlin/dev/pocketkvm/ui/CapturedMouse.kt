package dev.pocketkvm.ui

import android.view.InputDevice
import android.view.MotionEvent
import dev.pocketkvm.core.MouseButton

/** A mouse or touchpad whose pointer is hidden, so only its movement counts. */
class CapturedMouse(private val move: (Float, Float) -> Unit, private val scroll: (Int, Int) -> Unit, private val button: (MouseButton, Boolean) -> Unit) {
    private var held = 0
    /** What a touchpad's one button was pressed as. */
    private var padButton: MouseButton? = null
    private var lastX = 0f
    private var lastY = 0f
    private var restX = 0f
    private var restY = 0f

    fun onEvent(e: MotionEvent) {
        if (e.isFromSource(InputDevice.SOURCE_TOUCHPAD)) return touchpad(e)
        // Android collects what a fast mouse does between two pictures in one event
        var dx = e.x
        var dy = e.y
        for (i in 0 until e.historySize) { dx += e.getHistoricalX(i); dy += e.getHistoricalY(i) }
        if (dx != 0f || dy != 0f) move(dx, dy)
        if (e.actionMasked == MotionEvent.ACTION_SCROLL) scroll(e.getAxisValue(MotionEvent.AXIS_HSCROLL).toInt(), e.getAxisValue(MotionEvent.AXIS_VSCROLL).toInt())
        for ((bit, b) in BUTTONS) {
            val now = e.buttonState and bit != 0
            if (now != (held and bit != 0)) button(b, now)
        }
        held = e.buttonState
    }

    /** It says where the fingers are, in units of its own. One moves the pointer, two scroll, and with two on it a click is a right one. */
    private fun touchpad(e: MotionEvent) {
        val x = (0 until e.pointerCount).map { e.getX(it) }.average().toFloat()
        val y = (0 until e.pointerCount).map { e.getY(it) }.average().toFloat()
        if (e.actionMasked == MotionEvent.ACTION_MOVE) {
            val width = e.device?.getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_TOUCHPAD)?.range?.takeIf { it > 0 } ?: PAD_WIDTH
            val dx = (x - lastX) * PAD_WIDTH / width
            val dy = (y - lastY) * PAD_WIDTH / width
            if (e.pointerCount == 1) { if (dx != 0f || dy != 0f) move(dx, dy) } else {
                restX += dx
                restY += dy
                val nx = (restX / NOTCH).toInt()
                val ny = (restY / NOTCH).toInt()
                restX -= nx * NOTCH
                restY -= ny * NOTCH
                if (nx != 0 || ny != 0) scroll(nx, ny)
            }
        } else {
            restX = 0f
            restY = 0f
        }
        // The middle of the fingers jumps when one comes or goes, which isn't a movement
        lastX = x
        lastY = y
        val lifted = e.actionMasked == MotionEvent.ACTION_POINTER_UP
        if (lifted) {
            val left = (0 until e.pointerCount).filter { it != e.actionIndex }
            lastX = left.map { e.getX(it) }.average().toFloat()
            lastY = left.map { e.getY(it) }.average().toFloat()
        }
        val down = e.buttonState and (MotionEvent.BUTTON_PRIMARY or MotionEvent.BUTTON_SECONDARY) != 0
        if (down && padButton == null) {
            padButton = if (e.pointerCount > 1 || e.buttonState and MotionEvent.BUTTON_SECONDARY != 0) MouseButton.RIGHT else MouseButton.LEFT
            button(padButton!!, true)
        } else if (!down) release()
    }

    private fun release() { padButton?.let { button(it, false) }; padButton = null }

    private companion object {
        /** One swipe across the pad, in steps of a mouse. */
        const val PAD_WIDTH = 1500f
        const val NOTCH = 60f
        val BUTTONS = listOf(
            MotionEvent.BUTTON_PRIMARY to MouseButton.LEFT, MotionEvent.BUTTON_SECONDARY to MouseButton.RIGHT, MotionEvent.BUTTON_TERTIARY to MouseButton.MIDDLE,
            MotionEvent.BUTTON_BACK to MouseButton.BACK, MotionEvent.BUTTON_FORWARD to MouseButton.FORWARD,
        )
    }
}
