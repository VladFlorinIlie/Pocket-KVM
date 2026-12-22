package dev.pocketkvm.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MacroTest {
    private val all = Macro(
        listOf(
            MacroStep.Input(HidEvent.Key("KeyA", true)), MacroStep.Wait(50), MacroStep.Input(HidEvent.Key("KeyA", false)),
            MacroStep.Input(HidEvent.Button(MouseButton.BACK, true)), MacroStep.Input(HidEvent.Move(-5, 7)),
            MacroStep.Input(HidEvent.Relative(listOf(Delta(1, 2), Delta(-3, 4)), true)), MacroStep.Input(HidEvent.Wheel(Delta(0, -5))),
            MacroStep.Print("héllo\n", "de", 20), MacroStep.Atx("power"), MacroStep.GpioSwitch("r", true), MacroStep.GpioPulse("d"),
            MacroStep.RandomWait(1, 9), MacroStep.RandomMove(-10, 10),
        ),
    )

    private class Host : MacroHost {
        val log = ArrayList<String>()
        override fun input(event: HidEvent) { log += event.toString() }
        override suspend fun print(step: MacroStep.Print) { log += "print ${step.text}" }
        override suspend fun atx(button: String) { log += "atx $button" }
        override suspend fun gpioSwitch(channel: String, on: Boolean) { log += "$channel=$on" }
        override suspend fun gpioPulse(channel: String) { log += "pulse $channel" }
    }

    @Test fun `survives a round trip through JSON`() = assertEquals(all, Macro.fromJson(all.toJson()))

    @Test fun `reads scripts made by the web UI`() {
        val m = Macro.fromJson(
            """[{"event_type":"key","event":{"key":"Enter","state":true}},{"event_type":"delay","event":{"millis":84}},
               {"event_type":"gpio_switch","event":{"channel":"r","state":"1"}},
               {"event_type":"mouse_relative","event":{"delta":{"x":1,"y":2},"squash":false}}]""",
        )
        assertEquals(MacroStep.GpioSwitch("r", true), m.steps[2])
        assertEquals(84, m.durationMs)
    }

    @Test fun `explains what is wrong with a bad script`() {
        fun error(json: String) = assertThrows(MacroFormatException::class.java) { Macro.fromJson(json) }.message!!
        assertTrue("not a PiKVM script" in error("hello"))
        assertTrue("Step 1: unknown key" in error("""[{"event_type":"key","event":{"key":"Nope","state":true}}]"""))
        assertTrue("Step 1" in error("""[{"event_type":"delay","event":{"millis":-1}}]"""))
        assertTrue("unknown action" in error("""[{"event_type":"rm","event":{}}]"""))
        assertTrue("Step 1" in error("[1]"))
    }

    @Test fun `plays in order and in time`() = runTest {
        val h = Host()
        Macro(all.steps.dropLast(2)).play(h)
        assertEquals(50, currentTime)
        assertEquals(listOf("print héllo\n", "atx power", "r=true", "pulse d"), h.log.filter { "(" !in it })
    }

    @Test fun `stopping half-way releases held keys`() = runTest {
        val h = Host()
        val job = launch { Macro(listOf(MacroStep.Input(HidEvent.Key("ShiftLeft", true)), MacroStep.Wait(9999))).play(h) }
        advanceTimeBy(100)
        job.cancel(); job.join()
        assertEquals(HidEvent.Key("ShiftLeft", false).toString(), h.log.last())
    }

    @Test fun `loop repeats until cancelled`() = runTest {
        val h = Host()
        val job = launch { Macro(listOf(MacroStep.Atx("reset"))).play(h, loop = true) }
        advanceTimeBy(20)
        job.cancel(); job.join()
        assertTrue(h.log.size > 5)
    }

    @Test fun `recorder keeps the pauses`() {
        var t = 1000L
        val r = MacroRecorder { t }
        r.add(MacroStep.Atx("power")); t += 250; r.add(MacroStep.Atx("reset"))
        assertEquals(listOf(MacroStep.Atx("power"), MacroStep.Wait(250), MacroStep.Atx("reset")), r.build().steps)
    }
}

class MjpegTest {
    @Test fun `splits images with and without lengths`() {
        val b = Buffer().writeUtf8("--b\r\nContent-Type: image/jpeg\r\nContent-Length: 3\r\n\r\n")
            .write(byteArrayOf(1, 13, 10)).writeUtf8("\r\n--b\r\nContent-Type: image/jpeg\r\n\r\n").write(byteArrayOf(4, 5)).writeUtf8("\r\n--b--")
        assertArrayEquals(byteArrayOf(1, 13, 10), Mjpeg.nextImage(b))
        assertArrayEquals(byteArrayOf(4, 5), Mjpeg.nextImage(b))
        assertNull(Mjpeg.nextImage(b))
    }
}
