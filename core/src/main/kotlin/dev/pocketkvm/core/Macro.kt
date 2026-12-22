package dev.pocketkvm.core

import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.addJsonObject
import kotlin.random.Random

sealed interface MacroStep {
    data class Wait(val ms: Long) : MacroStep
    data class RandomWait(val min: Long, val max: Long) : MacroStep
    data class Input(val event: HidEvent) : MacroStep
    data class RandomMove(val min: Int, val max: Int) : MacroStep
    data class Print(val text: String, val keymap: String? = null, val delayMs: Int? = null, val slow: Boolean? = null) : MacroStep
    data class Atx(val button: String) : MacroStep
    data class GpioSwitch(val channel: String, val on: Boolean) : MacroStep
    data class GpioPulse(val channel: String) : MacroStep
}

class MacroFormatException(message: String) : IllegalArgumentException(message)

/** A recording, in the same JSON format as the web UI's scripts so files work in both. */
data class Macro(val steps: List<MacroStep>) {
    /** Playing time; random waits count at their longest, as in the web UI. */
    val durationMs: Long
        get() = steps.sumOf { if (it is MacroStep.Wait) it.ms else if (it is MacroStep.RandomWait) it.max else 0L }

    fun toJson(): String = pretty.encodeToString(JsonArray.serializer(), JsonArray(steps.map(::encode)))

    companion object {
        private val pretty = Json { prettyPrint = true }

        private fun event(type: String, body: JsonObjectBuilder.() -> Unit) = buildJsonObject {
            put("event_type", type)
            putJsonObject("event", body)
        }

        private fun encode(s: MacroStep): JsonObject = when (s) {
            is MacroStep.Wait -> event("delay") { put("millis", s.ms) }
            is MacroStep.RandomWait -> event("delay_random") { putJsonObject("range") { put("min", s.min); put("max", s.max) } }
            is MacroStep.RandomMove -> event("mouse_move_random") { putJsonObject("range") { put("min", s.min); put("max", s.max) } }
            is MacroStep.Print -> event("print") {
                put("text", s.text)
                s.keymap?.let { put("keymap", it) }
                s.delayMs?.let { put("delay", it) }
                s.slow?.let { put("slow", it) }
            }
            is MacroStep.Atx -> event("atx_button") { put("button", s.button) }
            is MacroStep.GpioSwitch -> event("gpio_switch") { put("channel", s.channel); put("state", s.on) }
            is MacroStep.GpioPulse -> event("gpio_pulse") { put("channel", s.channel) }
            is MacroStep.Input -> when (val e = s.event) {
                is HidEvent.Key -> event("key") { put("key", e.code); put("state", e.down) }
                is HidEvent.Button -> event("mouse_button") { put("button", e.button.wire); put("state", e.down) }
                is HidEvent.Move -> event("mouse_move") { putJsonObject("to") { put("x", e.x); put("y", e.y) } }
                is HidEvent.Relative -> event("mouse_relative") {
                    putJsonArray("delta") { e.deltas.forEach { d -> addJsonObject { put("x", d.x); put("y", d.y) } } }
                    put("squash", e.squash)
                }
                is HidEvent.Wheel -> event("mouse_wheel") { putJsonObject("delta") { put("x", e.delta.x); put("y", e.delta.y) } }
            }
        }

        fun fromJson(text: String): Macro {
            val list = try {
                KvmJson.parseToJsonElement(text).jsonArray
            } catch (e: IllegalArgumentException) {
                throw MacroFormatException("This file is not a PiKVM script")
            }
            return Macro(list.mapIndexed { i, el ->
                try {
                    decode(el)
                } catch (e: MacroFormatException) {
                    throw MacroFormatException("Step ${i + 1}: ${e.message}")
                } catch (e: IllegalArgumentException) {
                    throw MacroFormatException("Step ${i + 1} is damaged")
                }
            })
        }

        private fun bad(what: String): Nothing = throw MacroFormatException(what)

        private fun decode(el: JsonElement): MacroStep {
            val type = el.jsonObject["event_type"]?.jsonPrimitive?.contentOrNull ?: bad("missing event type")
            val e = el.jsonObject["event"] as? JsonObject ?: bad("missing event")
            fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull ?: bad("missing \"$k\"")
            fun JsonObject.int(k: String) = this[k]?.jsonPrimitive?.intOrNull ?: bad("\"$k\" is not a number")
            fun JsonObject.long(k: String) = this[k]?.jsonPrimitive?.longOrNull?.takeIf { it >= 0 } ?: bad("\"$k\" is not a positive number")
            fun JsonObject.bool(k: String) = this[k]?.jsonPrimitive?.booleanOrNull ?: bad("\"$k\" is not true or false")
            fun JsonObject.delta() = Delta(int("x"), int("y"))
            fun range() = e["range"] as? JsonObject ?: bad("missing range")
            return when (type) {
                "delay" -> MacroStep.Wait(e.long("millis"))
                "delay_random" -> range().let { r ->
                    MacroStep.RandomWait(r.long("min"), r.long("max")).also { if (it.min > it.max) bad("range is upside down") }
                }
                "mouse_move_random" -> range().let { r ->
                    MacroStep.RandomMove(r.int("min"), r.int("max")).also { if (it.min > it.max) bad("range is upside down") }
                }
                "print" -> MacroStep.Print(
                    e.str("text"), e["keymap"]?.jsonPrimitive?.contentOrNull,
                    e["delay"]?.jsonPrimitive?.intOrNull, e["slow"]?.jsonPrimitive?.booleanOrNull,
                )
                "atx_button" -> MacroStep.Atx(e.str("button"))
                "gpio_switch" -> { // The web UI records "1"/"0" here although it only accepts true/false back
                    val s = e["state"]?.jsonPrimitive
                    MacroStep.GpioSwitch(e.str("channel"), s?.booleanOrNull ?: when (s?.contentOrNull) {
                        "1" -> true
                        "0" -> false
                        else -> bad("\"state\" is not true or false")
                    })
                }
                "gpio_pulse" -> MacroStep.GpioPulse(e.str("channel"))
                "key" -> {
                    val key = e.str("key")
                    if (key !in Keys.all) bad("unknown key \"$key\"")
                    MacroStep.Input(HidEvent.Key(key, e.bool("state")))
                }
                "mouse_button" -> {
                    val b = e.str("button")
                    MacroStep.Input(HidEvent.Button(MouseButton.fromWire(b) ?: bad("unknown mouse button \"$b\""), e.bool("state")))
                }
                "mouse_move" -> (e["to"] as? JsonObject ?: bad("missing target")).let { MacroStep.Input(HidEvent.Move(it.int("x"), it.int("y"))) }
                "mouse_relative" -> {
                    val d = e["delta"]
                    val deltas = if (d is JsonArray) d.map { it.jsonObject.delta() } else listOf((d as? JsonObject ?: bad("missing delta")).delta())
                    MacroStep.Input(HidEvent.Relative(deltas, e["squash"]?.jsonPrimitive?.booleanOrNull ?: false))
                }
                "mouse_wheel" -> MacroStep.Input(HidEvent.Wheel((e["delta"] as? JsonObject ?: bad("missing delta")).delta()))
                else -> bad("unknown action \"$type\"")
            }
        }
    }
}

/** Collects steps with the pauses between them. */
class MacroRecorder(private val now: () -> Long = System::currentTimeMillis) {
    private val steps = ArrayList<MacroStep>()
    private var last = 0L

    @Synchronized fun add(step: MacroStep) {
        val t = now()
        if (last != 0L) steps += MacroStep.Wait((t - last).coerceAtLeast(0))
        last = t
        steps += step
    }

    @Synchronized fun build(): Macro = Macro(steps.toList())
    val size: Int @Synchronized get() = steps.size
}

/** What a macro needs from the outside world while it plays. */
interface MacroHost {
    fun input(event: HidEvent)
    suspend fun print(step: MacroStep.Print)
    suspend fun atx(button: String)
    suspend fun gpioSwitch(channel: String, on: Boolean)
    suspend fun gpioPulse(channel: String)
}

/** Plays once, or until cancelled when [loop] is set. Whatever is still held at the end is released. */
suspend fun Macro.play(host: MacroHost, loop: Boolean = false, badLink: Boolean = false, onStep: (Int) -> Unit = {}) {
    val keys = LinkedHashSet<String>()
    val buttons = LinkedHashSet<MouseButton>()
    try {
        do {
            steps.forEachIndexed { i, step ->
                onStep(i)
                when (step) {
                    is MacroStep.Wait -> delay(step.ms)
                    is MacroStep.RandomWait -> delay(Random.nextLong(step.min, step.max + 1))
                    is MacroStep.RandomMove ->
                        host.input(HidEvent.Move(Random.nextInt(step.min, step.max + 1), Random.nextInt(step.min, step.max + 1)))
                    is MacroStep.Print -> host.print(step)
                    is MacroStep.Atx -> host.atx(step.button)
                    is MacroStep.GpioSwitch -> host.gpioSwitch(step.channel, step.on)
                    is MacroStep.GpioPulse -> host.gpioPulse(step.channel)
                    is MacroStep.Input -> {
                        when (val e = step.event) {
                            is HidEvent.Key -> if (e.down) keys += e.code else keys -= e.code
                            is HidEvent.Button -> if (e.down) buttons += e.button else buttons -= e.button
                            else -> {}
                        }
                        host.input(if (step.event is HidEvent.Key) step.event.copy(finish = badLink) else step.event)
                    }
                }
            }
            if (loop) delay(1) // Stay cancellable even when no step waits
        } while (loop && steps.isNotEmpty())
    } finally {
        keys.reversed().forEach { host.input(HidEvent.Key(it, false)) }
        buttons.forEach { host.input(HidEvent.Button(it, false)) }
    }
}
