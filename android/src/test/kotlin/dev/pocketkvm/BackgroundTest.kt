package dev.pocketkvm

import android.content.Intent
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import androidx.test.core.app.ApplicationProvider
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.MouseButton
import dev.pocketkvm.data.Device
import dev.pocketkvm.session.SessionService
import dev.pocketkvm.ui.CapturedMouse
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/** What Android does to the app around the edges: the background, its service, and a mouse that was captured. */
@RunWith(RobolectricTestRunner::class)
@Config(application = PocketApp::class)
class BackgroundTest {
    private val app = ApplicationProvider.getApplicationContext<PocketApp>()

    private fun pass(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) } }
    private fun until(what: () -> Boolean) { val end = System.currentTimeMillis() + 20_000; while (!what() && System.currentTimeMillis() < end) pass(20) }

    @Test fun `a refused login is asked once, also with keep in background on`() {
        val asked = AtomicInteger()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse { asked.incrementAndGet(); return MockResponse.Builder().code(403).build() } }
            server.start()
            app.settings.update { it.copy(keepInBackground = true) }
            app.devices.save(Device(id = "a", address = server.url("/").toString()))
            app.setVisible(true)
            app.openSession("a")
            until { app.session.value?.link?.value is Link.NeedsLogin }
            pass(1500) // Long enough for another try, which must not come
            assertTrue("${app.session.value!!.link.value}", app.session.value!!.link.value is Link.NeedsLogin)
            assertEquals("a check and one login", 2, asked.get())
            // Coming back to the app is worth another try
            app.setVisible(false); pass(300)
            app.setVisible(true); until { asked.get() >= 4 }; pass(700)
            assertEquals(4, asked.get())
            app.closeSession(); pass(100)
        }
    }

    /** Android ends the app when a service it was asked to start is stopped before it showed itself, or never does. */
    @Test fun `the service shows itself first and only then goes`() {
        val shadow = shadowOf(app)
        while (shadow.nextStoppedService != null) Unit
        SessionService.start(app)
        SessionService.stop(app)
        assertNull("not stopped while it starts", shadow.nextStoppedService)
        val c = Robolectric.buildService(SessionService::class.java, Intent(app, SessionService::class.java)).create()
        c.startCommand(0, 1)
        assertNotNull(shadowOf(c.get()).lastForegroundNotification)
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        c.destroy()
    }

    // ---- Captured mouse ---------------------------------------------------------------------------------------

    private val done = ArrayList<String>()
    private val mouse = CapturedMouse({ x, y -> done += "move ${x.toInt()} ${y.toInt()}" }, { x, y -> done += "scroll $x $y" }, { b, down -> done += "$b $down" })
    private fun at(vararg p: Pair<Int, Int>) = Array(p.size) { i -> PointerCoords().apply { x = p[i].first.toFloat(); y = p[i].second.toFloat() } }
    private fun event(source: Int, action: Int, buttons: Int, vararg p: Pair<Int, Int>): MotionEvent =
        MotionEvent.obtain(0, 0, action, p.size, Array(p.size) { i -> PointerProperties().apply { id = i } }, at(*p), 0, buttons, 1f, 1f, 0, 0, source, 0)

    @Test fun `nothing of a fast movement gets lost`() {
        val e = event(InputDevice.SOURCE_MOUSE_RELATIVE, MotionEvent.ACTION_MOVE, 0, 3 to 1)
        e.addBatch(4, at(5 to 2), 0)
        e.addBatch(8, at(-1 to 10), 0)
        mouse.onEvent(e)
        mouse.onEvent(event(InputDevice.SOURCE_MOUSE_RELATIVE, MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.BUTTON_SECONDARY, 0 to 0))
        mouse.onEvent(event(InputDevice.SOURCE_MOUSE_RELATIVE, MotionEvent.ACTION_BUTTON_RELEASE, 0, 0 to 0))
        assertEquals(listOf("move 7 13", "RIGHT true", "RIGHT false"), done)
    }

    @Test fun `a touchpad moves by what the fingers do, not by where they are`() {
        val pad = InputDevice.SOURCE_TOUCHPAD
        val second = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        val lifted = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        mouse.onEvent(event(pad, MotionEvent.ACTION_DOWN, 0, 900 to 500))
        mouse.onEvent(event(pad, MotionEvent.ACTION_MOVE, 0, 910 to 495))
        mouse.onEvent(event(pad, second, 0, 910 to 495, 1100 to 495))
        mouse.onEvent(event(pad, MotionEvent.ACTION_MOVE, 0, 910 to 560, 1100 to 560))
        mouse.onEvent(event(pad, MotionEvent.ACTION_MOVE, MotionEvent.BUTTON_PRIMARY, 910 to 560, 1100 to 560))
        mouse.onEvent(event(pad, MotionEvent.ACTION_MOVE, 0, 910 to 560, 1100 to 560))
        mouse.onEvent(event(pad, lifted, 0, 910 to 560, 1100 to 560))
        mouse.onEvent(event(pad, MotionEvent.ACTION_MOVE, 0, 912 to 560))
        mouse.onEvent(event(pad, MotionEvent.ACTION_MOVE, MotionEvent.BUTTON_PRIMARY, 912 to 560))
        mouse.onEvent(event(pad, MotionEvent.ACTION_UP, 0, 912 to 560))
        assertEquals(listOf("move 10 -5", "scroll 0 1", "${MouseButton.RIGHT} true", "${MouseButton.RIGHT} false", "move 2 0", "${MouseButton.LEFT} true", "${MouseButton.LEFT} false"), done)
    }
}
