package dev.pocketkvm.core

/** An input event. The JSON form is shared with the web UI's macro files, the binary form goes over the socket. */
sealed interface HidEvent {
    data class Key(val code: String, val down: Boolean, val finish: Boolean = false) : HidEvent
    data class Button(val button: MouseButton, val down: Boolean) : HidEvent
    data class Move(val x: Int, val y: Int) : HidEvent
    data class Relative(val deltas: List<Delta>, val squash: Boolean) : HidEvent
    data class Wheel(val delta: Delta) : HidEvent
}

data class Delta(val x: Int, val y: Int)

enum class MouseButton(val wire: String) {
    LEFT("left"), MIDDLE("middle"), RIGHT("right"), BACK("up"), FORWARD("down");

    companion object {
        fun fromWire(s: String): MouseButton? = entries.firstOrNull { it.wire == s }
    }
}

/** Encoder for the compact binary messages accepted by kvmd's `/api/ws`. */
object HidProtocol {
    val PING: ByteArray = byteArrayOf(0)
    const val PONG: Int = 255
    const val MAX_DELTA: Int = 127

    fun encode(e: HidEvent): ByteArray = when (e) {
        is HidEvent.Key -> byteArrayOf(1, ((if (e.down) 1 else 0) or (if (e.finish) 2 else 0)).toByte()) +
            e.code.toByteArray(Charsets.US_ASCII)
        is HidEvent.Button -> byteArrayOf(2, if (e.down) 1 else 0) + e.button.wire.toByteArray(Charsets.US_ASCII)
        is HidEvent.Move -> {
            val x = e.x.coerceIn(-32768, 32767)
            val y = e.y.coerceIn(-32768, 32767)
            byteArrayOf(3, (x shr 8).toByte(), x.toByte(), (y shr 8).toByte(), y.toByte())
        }
        is HidEvent.Relative -> deltas(4, e.deltas, e.squash)
        is HidEvent.Wheel -> deltas(5, listOf(e.delta), false)
    }

    private fun deltas(op: Int, deltas: List<Delta>, squash: Boolean): ByteArray {
        val out = ByteArray(2 + deltas.size * 2)
        out[0] = op.toByte()
        out[1] = if (squash) 1 else 0
        deltas.forEachIndexed { i, d ->
            out[2 + i * 2] = d.x.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
            out[3 + i * 2] = d.y.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
        }
        return out
    }

    /** Maps a position inside the picture (0..1) to the absolute mouse range. */
    fun absolute(fx: Float, fy: Float): HidEvent.Move {
        fun map(f: Float) = Math.round(-32768 + f.coerceIn(0f, 1f) * 65535.0).toInt().coerceIn(-32768, 32767)
        return HidEvent.Move(map(fx), map(fy))
    }
}
