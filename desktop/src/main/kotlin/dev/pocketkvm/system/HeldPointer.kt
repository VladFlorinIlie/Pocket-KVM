package dev.pocketkvm.system

import java.awt.Point
import kotlin.math.abs

/**
 * Measures the mouse by how far it pushes the pointer away from one spot, and puts it back there each time.
 * For systems where the mouse itself can't be read.
 */
class HeldPointer(private val where: () -> Point, private val put: (Int, Int) -> Unit, private val pause: (Long) -> Unit = Thread::sleep) {
    private var at = Point()

    /**
     * Holds the pointer at [spot]. False when it can't be moved, as under Wayland, which leaves the pointer to the user alone.
     */
    fun hold(spot: Point): Boolean {
        at = spot
        // A step to the side first, because the pointer may be at the spot already
        for (step in listOf(Point(spot.x + 7, spot.y + 5), spot)) {
            put(step.x, step.y)
            var tries = 0
            while (where().let { abs(it.x - step.x) > 2 || abs(it.y - step.y) > 2 }) { if (++tries > 12) return false; pause(8) }
        }
        return true
    }

    /** How far the mouse went since the last time. */
    fun moved(): Point {
        val p = where()
        val d = Point(p.x - at.x, p.y - at.y)
        if (d.x != 0 || d.y != 0) {
            put(at.x, at.y)
            // Counting from where it should be would repeat the same movement for ever, should it have stayed where it was
            val now = where()
            at = if (now == p && now != at) now else at
        }
        return d
    }
}
