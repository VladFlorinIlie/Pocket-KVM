package dev.pocketkvm.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** User preferences that shape how input is sent. */
data class InputOptions(
    val muted: Boolean = false,
    /** "Bad link mode": the server releases each key by itself, so a dropped packet can't leave it stuck. */
    val badLink: Boolean = false,
    val swapCtrlCaps: Boolean = false,
    val syncCaps: Boolean = false,
    /** Key that starts a shortcut typed one key at a time on a hardware keyboard; empty turns it off. */
    val magicKey: String = "ControlRight",
    val mouseIntervalMs: Long = 10,
    val sensitivity: Float = 1f,
    val squash: Boolean = true,
    val reverseScrollY: Boolean = false,
    val reverseScrollX: Boolean = false,
)

enum class Latch { ONE_SHOT, LOCKED }

/**
 * Turns key and pointer actions into [HidEvent]s: sticky modifiers, typed text, the shortcut key,
 * and mouse moves merged to one packet per polling interval.
 */
class HidInput(
    private val scope: CoroutineScope,
    private val options: () -> InputOptions,
    private val capsLed: () -> Boolean? = { null },
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sink: (HidEvent) -> Unit,
) {
    /** Called for each event, muted or not, in the form the web UI records. */
    @Volatile var recorder: ((HidEvent) -> Unit)? = null

    private val _latches = MutableStateFlow<Map<String, Latch>>(emptyMap())
    val latches: StateFlow<Map<String, Latch>> = _latches

    /** Keys collected after the shortcut key was pressed, or null when no shortcut is being typed. */
    private val _magic = MutableStateFlow<List<String>?>(null)
    val magic: StateFlow<List<String>?> = _magic

    private val lock = Any()
    private val heldKeys = LinkedHashSet<String>()
    private val heldButtons = LinkedHashSet<MouseButton>()

    // ---- Keyboard -------------------------------------------------------------------------------

    /** On-screen key: goes down or up exactly as touched, and consumes one-shot modifiers. */
    fun key(code: String, down: Boolean) {
        sendKey(remap(code), down, allowFinish = true)
        if (!down && code !in Keys.modifiers) consumeOneShots()
    }

    fun tap(code: String) {
        key(code, true)
        key(code, false)
    }

    /** Cycles a sticky modifier: off → held for one key → held until tapped again. */
    fun latch(code: String, lock: Boolean = false) {
        val next = when (_latches.value[code]) {
            null -> if (lock) Latch.LOCKED else Latch.ONE_SHOT
            Latch.ONE_SHOT -> if (lock) Latch.LOCKED else null
            Latch.LOCKED -> null
        }
        val was = _latches.value.containsKey(code)
        _latches.update { if (next == null) it - code else it + (code to next) }
        if (next != null && !was) sendKey(remap(code), true, allowFinish = false)
        if (next == null && was) sendKey(remap(code), false, allowFinish = false)
    }

    private fun consumeOneShots() {
        val oneShots = _latches.value.filterValues { it == Latch.ONE_SHOT }.keys
        if (oneShots.isEmpty()) return
        _latches.update { it - oneShots }
        oneShots.reversed().forEach { sendKey(remap(it), false, allowFinish = false) }
    }

    /**
     * Types [text] as US-layout keystrokes and returns the characters that layout does not have,
     * so the caller can send them through PiKVM's own keymaps instead.
     */
    fun type(text: String): String {
        val missing = StringBuilder()
        for (c in text) {
            val stroke = Keys.forChar(c)
            if (stroke == null) {
                missing.append(c)
                continue
            }
            val shiftHeld = "ShiftLeft" in _latches.value || "ShiftRight" in _latches.value
            val addShift = stroke.shift && !shiftHeld
            if (addShift) sendKey("ShiftLeft", true, allowFinish = false)
            sendKey(stroke.code, true, allowFinish = true)
            sendKey(stroke.code, false, allowFinish = true)
            if (addShift) sendKey("ShiftLeft", false, allowFinish = false)
            consumeOneShots()
        }
        return missing.toString()
    }

    /** Presses the keys in order, then releases them in reverse. */
    suspend fun shortcut(codes: List<String>, stepMs: Long = 50) {
        val pressed = ArrayDeque<String>()
        try {
            for (c in codes) {
                sendKey(c, true, allowFinish = false)
                pressed.addFirst(c)
                delay(stepMs)
            }
        } finally {
            // Also runs when cancelled half-way, so no key is ever left down.
            pressed.forEach { sendKey(it, false, allowFinish = false) }
        }
    }

    private var capsSyncedAt = Long.MIN_VALUE / 2
    private var magicDown = false
    private var magicAt = 0L
    private var magicFired = false
    private val magicMods = ArrayList<String>()

    /** Key from a physical keyboard, where the shortcut key and Caps Lock sync apply. */
    fun hardwareKey(rawCode: String, down: Boolean, capsOn: Boolean? = null) {
        val o = options()
        if (rawCode == "CapsLock") capsSyncedAt = now()
        val led = capsLed()
        if (o.syncCaps && down && rawCode != "CapsLock" && capsOn != null && led != null && capsOn != led &&
            now() - capsSyncedAt > 1500
        ) {
            capsSyncedAt = now()
            sendKey("CapsLock", true, allowFinish = false)
            sendKey("CapsLock", false, allowFinish = false)
        }
        val code = remap(rawCode)
        if (o.magicKey.isNotEmpty() && code == o.magicKey) return magicKey(down)
        if (_magic.value == null) return sendKey(code, down, allowFinish = true)
        if (code in Keys.modifiers) {
            if (down && code !in magicMods) {
                magicMods += code
                _magic.value = magicMods.toList()
                sendKey(code, true, allowFinish = false)
            }
            return
        }
        sendKey(code, down, allowFinish = false)
        if (down) {
            magicFired = true
            _magic.value = magicMods + code
        } else if (!magicDown) {
            endMagic()
        }
    }

    private fun magicKey(down: Boolean) {
        magicDown = down
        if (down) {
            if (_magic.value == null) {
                magicFired = false
                _magic.value = emptyList()
            } else if (now() - magicAt < 250) {
                endMagic() // Double press cancels
            }
            magicAt = now()
        } else if (magicFired) {
            endMagic()
        }
    }

    private fun endMagic() {
        magicMods.asReversed().forEach { sendKey(it, false, allowFinish = false) }
        magicMods.clear()
        magicFired = false
        _magic.value = null
    }

    private fun remap(code: String): String =
        if (!options().swapCtrlCaps) code else when (code) {
            "ControlLeft" -> "CapsLock"
            "CapsLock" -> "ControlLeft"
            else -> code
        }

    private fun sendKey(code: String, down: Boolean, allowFinish: Boolean) {
        synchronized(lock) { if (down) heldKeys += code else heldKeys -= code }
        emit(HidEvent.Key(code, down, finish = allowFinish && options().badLink))
    }

    // ---- Mouse ----------------------------------------------------------------------------------

    private var pendingAbs: HidEvent.Move? = null
    private val pendingRel = ArrayList<Delta>()
    private var restX = 0f
    private var restY = 0f
    private var lastFlush = Long.MIN_VALUE / 2
    private var flushJob: Job? = null

    fun moveTo(fx: Float, fy: Float) {
        synchronized(lock) { pendingAbs = HidProtocol.absolute(fx, fy) }
        scheduleFlush()
    }

    fun moveBy(dx: Float, dy: Float) {
        synchronized(lock) {
            val sens = options().sensitivity
            restX += dx * sens
            restY += dy * sens
            var x = restX.toInt()
            var y = restY.toInt()
            if (x == 0 && y == 0) return
            restX -= x
            restY -= y
            while (x != 0 || y != 0) {
                val step = Delta(x.coerceIn(-127, 127), y.coerceIn(-127, 127))
                pendingRel += step
                x -= step.x
                y -= step.y
            }
        }
        scheduleFlush()
    }

    private fun scheduleFlush() {
        val interval = options().mouseIntervalMs
        val wait = synchronized(lock) {
            val due = lastFlush + interval - now()
            if (due > 0 && flushJob?.isActive == true) return
            due
        }
        if (wait <= 0) return flushMoves()
        flushJob = scope.launch {
            delay(wait)
            flushMoves()
        }
    }

    private fun flushMoves() {
        val out = ArrayList<HidEvent>(2)
        synchronized(lock) {
            pendingAbs?.let { out += it }
            pendingAbs = null
            if (pendingRel.isNotEmpty()) {
                if (options().squash) {
                    out += HidEvent.Relative(pendingRel.toList(), squash = true)
                } else {
                    pendingRel.forEach { out += HidEvent.Relative(listOf(it), squash = false) }
                }
                pendingRel.clear()
            }
            lastFlush = now()
        }
        out.forEach(::emit)
    }

    fun button(button: MouseButton, down: Boolean) {
        flushMoves() // The click must land where the pointer already is
        synchronized(lock) { if (down) heldButtons += button else heldButtons -= button }
        emit(HidEvent.Button(button, down))
        if (!down) consumeOneShots()
    }

    fun click(button: MouseButton) {
        button(button, true)
        button(button, false)
    }

    /** Scrolls by wheel notches; positive follows a finger moving right or down. */
    fun scroll(x: Int, y: Int) {
        val o = options()
        val dx = if (o.reverseScrollX) -x else x
        val dy = if (o.reverseScrollY) -y else y
        if (dx != 0 || dy != 0) emit(HidEvent.Wheel(Delta(dx.coerceIn(-127, 127), dy.coerceIn(-127, 127))))
    }

    // ---------------------------------------------------------------------------------------------

    /** Lets go of everything. Called when the app loses focus, so nothing stays pressed on the host. */
    fun releaseAll() {
        endMagic()
        _latches.value = emptyMap()
        val (keys, buttons) = synchronized(lock) { heldKeys.toList() to heldButtons.toList() }
        keys.reversed().forEach { sendKey(it, false, allowFinish = false) }
        buttons.forEach { button(it, false) }
    }

    private fun emit(e: HidEvent) {
        if (!options().muted) sink(e)
        recorder?.invoke(if (e is HidEvent.Key) e.copy(finish = false) else e)
    }
}
