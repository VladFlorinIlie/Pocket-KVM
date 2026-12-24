package dev.pocketkvm.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Message shapes taken from PiKVM's janus.js client and the uStreamer plugin's source. */
class JanusTest {
    private val got = ArrayList<JanusEvent>()
    private val janus = JanusClient(OkHttpClient(), Request.Builder().url("http://x/").build(), CoroutineScope(Dispatchers.Unconfined)) { got += it }
    private fun event(data: String, extra: String = "") =
        janus.receive("""{"janus":"event","session_id":1,"sender":2,"plugindata":{"plugin":"janus.plugin.ustreamer","data":$data}$extra}""")

    @Test fun `features with and without a camera request`() {
        event("""{"ustreamer":"event","result":{"status":"features","features":{"audio":true,"mic":true,"camera":{"enabled":true,"request":{"resolution":{"width":1920,"height":1080},"fps":30}},"ice":{"url":"stun:stun.l.google.com:19302"}}}}""")
        event("""{"ustreamer":"event","result":{"status":"features","features":{"audio":false,"mic":false,"camera":{"enabled":false},"ice":{"url":null}}}}""")
        assertEquals(CameraRequest(Resolution(1920, 1080), 30), (got[0] as JanusEvent.Features).features.camera.request)
        assertEquals(JanusFeatures(), (got[1] as JanusEvent.Features).features)
    }

    @Test fun `offer, camera and errors`() {
        event("""{"ustreamer":"event","result":{"status":"started"}}""", ""","jsep":{"type":"offer","sdp":"v=0"}""")
        event("""{"ustreamer":"event","result":{"status":"camera","camera":{"action":"online"}}}""")
        event("""{"ustreamer":"event","error_code":405,"error":"Not implemented"}""")
        assertEquals(listOf(JanusEvent.Offer("v=0"), JanusEvent.Camera("online"), JanusEvent.Error(405, "Not implemented")), got)
    }

    @Test fun `addresses arrive on their own, then a completed marker`() {
        janus.receive("""{"janus":"trickle","session_id":1,"sender":2,"candidate":{"sdpMid":"v","sdpMLineIndex":0,"candidate":"candidate:1 1 udp 2015363327 10.0.0.5 20012 typ host"}}""")
        janus.receive("""{"janus":"trickle","session_id":1,"sender":2,"candidate":{"completed":true}}""")
        assertEquals(listOf(JanusEvent.Candidate("v", 0, "candidate:1 1 udp 2015363327 10.0.0.5 20012 typ host")), got)
    }

    @Test fun `an address without the name of its media line still counts`() {
        janus.receive("""{"janus":"trickle","session_id":1,"sender":2,"candidate":{"sdpMLineIndex":0,"candidate":"candidate:1 1 udp 2015363327 10.0.0.5 20012 typ host"}}""")
        assertEquals(listOf(JanusEvent.Candidate(null, 0, "candidate:1 1 udp 2015363327 10.0.0.5 20012 typ host")), got)
    }

    /** As a cancellation it would end the video for good, without a word. */
    @Test fun `no answer is a failure, and not a cancellation`() {
        mockwebserver3.MockWebServer().use { server ->
            // Takes the connection, says nothing, and hangs up when the app does
            server.enqueue(mockwebserver3.MockResponse.Builder().webSocketUpgrade(object : okhttp3.WebSocketListener() {
                override fun onClosing(webSocket: okhttp3.WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            }).build())
            server.start()
            val http = OkHttpClient()
            val silent = JanusClient(http, Request.Builder().url(server.url("/")).build(), CoroutineScope(Dispatchers.Default), timeoutMs = 300) { got += it }
            try {
                kotlinx.coroutines.runBlocking { silent.open() }
                fail("It opened")
            } catch (e: java.io.IOException) {
                assertEquals("PiKVM's video service doesn't answer", e.message)
            } finally { silent.close() }
        }
    }

    @Test fun `noise is ignored`() {
        listOf("", "[]", "{}", """{"janus":"ack","transaction":"t9"}""", """{"janus":"webrtcup"}""", """{"janus":"event"}""").forEach(janus::receive)
        assertTrue(got.isEmpty())
    }
}
