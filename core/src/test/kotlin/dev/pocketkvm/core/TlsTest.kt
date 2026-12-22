package dev.pocketkvm.core

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress

class TlsTest {
    private val server = MockWebServer()
    @After fun stop() = server.close()

    private fun serve(cert: HeldCertificate) {
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory())
        repeat(3) { server.enqueue(MockResponse(body = "{}")) }
        server.start()
    }

    // The name deliberately does not match "localhost": PiKVM's certificate never matches either
    private val cert = HeldCertificate.Builder().commonName("pikvm").build()

    private fun check(pin: String?) = runBlocking { KvmClient(server.url("/"), pin).checkAuth() }

    @Test fun `unknown certificate is refused with its fingerprint`() {
        serve(cert)
        val e = assertThrows(UntrustedCertificateException::class.java) { check(null) }
        assertEquals(cert.certificate.sha256(), e.fingerprint)
        assertFalse(e.changed)
        assertEquals("nothing may be sent before trust", 0, server.requestCount)
    }

    @Test fun `accepted certificate works at any address`() {
        serve(cert)
        check(cert.certificate.sha256())
    }

    @Test fun `a different certificate is flagged as changed`() {
        serve(cert)
        val other = HeldCertificate.Builder().commonName("pikvm").build().certificate.sha256()
        assertTrue(assertThrows(UntrustedCertificateException::class.java) { check(other) }.changed)
    }

    /** Names like pikvm.local often have an IPv4 and an IPv6 address, and PiKVM may answer on only one of them. */
    @Test fun `unknown certificate is noticed when another address refuses`() {
        serve(cert)
        val open = InetAddress.getByName(server.hostName)
        val refuses = InetAddress.getByName("127.0.0.2")
        for (addresses in listOf(listOf(refuses, open), listOf(open, refuses))) {
            val http = OkHttpClient.Builder().dns { addresses }
            val e = assertThrows(UntrustedCertificateException::class.java) { runBlocking { KvmClient(server.url("/"), null, http).checkAuth() } }
            assertEquals(cert.certificate.sha256(), e.fingerprint)
        }
    }

    @Test fun `nested failures are searched without going in circles`() {
        val buried = UntrustedCertificateException("AA", "pikvm", false)
        val a = IOException("a", IOException("b").apply { addSuppressed(IOException(buried)) })
        assertSame(buried, a.unwrapped())
        val x = IOException("x")
        x.addSuppressed(IOException("y", x))
        assertSame("nothing to find", x, x.unwrapped())
    }

    @Test fun `login cookie never goes to another host`() {
        val c = DeviceCookies(parseDeviceUrl("pikvm")!!)
        c.token = "secret"
        assertEquals("secret", c.loadForRequest(parseDeviceUrl("pikvm")!!).single().value)
        assertTrue(c.loadForRequest(parseDeviceUrl("evil.example")!!).isEmpty())
    }
}
