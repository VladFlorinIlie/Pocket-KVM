package dev.pocketkvm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchEngineTest {
    private val out = ArrayList<String>()
    private var moved = 0f
    private val e = TouchEngine(1f, object : TouchActions {
        override fun moveBy(dx: Float, dy: Float) { moved += dx; if (out.lastOrNull() != "move") out += "move" }
        override fun moveTo(x: Float, y: Float) { out += "to(${x.toInt()},${y.toInt()})" }
        override fun button(button: MouseButton, down: Boolean) { out += button.name + if (down) "+" else "-" }
        override fun scroll(x: Int, y: Int) { out += "scroll($x,$y)" }
        override fun pan(dx: Float, dy: Float) { if (out.lastOrNull() != "pan") out += "pan" }
        override fun zoom(factor: Float, cx: Float, cy: Float) { if (out.lastOrNull() != "zoom") out += "zoom" }
    })

    private fun one(x: Float, y: Float, t: Long) = e.onTouches(listOf(Touch(1, x, y)), t)
    private fun two(x: Float, y: Float, t: Long, gap: Float = 100f) =
        e.onTouches(listOf(Touch(1, x, y), Touch(2, x + gap, y)), t)
    private fun up(t: Long) = e.onTouches(emptyList(), t)
    private fun log() = out.joinToString(" ")

    @Test fun `trackpad tap clicks without waiting for a second tap`() {
        one(10f, 10f, 0); up(50)
        assertEquals("LEFT+", log()) // Pressed at once...
        e.onTimeout(e.deadline!!)
        assertEquals("LEFT+ LEFT-", log()) // ...and released shortly after
        assertNull(e.deadline)
    }

    @Test fun `trackpad double tap is two clicks`() {
        one(10f, 10f, 0); up(50); one(10f, 10f, 120); up(170)
        assertEquals("LEFT+ LEFT- LEFT+ LEFT-", log())
    }

    @Test fun `tap then drag is a single press`() {
        one(10f, 10f, 0); up(50)
        one(10f, 10f, 120); one(60f, 10f, 150); one(90f, 10f, 160); up(200)
        assertEquals("LEFT+ move LEFT-", log())
    }

    @Test fun `trackpad drag moves without clicking`() {
        one(10f, 10f, 0); one(40f, 10f, 20); one(70f, 10f, 40); up(60)
        assertEquals("move", log())
        assertEquals(30f, moved)
    }

    @Test fun `resting on the trackpad never presses`() {
        one(10f, 10f, 0)
        assertNull("nothing is waiting to happen", e.deadline)
        up(900)
        assertEquals("a rest", "", log())
        one(10f, 10f, 1000); one(60f, 10f, 1800); one(80f, 10f, 1820); up(1900)
        assertEquals("a rest, then movement", "move", log())
    }

    @Test fun `small nudges on the trackpad don't click`() {
        for (i in 0L..4L) { one(10f, 10f, i * 100); one(16f, 10f, i * 100 + 30); up(i * 100 + 60) }
        assertEquals("", log())
        one(10f, 10f, 1000); one(13f, 11f, 1030); up(1080)
        assertEquals("a real tap may wobble", "LEFT+", log())
    }

    @Test fun `without tap to click nothing on the trackpad clicks`() {
        e.tapToClick = false
        one(10f, 10f, 0); up(50); one(10f, 10f, 120); one(60f, 10f, 150); one(90f, 10f, 160); up(200)
        two(10f, 10f, 1000); up(1050)
        assertEquals("move", log())
        two(10f, 200f, 2000); two(10f, 185f, 2020); two(10f, 140f, 2040); up(2090)
        assertEquals("scrolling still works", "move scroll(0,-2)", log())
        out.clear()
        e.mode = TouchMode.DIRECT
        one(30f, 40f, 3000); up(3050)
        assertEquals("the picture isn't affected", "to(30,40) LEFT+ LEFT-", log())
    }

    @Test fun `two and three finger taps`() {
        one(10f, 10f, 0); two(10f, 10f, 10); one(10f, 10f, 60); up(70)
        assertEquals("RIGHT+ RIGHT-", log())
        out.clear()
        e.onTouches(listOf(Touch(1, 0f, 0f), Touch(2, 50f, 0f), Touch(3, 90f, 0f)), 1000); up(1080)
        assertEquals("MIDDLE+ MIDDLE-", log())
    }

    @Test fun `two finger drag scrolls with the fingers and never clicks`() {
        two(10f, 200f, 0); two(10f, 185f, 20); two(10f, 140f, 40); two(10f, 125f, 60); one(10f, 125f, 70); one(80f, 125f, 80); up(90)
        assertEquals("scroll(0,-2) scroll(0,-1)", log())
    }

    @Test fun `pinch zooms, not scrolls`() {
        two(100f, 100f, 0, 100f); two(90f, 100f, 20, 120f); two(70f, 100f, 40, 160f); up(60)
        assertTrue(log(), log().startsWith("zoom"))
        assertTrue("scroll" !in log())
    }

    @Test fun `second finger during movement starts scrolling`() {
        one(10f, 100f, 0); one(40f, 100f, 30); two(40f, 100f, 60); two(40f, 60f, 90); two(40f, 20f, 120); up(140)
        assertEquals("scroll(0,-2)", out.last())
    }

    @Test fun `direct tap clicks where touched and double taps share a spot`() {
        e.mode = TouchMode.DIRECT
        one(30f, 40f, 0); up(50); one(36f, 44f, 200); up(250)
        assertEquals("to(30,40) LEFT+ LEFT- to(30,40) LEFT+ LEFT-", log())
    }

    @Test fun `direct hold is right click, hold and drag is drag`() {
        e.mode = TouchMode.DIRECT
        one(30f, 40f, 0); e.onTimeout(420); up(600)
        assertEquals("to(30,40) RIGHT+ RIGHT-", log())
        out.clear()
        one(30f, 40f, 1000); e.onTimeout(1420); one(80f, 40f, 1500); up(1600)
        assertEquals("to(30,40) LEFT+ to(80,40) LEFT-", log())
    }

    @Test fun `direct drag pans only a zoomed picture`() {
        e.mode = TouchMode.DIRECT
        one(30f, 40f, 0); one(60f, 40f, 20); up(40)
        assertEquals("to(60,40)", log())
        out.clear()
        e.zoomed = true
        one(30f, 40f, 1000); one(60f, 40f, 1020); one(90f, 40f, 1040); up(1060)
        assertEquals("pan", log())
    }

    @Test fun `cancel releases a held button`() {
        one(10f, 10f, 0); up(50); one(10f, 10f, 100); one(60f, 10f, 120); e.cancel()
        assertEquals("LEFT+ LEFT-", log())
        out.clear()
        one(10f, 10f, 1000); up(1050); e.cancel()
        assertEquals("LEFT+ LEFT-", log())
    }
}

class ViewportTest {
    private val v = Viewport().withView(1000f, 1000f).withVideo(1600f, 900f)

    @Test fun `fits and centres`() {
        assertEquals(1000f, v.width, 0.01f)
        assertEquals(562.5f, v.height, 0.01f)
        assertEquals(218.75f, v.y, 0.01f)
    }

    @Test fun `zoom keeps the point under the fingers`() {
        val before = v.toVideo(300f, 500f)
        val after = v.zoomBy(3f, 300f, 500f).toVideo(300f, 500f)
        assertEquals(before.first, after.first, 0.001f)
        assertEquals(before.second, after.second, 0.001f)
    }

    @Test fun `never shows more than the picture and never zooms below fit`() {
        assertEquals(1f, v.zoomBy(0.1f, 0f, 0f).scale)
        val z = v.zoomBy(4f, 500f, 500f).panBy(9999f, 9999f)
        assertEquals(0f, z.x)
        assertEquals(0f, z.y)
        assertEquals(1f, z.zoomBy(0.01f, 5f, 5f).scale)
        assertEquals(v, z.reset())
    }

    @Test fun `follow brings the pointer into view and is otherwise still`() {
        val z = v.zoomBy(4f, 0f, 500f)
        val f = z.follow(1f, 0.5f)
        val (px, _) = f.toView(1f, 0.5f)
        assertTrue(px <= 1000.01f)
        assertTrue(f.x < z.x)
        assertEquals(f, f.follow(1f, 0.5f))
        assertEquals(v, v.follow(0.5f, 0.5f))
    }

    @Test fun `round trip and rotation of the view`() {
        val (x, y) = v.toView(0.25f, 0.75f)
        assertEquals(0.25f, v.toVideo(x, y).first, 0.001f)
        val r = v.zoomBy(3f, 100f, 400f)
        val centre = r.toVideo(500f, 500f)
        val turned = r.withView(500f, 2000f)
        assertEquals(centre.first, turned.toVideo(250f, 1000f).first, 0.01f)
    }

    @Test fun `empty view does not divide by zero`() {
        assertEquals(0.5f to 0.5f, Viewport().toVideo(10f, 10f))
        assertEquals(0f, Viewport().zoomBy(2f, 1f, 1f).width)
    }
}
