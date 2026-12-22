package dev.pocketkvm.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
}
