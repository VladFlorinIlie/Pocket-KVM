package dev.pocketkvm.core

import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StateReducerTest {
    private val r = StateReducer()
    private var s = KvmState()
    private fun ev(type: String, json: String) { s = r.reduce(s, type, KvmJson.parseToJsonElement(json).jsonObject) }

    @Test fun `partial hid updates keep the rest`() {
        ev("hid", """{"enabled":true,"online":true,"busy":false,"connected":null,"keyboard":{"online":true,"leds":{"caps":false,"num":true}},"mouse":{"online":true,"absolute":true,"outputs":{"available":["usb","usb_rel"],"active":"usb"}}}""")
        ev("hid", """{"keyboard":{"leds":{"caps":true,"num":false,"scroll":false}}}""")
        ev("hid", """{"mouse":{"absolute":false,"outputs":{"available":["usb","usb_rel"],"active":"usb_rel"}}}""")
        assertTrue(s.hid!!.keyboard.online && s.hid!!.keyboard.leds.caps)
        assertFalse(s.hid!!.mouse.absolute)
        assertTrue(s.hid!!.mouse.online)
        assertNull(s.hid!!.connected)
    }

    @Test fun `deleted images disappear and an offline drive keeps its list`() {
        ev("msd", """{"enabled":true,"online":true,"busy":false,"drive":{"image":null,"connected":false,"cdrom":true,"rw":false},"storage":{"images":{"a.iso":{"name":"a.iso","size":1},"b.iso":{"name":"b.iso","size":2}},"parts":{"":{"size":10,"free":5}},"uploading":null,"downloading":null}}""")
        ev("msd", """{"storage":{"images":{"b.iso":{"name":"b.iso","size":2}}}}""")
        assertEquals(setOf("b.iso"), s.msd!!.storage.images.keys)
        assertEquals(5L, s.msd!!.storage.parts[""]!!.free)
        ev("msd", """{"online":false,"drive":null,"storage":null}""")
        assertFalse(s.msd!!.online)
        assertEquals(1, s.msd!!.storage.images.size)
    }

    @Test fun `gpio channels update one by one, a new model starts over`() {
        val model = """{"scheme":{"inputs":{},"outputs":{"r":{"switch":true,"pulse":{"delay":0.5}}}},"view":{"header":{"title":[{"type":"label","text":"X"}]},"table":[[{"type":"output","channel":"r","text":"Go","confirm":true}],null]}}"""
        ev("gpio", """{"model":$model,"state":{"inputs":{"i":{"online":true,"state":false}},"outputs":{"r":{"online":true,"state":false,"busy":false}}}}""")
        ev("gpio", """{"state":{"outputs":{"r":{"online":true,"state":true,"busy":true}}}}""")
        assertTrue(s.gpio!!.state.outputs["r"]!!.state)
        assertTrue(s.gpio!!.state.inputs["i"]!!.online)
        assertNull(s.gpio!!.model.view.table[1])
        ev("gpio", """{"model":$model,"state":{"inputs":{},"outputs":{}}}""")
        assertTrue(s.gpio!!.state.inputs.isEmpty())
    }

    @Test fun `info arrives in pieces`() {
        ev("info", """{"node":{"host":"attic"}}""")
        ev("info", """{"health":{"temp":{"cpu":null},"cpu":{"percent":null},"mem":{"percent":3.5},"throttling":null}}""")
        ev("info", """{"extras":{"webterm":{"path":"extras/webterm/ttyd","enabled":false,"started":true}}}""")
        assertEquals("attic", s.info.node!!.host)
        assertEquals("extras/webterm/ttyd", s.terminalPath)
        assertEquals(3.5, s.info.health!!.mem.percent!!, 0.0)
    }

    @Test fun `throttling ignores the past when told to`() {
        val past = mapOf("undervoltage" to NowPast(now = false, past = true))
        assertTrue(Throttling(past, ignorePast = false).raised("undervoltage"))
        assertFalse(Throttling(past, ignorePast = true).raised("undervoltage"))
    }

    @Test fun `streamer going away is visible and unknown shapes are survived`() {
        ev("streamer", """{"features":{"h264":true,"quality":true},"limits":{"desired_fps":{"min":0,"max":70}},"streamer":{"source":{"online":true,"resolution":{"width":1920,"height":1080}}},"applied":{"h264_gop":30}}""")
        ev("streamer", """{"streamer":null}""")
        assertNull(s.streamer!!.streamer)
        assertEquals(70, s.streamer!!.limits.fps.max)
        val before = s
        ev("streamer", """{"features":"surprise"}""")
        ev("brand_new_subsystem", """{"x":1}""")
        assertEquals(before, s)
    }

    @Test fun `switch hides the built-in ATX`() {
        ev("atx", """{"enabled":true,"busy":false,"leds":{"power":true,"hdd":false}}""")
        assertTrue(s.hasAtx)
        ev("switch", """{"model":{"units":[],"ports":[{"id":"1"}]},"summary":{"active_port":0}}""")
        assertFalse(s.hasAtx)
        assertEquals("FF8000:BF:00FA", SwitchColor(255, 128, 0, 191, 250).wire())
    }
}

class DeviceUrlTest {
    @Test fun `accepts what people type`() {
        assertEquals("https://pikvm/", parseDeviceUrl("pikvm").toString())
        assertEquals("https://10.0.0.5:8443/", parseDeviceUrl(" 10.0.0.5:8443 ").toString())
        assertEquals("http://pikvm.local/", parseDeviceUrl("http://pikvm.local").toString())
        assertEquals("https://h/kvm1/", parseDeviceUrl("https://h/kvm1/kvm/?x=1#y").toString())
        assertEquals("https://h/", parseDeviceUrl("https://h/login/").toString())
        assertEquals("https://[fd7a::1]/", parseDeviceUrl("[fd7a::1]").toString())
        assertNull(parseDeviceUrl(""))
        assertNull(parseDeviceUrl("not a host"))
    }
}
