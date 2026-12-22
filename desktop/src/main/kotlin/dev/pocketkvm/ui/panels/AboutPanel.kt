package dev.pocketkvm.ui.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.pocketkvm.AppVersion
import dev.pocketkvm.data.AppFolder
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.ui.Group
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.Note
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

@Composable
private fun Fact(name: String, value: String?, color: Color = Ink.text) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(name, Modifier.width(112.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.soft)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

private val pretty = Json { prettyPrint = true }

@Composable
fun AboutPanel(kvm: Kvm) {
    val state by kvm.state.collectAsState()
    val info = state.info
    val h = info.health
    val t = h?.throttling
    GpioSwitchRow(kvm, "__v4_locator__", "Blink PiKVM's locator light")
    SelectionContainer {
        androidx.compose.foundation.layout.Column {
            Group("Health") {
                if (t?.raised("undervoltage") == true) Note("PiKVM isn't getting enough power. Check its power supply and cable.", color = if (t.flags["undervoltage"]!!.now) Ink.bad else Ink.warn)
                if (t?.raised("freq_capped") == true) Note("PiKVM is overheating and has slowed down.", color = if (t.flags["freq_capped"]!!.now) Ink.bad else Ink.warn)
                if (info.fan?.failed == true) Note("PiKVM's fan has a problem. The log has details.", color = Ink.bad)
                h?.temp?.forEach { (k, v) -> Fact("${k.uppercase()} temperature", v?.let { "%.0f °C".format(it) }) }
                Fact("CPU load", h?.cpu?.percent?.let { "%.0f%%".format(it) })
                Fact("Memory used", h?.mem?.percent?.let { "%.0f%%".format(it) })
                t?.flags?.toSortedMap()?.forEach { (k, f) ->
                    val past = f.past && !t.ignorePast
                    Fact(k.replace('_', ' ').replaceFirstChar(Char::uppercase), if (f.now) "Right now" else if (past) "Earlier" else "No", if (f.now) Ink.bad else if (past) Ink.warn else Ink.text)
                }
                val fan = info.fan
                if (fan?.monitored == true) fan.state?.let { f ->
                    Fact("Fan", (if (f.fan.ok) "OK" else "Failed") + ", ${f.fan.speed.toInt()}%" + if (f.hall.available) ", ${f.hall.rpm} rpm" else "", if (f.fan.ok) Ink.text else Ink.bad)
                }
            }
            Group("PiKVM") {
                Fact("Name", info.node?.host)
                val s = info.system
                Fact("Board", s?.platform?.base)
                Fact("Platform", s?.platform?.run { listOf(model, video, board).filter { it.isNotBlank() }.joinToString("-") })
                Fact("Serial", s?.platform?.serial)
                Fact("KVMD", s?.kvmd?.version)
                Fact("Streamer", s?.streamer?.run { "$version ($app)" })
                Fact("Streamer parts", s?.streamer?.features?.filterValues { it }?.keys?.sorted()?.joinToString(", "))
                Fact("Kernel", s?.kernel?.run { listOf(get("system"), get("release"), get("machine")).filterNotNull().joinToString(" ") })
                Fact("Viewers", state.clients.takeIf { it > 0 }?.toString())
                info.extras?.values?.filter { it.available && it.port > 0 }?.forEach { Fact(it.name, "On, port ${it.port}") }
            }
            val meta: JsonElement? = info.meta
            if (meta != null && meta !is JsonNull) Group("Server metadata") {
                Mono(pretty.encodeToString(JsonElement.serializer(), meta), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            Group("Pocket KVM") {
                Fact("Version", AppVersion.name)
                Fact("License", "GPL-3.0")
                Fact("Settings are in", AppFolder.path.toString())
                Note("An independent app. Not made or endorsed by the PiKVM project.")
            }
        }
    }
}
