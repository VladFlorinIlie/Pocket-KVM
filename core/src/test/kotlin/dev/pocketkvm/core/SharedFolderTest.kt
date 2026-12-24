package dev.pocketkvm.core

import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** What the app makes of PiKVM's answers. EndToEndTest does the same with the real web server. */
class SharedFolderTest {
    private val asked = CopyOnWriteArrayList<String>()
    private var answer: (RecordedRequest) -> MockResponse = { MockResponse(code = 404) }
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { asked += "${request.method} ${request.target}"; return answer(request) }
        }
        start()
    }
    private val client = KvmClient(server.url("/"))
    private val folder = client.folder
    @After fun stop() = server.close()

    @Test fun `a PiKVM without it, or with something else there, has none`() = runBlocking {
        for (r in listOf(MockResponse(code = 404), MockResponse(code = 502), MockResponse(body = "<html>Sign in</html>"), MockResponse(body = "{}"), MockResponse(body = "[]"))) {
            answer = { r }
            assertNull(folder.port()); assertNull(folder.list(listOf("a")))
        }
        answer = { MockResponse(code = 401) }
        assertThrows(KvmException::class.java) { runBlocking { folder.list() } }
        Unit
    }

    @Test fun `lists have folders first and any name`() = runBlocking {
        answer = { MockResponse(body = """{"items": [{"name": "b", "folder": false, "size": 5, "changed": 1709202030500}, {"name": ".env", "folder": false, "size": 1, "changed": 0}, {"name": "Z", "folder": true, "size": 60, "changed": 1}, {"name": "A", "folder": false, "size": 2, "changed": 1, "new": 1}], "size": 100, "free": 40}""") }
        val l = folder.list(listOf("a b", "c+d&e%41"))!!
        assertEquals(listOf("Z", ".env", "A", "b"), l.items.map { it.name })
        assertEquals(SharedItem("b", false, 5, Instant.ofEpochMilli(1709202030500)), l.items.last())
        assertEquals(100L to 40L, l.size to l.free)
        assertEquals("a b/c+d&e%41", server.url("/").resolve(asked.single().substringAfter(' '))!!.queryParameter("path"))
    }

    @Test fun `the order is always the same, whatever PiKVM sends first`() = runBlocking {
        val names = listOf("A", "AB", "Ab", "a", "aB", "b").sortedWith(String.CASE_INSENSITIVE_ORDER.thenBy { it })
        for (sent in listOf(names, names.reversed(), listOf("a", "Ab", "b", "aB", "A", "AB"))) {
            answer = { MockResponse(body = sent.joinToString(",", """{"items": [""", """], "size": 1, "free": 1}""") { """{"name": "$it", "folder": false, "size": 1, "changed": 1}""" }) }
            assertEquals(names, folder.list()!!.items.map { it.name })
        }
    }

    @Test fun `names go out so that they arrive as they are`() = runBlocking {
        answer = { MockResponse(code = 201) }
        folder.put(listOf("in here", "ș #1?%2F&+.txt"), 3, Instant.parse("2024-02-29T10:20:30.9Z"), { ByteArrayInputStream("abc".toByteArray()) }) {}
        val r = server.takeRequest()
        assertEquals(listOf("mtp-api", "files", "in here", "ș #1?%2F&+.txt"), r.url.pathSegments)
        assertEquals("Thu, 29 Feb 2024 10:20:30 GMT", r.headers["Date"]); assertEquals("abc", r.body!!.utf8())
    }

    @Test fun `what goes wrong is said in words`() {
        fun why(code: Int) = assertThrows(IOException::class.java) { answer = { MockResponse(code = code) }; runBlocking { folder.put(listOf("a"), 0, null, { ByteArrayInputStream(ByteArray(0)) }) {} } }.message!!
        assertTrue(why(500), "no room" in why(500)); assertTrue("no room" in why(507)); assertTrue("something else" in why(409))
        val e = assertThrows(IOException::class.java) { answer = { MockResponse(code = 201) }; runBlocking { folder.put(listOf("a"), 10, null, { ByteArrayInputStream(ByteArray(3)) }) {} } }
        assertTrue(e.message, "shorter" in e.message!!)
    }

    @Test fun `a file that changes on the way is refused`() = runBlocking {
        var n = 0
        answer = { MockResponse.Builder().code(200).apply { addHeader("Last-Modified", "Thu, 29 Feb 2024 10:20:${30 + n}  GMT".replace("  ", " ")) }.body("abc").build() }
        val out = ByteArrayOutputStream()
        assertEquals(Instant.parse("2024-02-29T10:20:30Z"), folder.get(listOf("a"), out) {})
        assertEquals("abc", out.toString())
        answer = { MockResponse.Builder().code(200).addHeader("Last-Modified", "Thu, 29 Feb 2024 10:20:${30 + n++} GMT").body("abc").build() }
        assertThrows(IOException::class.java) { runBlocking { folder.get(listOf("a"), ByteArrayOutputStream()) {} } }
        Unit
    }

    @Test fun `deleting what is gone, and making what is there, are no failures`() = runBlocking {
        folder.delete(listOf("a"), true)
        assertEquals("DELETE /mtp-api/files/a/", asked.single())
        answer = { if (it.method == "MKCOL") MockResponse(code = 405) else MockResponse(body = """{"items": [], "size": 1, "free": 1}""") }
        folder.makeFolder(listOf("a"))
        answer = { MockResponse(code = if (it.method == "MKCOL") 405 else 404) }
        assertThrows(KvmException::class.java) { runBlocking { folder.makeFolder(listOf("a")) } }
        Unit
    }
}
