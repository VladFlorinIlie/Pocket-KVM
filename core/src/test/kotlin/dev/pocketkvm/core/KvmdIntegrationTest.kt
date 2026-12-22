package dev.pocketkvm.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Runs against upstream kvmd, Janus and ttyd started by `testing/up.sh`. Skipped when they aren't there. */
class KvmdIntegrationTest {
    private val address = System.getenv("KVMD_TEST_URL")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var client: KvmClient
    private lateinit var session: KvmSession

    @Before fun connect() {
        assumeTrue("KVMD_TEST_URL is not set", address != null)
        client = KvmClient(parseDeviceUrl(address!!)!!)
        session = KvmSession(client, { Credentials("admin", "admin") }, scope)
        runBlocking {
            session.start()
            session.awaitOnline(10_000)
            assertEquals(Link.Online, session.link.value)
            session.state.await { it.hid != null && it.msd != null && it.gpio != null && it.switch != null && it.keymaps != null && it.streamer != null && it.info.extras != null }
            clearEvents()
        }
    }

    @After fun disconnect() {
        if (::session.isInitialized) session.stop()
        scope.cancel()
    }

    private suspend fun kotlinx.coroutines.flow.StateFlow<KvmState>.await(what: (KvmState) -> Boolean) = withTimeout(5000) { first(what) }

    private val plain = OkHttpClient()
    private suspend fun clearEvents() { plain.newCall(Request.Builder().url(client.url("api/test/events")).delete().build()).await().close() }
    private suspend fun events(count: Int): List<String> = withTimeout(5000) {
        while (true) {
            val body = plain.newCall(Request.Builder().url(client.url("api/test/events")).build()).await().use { it.body.string() }
            val list = KvmJson.parseToJsonElement(body).jsonObject["result"]!!.jsonObject["events"]!!.jsonArray
            if (list.size >= count) return@withTimeout list.map { e -> (e as JsonArray).joinToString(" ") { if (it is JsonArray || it !is kotlinx.serialization.json.JsonPrimitive) it.toString() else it.jsonPrimitive.content } }
            delay(20)
        }
        @Suppress("UNREACHABLE_CODE") emptyList()
    }

    @Test fun `host receives keys, buttons and movement as sent`() = runBlocking {
        val input = HidInput(scope, { InputOptions(mouseIntervalMs = 0) }) { session.send(it) }
        input.type("Hi")
        input.shortcut(listOf("ControlLeft", "AltLeft", "Delete"), stepMs = 1)
        input.moveTo(1f, 0f)
        input.click(MouseButton.RIGHT)
        input.scroll(0, -5)
        input.moveBy(200f, -3f)
        assertEquals(
            listOf(
                "key ShiftLeft true", "key KeyH true", "key KeyH false", "key ShiftLeft false", "key KeyI true", "key KeyI false",
                "key ControlLeft true", "key AltLeft true", "key Delete true", "key Delete false", "key AltLeft false", "key ControlLeft false",
                "move 32767 -32768", "button right true", "button right false", "wheel 0 -5", "rel 127 -3", "rel 73 0",
            ),
            events(18),
        )
    }

    @Test fun `every key name we can send is accepted`() = runBlocking {
        Keys.all.forEach { session.send(HidEvent.Key(it, true)); session.send(HidEvent.Key(it, false)) }
        assertEquals(Keys.all.flatMap { listOf("key $it true", "key $it false") }, events(Keys.all.size * 2))
    }

    @Test fun `bad link mode releases on the server`() = runBlocking {
        session.send(HidEvent.Key("KeyA", true, finish = true))
        assertEquals(listOf("key KeyA true", "key KeyA false"), events(2))
    }

    @Test fun `paste goes through a host keymap`() = runBlocking {
        assertTrue("de" in session.state.value.keymaps!!.available)
        client.print("zß", keymap = "de")
        // On a German keyboard z sits on the US Y key and ß on the minus key
        assertEquals(listOf("key KeyY true", "key KeyY false", "key Minus true", "key Minus false"), events(4))
    }

    @Test fun `mouse mode and jiggler round trip`() = runBlocking {
        client.setHidParams(mouse = "usb_rel")
        session.state.await { !it.hid!!.mouse.absolute }
        client.setHidParams(mouse = "usb", jiggler = true)
        session.state.await { it.hid!!.mouse.absolute && it.hid!!.jiggler.active }
        client.setHidParams(jiggler = false)
        client.setHidConnected(false)
        session.state.await { it.hid!!.connected == false }
        client.setHidConnected(true)
        client.resetHid()
    }

    @Test fun `drive - upload, select, connect, download, delete`() = runBlocking {
        val data = ByteArray(300_000) { (it * 7).toByte() }
        val name = "test ünit & co.img"
        var last = 0L
        client.uploadImage(name, data.size.toLong(), "", { data.inputStream() }) { last = it }
        assertEquals(data.size.toLong(), last)
        val s = session.state.await { it.msd!!.storage.images.containsKey(name) && it.msd!!.drive.image?.name == name }
        assertTrue(s.msd!!.storage.images[name]!!.writable)
        client.setCdrom(false)
        client.setWritable(true)
        session.state.await { it.msd!!.drive.rw }
        client.setDriveConnected(true)
        session.state.await { it.msd!!.drive.connected }
        val refused = assertThrows(KvmException::class.java) { runBlocking { client.selectImage("") } }
        assertEquals(400, refused.status)
        assertFalse("server's own words expected: ${refused.message}", refused.message!!.startsWith("HTTP"))
        client.setDriveConnected(false)
        val out = ByteArrayOutputStream()
        client.downloadImage(name, out) { _, _ -> }
        assertArrayEquals(data, out.toByteArray())
        client.removeImage(name)
        session.state.await { name !in it.msd!!.storage.images }
        client.setCdrom(true)
        Unit
    }

    @Test fun `remote image keeps the password out of the address`() = runBlocking {
        client.bindRemote("smb://nas/iso/x.iso", "vlad", "s3cr=t&", verify = false)
        assertEquals("""msd_remote smb://nas/iso/x.iso {"passwd":"s3cr=t&","user":"vlad","verify":"false"}""", events(1).single())
        assertEquals("smb", session.state.await { it.msd!!.drive.image != null }.msd!!.drive.image!!.proto)
        client.selectImage("")
    }

    @Test fun `PiKVM downloads an image itself and reports a failure`() = runBlocking {
        val e = runCatching { client.uploadFromUrl("http://127.0.0.1:1/nope.iso", "") { _, _ -> } }.exceptionOrNull()
        assertTrue("got $e", e is KvmException && e.status == 400)
    }

    @Test fun `gpio and power`() = runBlocking {
        client.gpioSwitch("lamp", true)
        session.state.await { it.gpio!!.state.outputs["lamp"]!!.state }
        client.gpioSwitch("lamp", false)
        client.gpioPulse("door")
        assertTrue(session.state.value.gpio!!.model.scheme.outputs.containsKey("__wol__"))
        client.atxClick("reset")
        assertEquals("atx reset", events(1).single())
    }

    @Test fun `switch ports`() = runBlocking {
        assertEquals(4, session.state.value.switch!!.model.ports.size)
        client.switchPort(1)
        session.state.await { it.switch!!.summary.activePort == 1 }
        client.switchBeacon(true, port = 2)
        session.state.await { it.switch!!.beacons.ports[2] }
        client.switchBeacon(false, port = 2)
        client.switchPortParams(3, "Rack 4", "default", dummy = true, delays = ClickDelays(1.5, 6.0, 0.5))
        session.state.await { it.switch!!.model.ports[3].name == "Rack 4" }
        client.switchAtxClick(3, "power_long")
        client.switchColor("active", SwitchColor(1, 2, 3, 4, 5))
        client.switchColor("active", null)
        client.createEdid("Mine", "00FFFFFFFFFFFF00" + "00".repeat(248))
        session.state.await { it.switch!!.edids.all.size == 2 }
        client.removeEdid(session.state.value.switch!!.edids.all.keys.first { it != "default" })
        client.switchPort(0)
    }

    @Test fun `stream settings, snapshot and text recognition`() = runBlocking {
        client.setStreamParams(bitrate = 3000, gop = 0)
        session.state.await { it.streamer!!.applied?.bitrate == 3000 && it.streamer!!.applied?.gop == 0 }
        client.setStreamParams(bitrate = 5000, gop = 30)
        assertEquals(0xFF.toByte(), client.snapshot()[0])
        assertTrue(client.snapshot(320).size < client.snapshot().size)
        assertTrue(session.state.value.ocr!!.enabled)
        val text = client.ocr(listOf("eng"), 724, 380, 1100, 430)
        assertTrue(text, "Last run finished 12 minutes ago" in text)
    }

    @Test fun `log follows`() = runBlocking {
        val lines = withTimeout(8000) { client.log().take(22).toList() }
        assertTrue(lines[0], "Started kvmd" in lines[0])
        assertTrue("tick" in lines[21])
    }

    @Test fun `direct video starts with a keyframe`() = runBlocking {
        val video = DirectVideo(client)
        val got = CompletableDeferred<Unit>()
        var frames = 0
        val job = scope.launch {
            video.run { data, key ->
                if (frames++ == 0) {
                    assertTrue(key)
                    assertEquals("00000001", data.substring(0, 4).hex())
                }
                if (frames == 10) got.complete(Unit)
            }
        }
        withTimeout(8000) { got.await() }
        job.cancel()
    }

    @Test fun `mjpeg yields whole images`() = runBlocking {
        val got = CompletableDeferred<ByteArray>()
        val job = scope.launch { Mjpeg.run(client) { got.complete(it) } }
        val img = withTimeout(5000) { got.await() }
        assertEquals("FFD8", "%02X%02X".format(img[0], img[1]))
        assertEquals("FFD9", "%02X%02X".format(img[img.size - 2], img[img.size - 1]))
        job.cancel()
    }

    @Test fun `janus offers what the features promise`() = runBlocking {
        val features = CompletableDeferred<JanusFeatures>()
        val offer = CompletableDeferred<String>()
        val address = CompletableDeferred<JanusEvent.Candidate>()
        val janus = JanusClient(client.patient, client.request("janus/ws"), scope) {
            if (it is JanusEvent.Features) features.complete(it.features)
            if (it is JanusEvent.Offer) offer.complete(it.sdp)
            if (it is JanusEvent.Candidate) address.complete(it)
        }
        janus.open()
        janus.requestFeatures()
        val f = withTimeout(5000) { features.await() }
        assertTrue("$f", f.audio && f.mic && f.camera.enabled && f.ice.url!!.startsWith("stun:"))
        janus.watch(audio = true, mic = true, camera = false, orientation = 0)
        val sdp = withTimeout(5000) { offer.await() }
        assertTrue(sdp, "H264/90000" in sdp && "opus/48000/2" in sdp.lowercase())
        assertEquals("audio is two-way, video is not", listOf("sendonly", "sendrecv"), Regex("a=(sendonly|sendrecv)").findAll(sdp).map { it.groupValues[1] }.toList())
        // Janus has nothing to connect to unless we answer, but it announces its own addresses right away
        val c = withTimeout(5000) { address.await() }
        // When busy, it does so before it knows the name of the media line, and gives only the number
        assertTrue("$c", c.sdp.startsWith("candidate:") && (c.mid ?: "v") == "v" && c.index == 0)
        janus.close()
    }

    @Test fun `terminal runs a command`() = runBlocking {
        val term = TerminalSocket(client, session.state.value.terminalPath!!)
        val out = StringBuffer()
        val job = scope.launch { term.run(80, 24, { out.append(it.decodeToString()) }, {}) }
        withTimeout(8000) {
            while ("$" !in out && "#" !in out) delay(50)
            term.input("echo $((6*7))\n".toByteArray())
            while ("\r42\r" !in out) delay(50)
        }
        job.cancel()
    }

    @Test fun `reconnects by itself and signs in again`() = runBlocking {
        client.logout()
        plain.newCall(Request.Builder().url(client.url("api/test/drop")).post(ByteArray(0).toRequestBody()).build()).await().close()
        withTimeout(10_000) { session.link.first { it is Link.Retrying || it == Link.Connecting } }
        assertTrue(session.awaitOnline(10_000))
        withTimeout(5000) { session.state.first { it.hid?.online == true } }
        Unit
    }

    @Test fun `wrong password asks for the user and does not hammer the server`() = runBlocking {
        val s = KvmSession(KvmClient(client.base), { Credentials("admin", "nope") }, scope)
        s.start()
        val link = withTimeout(5000) { s.link.first { it is Link.NeedsLogin } } as Link.NeedsLogin
        assertTrue(link.message!!.startsWith("Wrong"))
        delay(1500)
        assertEquals(link, s.link.value)
        s.stop()
    }

    @Test fun `saved login token is reused without the password`() = runBlocking {
        val again = KvmClient(client.base).apply { cookies.token = client.cookies.token }
        val s = KvmSession(again, { Credentials("", "") }, scope)
        s.start()
        assertTrue(s.awaitOnline(5000))
        s.stop()
    }

    @Test fun `self-signed certificate - refuse, trust, connect`() = runBlocking {
        val tls = parseDeviceUrl(System.getenv("KVMD_TEST_TLS_URL") ?: "https://localhost:8443")!!
        val s = KvmSession(KvmClient(tls), { Credentials("admin", "admin") }, scope)
        s.start()
        val trust = withTimeout(5000) { s.link.first { it is Link.NeedsTrust } } as Link.NeedsTrust
        s.stop()
        val t = KvmSession(KvmClient(tls, trust.problem.fingerprint), { Credentials("admin", "admin") }, scope)
        t.start()
        assertTrue("${t.link.value}", t.awaitOnline(8000))
        t.stop()
    }
}
