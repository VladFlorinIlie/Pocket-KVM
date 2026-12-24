package dev.pocketkvm.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** How connections begin and end. */
class SocketTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun stop() { scope.cancel(); server.close() }

    private fun serve(listener: WebSocketListener, waitSeconds: Long = 0) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.headers["Upgrade"] == null) MockResponse(body = """{"ok":true,"result":{}}""")
                else MockResponse.Builder().webSocketUpgrade(listener).headersDelay(waitSeconds, TimeUnit.SECONDS).build()
        }
        server.start()
    }

    @Test fun `USB is reconnected only when the computer has to look again`() = runBlocking {
        val switched = LinkedBlockingQueue<String>()
        val sockets = LinkedBlockingQueue<WebSocket>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if ("gpio/switch" in request.target) switched += request.target.substringAfter("state=")
                return if (request.headers["Upgrade"] == null) MockResponse(body = """{"ok":true,"result":{}}""")
                else MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                }).build()
            }
        }
        server.start()
        val client = KvmClient(server.url("/"))
        val s = KvmSession(client, { Credentials("a", "b") }, scope)
        s.start()
        assertTrue(s.awaitOnline(5000))
        var socket = sockets.poll(5, TimeUnit.SECONDS)!!
        suspend fun plug(cd: Boolean): Int { switched.clear(); client.plugDriveIn(cd, "usb"); return switched.size }
        /** Someone changes the drive elsewhere. */
        fun elsewhere(connected: Boolean, cd: Boolean) {
            socket.send("""{"event_type":"msd","event":{"online":true,"drive":{"image":null,"connected":$connected,"cdrom":$cd,"rw":false}}}""")
            runBlocking { withTimeout(5000) { while (s.state.value.msd?.drive?.run { this.connected == connected && cdrom == cd } != true) delay(10) } }
        }
        assertEquals("not known yet", 2, plug(false))
        elsewhere(true, false)
        assertEquals("a stick again", 0, plug(false))
        elsewhere(false, true)
        assertEquals("chosen elsewhere, but never plugged in", 0, plug(false))
        assertEquals("a CD now", 2, plug(true))
        elsewhere(true, false)
        assertEquals("a stick was plugged in from the phone meanwhile", 2, plug(true))
        elsewhere(true, true)
        assertEquals(0, plug(true))
        // PiKVM restarts
        socket.close(1001, null)
        socket = sockets.poll(15, TimeUnit.SECONDS)!!
        assertTrue(s.awaitOnline(5000))
        assertEquals("after a new connection", 2, plug(true))
        s.stop()
    }

    @Test fun `keys let go at the last moment still arrive`() = runBlocking {
        server.start()
        val client = KvmClient(server.url("/"))
        repeat(20) {
            val seen = LinkedBlockingQueue<Any>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) =
                    if (request.headers["Upgrade"] == null) MockResponse(body = """{"ok":true,"result":{}}""")
                    else MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) { if (bytes[0].toInt() != HidProtocol.PING[0].toInt()) seen += bytes }
                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { seen += code; webSocket.close(code, null) }
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { seen += "broken off" }
                    }).build()
            }
            val s = KvmSession(client, { Credentials("a", "b") }, scope)
            s.start()
            assertTrue(s.awaitOnline(5000))
            val events = listOf(HidEvent.Key("ShiftLeft", false), HidEvent.Key("KeyA", false), HidEvent.Button(MouseButton.LEFT, false))
            events.forEach { e -> assertTrue(s.send(e)) }
            s.stop()
            val end = (0..events.size).map { seen.poll(5, TimeUnit.SECONDS) }
            assertEquals(events.map { e -> HidProtocol.encode(e).toByteString() } + 1000, end)
        }
    }

    @Test fun `direct video survives a slow start`() = runBlocking {
        val started = CountDownLatch(1)
        serve(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"event_type":"media","event":{"video":{"h264":{}}}}""") }
            override fun onMessage(webSocket: WebSocket, text: String) { if ("start" in text) webSocket.send(byteArrayOf(1, 1, 0, 0, 0, 1).toByteString()) }
        }, waitSeconds = 9)
        val job = scope.launch { DirectVideo(KvmClient(server.url("/"))).run { _, _ -> started.countDown() } }
        assertTrue("no picture", started.await(15, TimeUnit.SECONDS))
        job.cancel()
    }

    @Test fun `the USB cable is always plugged in again`() = runBlocking {
        val switched = LinkedBlockingQueue<String>()
        var off = MockResponse.Builder().body("""{"ok":true,"result":{}}""").headersDelay(1, TimeUnit.SECONDS).build()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val state = request.url.queryParameter("state") ?: return MockResponse(body = """{"ok":true,"result":{}}""")
                switched += state
                return if (state == "0") off else MockResponse(body = """{"ok":true,"result":{}}""")
            }
        }
        server.start()
        val client = KvmClient(server.url("/"))
        val job = scope.launch { client.plugDriveIn(false, "usb") }
        assertEquals("0", switched.poll(5, TimeUnit.SECONDS))
        job.cancel() // While PiKVM is turning it off
        assertEquals("1", switched.poll(6, TimeUnit.SECONDS))
        job.join()
        off = MockResponse(code = 502) // Its answer got lost
        assertTrue(runCatching { client.plugDriveIn(true, "usb") }.isFailure)
        assertEquals(listOf("0", "1"), switched.toList())
    }
}
