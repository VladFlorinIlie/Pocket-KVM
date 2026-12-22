package dev.pocketkvm.core

import okio.ByteString

object H264 {
    /**
     * The picture's size, from the header that comes with every keyframe, or null when there is none.
     * The computer can change its resolution at any moment, before PiKVM's state says so.
     */
    fun size(frame: ByteString): Resolution? {
        var i = 0
        while (i + 3 < frame.size) {
            if (frame[i].toInt() == 0 && frame[i + 1].toInt() == 0 && frame[i + 2].toInt() == 1) {
                when (frame[i + 3].toInt() and 31) {
                    7 -> return runCatching { parse(Bits(unescape(frame, i + 4))) }.getOrNull()
                    1, 5 -> return null // Picture data: headers would have come before it
                }
                i += 3
            } else i++
        }
        return null
    }

    /** Drops the 3 in 0 0 3, which only keeps start codes from appearing inside data. */
    private fun unescape(frame: ByteString, from: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var zeros = 0
        for (i in from until minOf(frame.size, from + 256)) {
            val b = frame[i].toInt() and 255
            if (zeros >= 2 && b <= 1) break // The next start code
            if (zeros >= 2 && b == 3) { zeros = 0; continue }
            zeros = if (b == 0) zeros + 1 else 0
            out.write(b)
        }
        return out.toByteArray()
    }

    private class Bits(private val data: ByteArray) {
        private var at = 0
        fun bit(): Int = (data[at shr 3].toInt() shr (7 - (at and 7)) and 1).also { at++ }
        fun skip(n: Int) { at += n }
        /** Exp-Golomb: as many zeros as bits follow the one. */
        fun number(): Int {
            var zeros = 0
            while (bit() == 0) check(++zeros < 32)
            var v = 1
            repeat(zeros) { v = v shl 1 or bit() }
            return v - 1
        }
        fun signed(): Int = number().let { if (it % 2 == 0) -it / 2 else (it + 1) / 2 }
    }

    private fun parse(b: Bits): Resolution {
        var profile = 0
        repeat(8) { profile = profile shl 1 or b.bit() }
        b.skip(16) // Constraints and level
        b.number() // Id
        var chroma = 1
        if (profile in HIGH) {
            chroma = b.number()
            if (chroma == 3) b.skip(1)
            b.number() // Bit depths
            b.number()
            b.skip(1)
            if (b.bit() == 1) repeat(if (chroma == 3) 12 else 8) { i -> if (b.bit() == 1) scalingList(b, if (i < 6) 16 else 64) }
        }
        b.number() // Frame number length
        when (b.number()) { // Picture order type
            0 -> b.number()
            1 -> { b.skip(1); b.number(); b.number(); repeat(b.number()) { b.number() } }
        }
        b.number() // Reference frames
        b.skip(1)
        var width = (b.number() + 1) * 16
        val rows = b.number() + 1
        val progressive = b.bit()
        if (progressive == 0) b.skip(1)
        var height = rows * 16 * (2 - progressive)
        b.skip(1)
        if (b.bit() == 1) { // Cropping, in units that depend on the colour format
            val x = if (chroma == 1 || chroma == 2) 2 else 1
            val y = (if (chroma == 1) 2 else 1) * (2 - progressive)
            width -= (b.number() + b.number()) * x
            height -= (b.number() + b.number()) * y
        }
        check(width in 16..16384 && height in 16..16384)
        return Resolution(width, height)
    }

    private fun scalingList(b: Bits, size: Int) {
        var last = 8
        var next = 8
        repeat(size) {
            if (next != 0) next = (last + b.signed() + 256) % 256
            if (next != 0) last = next
        }
    }

    private val HIGH = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)
}
