package dev.pocketkvm.core

import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** A PiKVM whose USB port behaves like the real one: its switches don't count, and with too much on it the whole port fails. */
class UsbPortTest {
    private val keys = UsbFunction("hid.usb0", "Keyboard", 1, true)
    private val mouse = UsbFunction("hid.usb1", "Absolute Mouse", 1, true)
    private val second = UsbFunction("hid.usb2", "Relative Mouse", 1, true, secondMouse = true)
    private val drive = UsbFunction("mass_storage.usb0", "Mass Storage Drive", 2, false)
    private val mic = UsbFunction("uac2.usb0", "Speakers+Microphone", 3, true)
    private val camera = UsbFunction("uvc.usb0", "Camera", 2, true)
    private val folder = UsbFunction("ffs.usb0", "Shared folder (MTP)", 3, false)

    private var functions = listOf(keys, mouse, second, drive, mic, camera, folder)
    private var slots = 9
    /** What the kernel refuses whatever the count says. */
    private var broken = emptySet<String>()
    private var portOff = false
    private val did = CopyOnWriteArrayList<String>()
    private var addOn = true
    private var instead: MockResponse? = null

    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val u = request.url
                val ok = MockResponse(body = """{"ok": true, "result": {}}""")
                if (u.encodedPath == "/mtp-api/state") return instead ?: if (!addOn) MockResponse(code = 404) else MockResponse(
                    body = """{"version": 1, "slots": $slots, "size": 1, "free": 1, "functions": [${functions.joinToString { """{"name": "${it.name}", "description": "${it.description}", "slots": ${it.slots}, "plugged": ${it.plugged}, "second_mouse": ${it.secondMouse}}""" }}]}""",
                )
                if (u.encodedPath != "/api/gpio/switch") { did += "${u.encodedPath.removePrefix("/api/")}?${u.query}"; return ok }
                val name = u.queryParameter("channel")!!
                val on = u.queryParameter("state") == "1"
                did += (if (on) "+" else "-") + name
                functions = functions.map { if (it.name == name) it.copy(plugged = on) else it }
                portOff = functions.filter { it.plugged }.run { sumOf { it.slots } > slots || any { it.name in broken } }
                return if (portOff) MockResponse(code = 500, body = """{"ok": false, "result": {"error": "x", "error_msg": "x"}}""") else ok
            }
        }
        start()
    }
    private val client = KvmClient(server.url("/"))
    private var state = KvmState(gpio = GpioState(state = GpioIo(outputs = functions.filter { !it.essential }.associate { it.name to GpioChannel(online = true) })))
    private val usb = UsbControl(client) { state }
    @After fun stop() = server.close()

    private fun on() = functions.filter { it.plugged }.map { it.name }
    private fun fails(block: suspend () -> Unit): String = assertThrows(IOException::class.java) { runBlocking { block() } }.message!!

    @Test fun `it counts`() {
        val p = UsbPort(functions, 9)
        assertEquals(8 to 1, p.used to p.free)
        assertEquals(1, p.missing(drive)); assertEquals(2, p.missing(folder)); assertEquals("it is on", 0, p.missing(mic))
        assertNull(p.refusal(mic))
        assertEquals("Shared folder needs 3 slots on PiKVM's USB port, and 1 is free. Turn something else off under USB port first", p.refusal(folder))
        assertTrue("0 are free" in UsbPort(functions, 7).refusal(folder)!!)
    }

    @Test fun `names are for people, and the first keyboard and mouse stay`() {
        assertEquals(listOf("Keyboard", "Absolute mouse", "Relative mouse", "Virtual drive", "Speakers and Microphone", "Camera", "Shared folder"), functions.map { it.title })
        assertEquals(listOf(keys, mouse), functions.filter { it.essential })
        // Some have just one mouse, of either kind, and some have them the other way round
        assertEquals(listOf(true, true, false), listOf(mouse.copy(description = "Relative Mouse"), mouse, second.copy(description = "Absolute Mouse")).map { it.essential })
        assertEquals("Extra Drive #1", UsbFunction("mass_storage.usb1", "Extra Drive #1", 2, true).title)
        assertEquals("acm.usb0", UsbFunction("acm.usb0", "", 3, true).title)
        assertTrue(usb.canSwitch(second)); assertFalse(usb.canSwitch(keys))
        state = KvmState()
        assertFalse("without a switch on PiKVM", usb.canSwitch(second))
    }

    @Test fun `on and off`() = runBlocking {
        usb.turn("uvc.usb0", false)
        usb.turn("ffs.usb0", true)
        usb.turn("ffs.usb0", true) // Is already
        assertEquals(listOf("-uvc.usb0", "+ffs.usb0"), did.toList())
    }

    @Test fun `never too much, and never without keyboard and mouse`() {
        assertTrue("needs 3 slots on PiKVM's USB port, and 1 is free" in fails { usb.turn("ffs.usb0", true) })
        assertTrue("has to stay on" in fails { usb.turn("hid.usb0", false) })
        assertTrue("has to stay on" in fails { usb.turn("hid.usb1", false) })
        assertTrue("doesn't have it" in fails { usb.turn("ncm.usb0", true) })
        addOn = false
        assertEquals(UsbControl.NO_ADD_ON, fails { usb.turn("uvc.usb0", false) })
        assertEquals("nothing was touched", emptyList<String>(), did.toList())
    }

    @Test fun `what the kernel refuses is taken out again`() = runBlocking {
        broken = setOf("ffs.usb0")
        usb.turn("uvc.usb0", false)
        val before = on()
        assertTrue("Everything else is on again" in fails { usb.turn("ffs.usb0", true) })
        assertEquals(before, on()); assertFalse(portOff)
        assertEquals(listOf("-uvc.usb0", "+ffs.usb0", "-ffs.usb0"), did.toList())
    }

    @Test fun `the mouse in use changes before it goes`() = runBlocking {
        fun using(output: String) { state = state.copy(hid = HidState(mouse = MouseState(outputs = Outputs(listOf("usb", "usb_rel"), output)))) }
        using("usb_rel"); usb.turn("hid.usb2", false)
        assertEquals(listOf("hid/set_params?mouse_output=usb", "-hid.usb2"), did.toList())
        did.clear(); functions = functions.map { if (it.name == "hid.usb2") it.copy(plugged = true) else it }
        using("usb"); usb.turn("hid.usb2", false)
        assertEquals("the other one is in use", listOf("-hid.usb2"), did.toList())
    }

    @Test fun `it is known what someone turned off`() {
        fun off(c: GpioChannel) = KvmState(gpio = GpioState(state = GpioIo(outputs = mapOf(KvmClient.CAMERA to c)))).isUnplugged(KvmClient.CAMERA)
        assertTrue(off(GpioChannel(online = true, state = false)))
        assertFalse(off(GpioChannel(online = true, state = true)))
        assertFalse("on its way", off(GpioChannel(online = true, busy = true)))
        assertFalse("not there", off(GpioChannel(online = false)))
        assertFalse("without the switch nobody knows", KvmState().isUnplugged(KvmClient.CAMERA))
    }

    @Test fun `the drive's own button counts too`() = runBlocking {
        assertTrue("Virtual drive needs 2 slots" in fails { client.startDrive() })
        assertEquals(emptyList<String>(), did.toList())
        usb.turn("uvc.usb0", false); client.startDrive()
        assertEquals(listOf("-uvc.usb0", "+mass_storage.usb0"), did.toList())
        functions = functions.map { if (it.name == "mass_storage.usb0") it.copy(plugged = false) else it }
    }

    @Test fun `a PiKVM without the add-on, or with one that is broken, starts the drive as ever`() = runBlocking {
        val answers = listOf(
            MockResponse(code = 404), MockResponse(code = 403), MockResponse(code = 500), MockResponse(code = 502), MockResponse(body = "<html>Sign in</html>"), MockResponse(body = "{}"), MockResponse(body = ""),
            MockResponse.Builder().code(200).body("late").headersDelay(30, java.util.concurrent.TimeUnit.SECONDS).build(),
        )
        for (a in answers) {
            did.clear(); instead = a; functions = listOf(keys, mouse, drive)
            client.startDrive()
            assertEquals("$a", listOf("+mass_storage.usb0"), did.toList())
        }
    }

    @Test fun `without the add-on too, a drive that the kernel refuses doesn't cost the keyboard`() = runBlocking {
        addOn = false; functions = listOf(keys, mouse, drive.copy(plugged = false)); broken = setOf("mass_storage.usb0")
        assertTrue("couldn't start the drive" in fails { client.startDrive() })
        assertEquals(listOf("+mass_storage.usb0", "-mass_storage.usb0"), did.toList())
        assertFalse(portOff)
    }
}
