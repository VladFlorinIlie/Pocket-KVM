package dev.pocketkvm.core

import okio.ByteString
import okio.ByteString.Companion.decodeHex
import org.junit.Assert.assertEquals
import org.junit.Test

class H264Test {
    private fun keyframe(sps: String): ByteString = "00000001 09f0 00000001 $sps 00000001 68ce3c80 000001 6588".replace(" ", "").decodeHex()

    /** Headers made by x264. */
    @Test fun `size of real streams`() {
        assertEquals(Resolution(1280, 720), H264.size(keyframe("6742c01fda014016ec044000000300400000030283c60ca8")))
        assertEquals("cropped from 1088 rows, High profile", Resolution(1920, 1080), H264.size(keyframe("67640028acd940780227e5c044000003000400000300283c60c658")))
        assertEquals("cropped width, Main profile", Resolution(1366, 768), H264.size(keyframe("674d4020eca02b030f3780880000030008000003005078c18cb0")))
        assertEquals("upright", Resolution(720, 1280), H264.size(keyframe("6742c01fda02d0286c044000000300400000030283c60ca8")))
    }

    @Test fun `frames without a header or with a broken one`() {
        assertEquals(null, H264.size("0000000161e00100".decodeHex()))
        assertEquals(null, H264.size("000000016742".decodeHex()))
        assertEquals(null, H264.size(ByteString.EMPTY))
    }
}
