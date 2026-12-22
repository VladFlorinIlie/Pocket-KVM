package dev.pocketkvm.ui.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.Bar
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.LocalFiles
import dev.pocketkvm.ui.copyText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
fun FullScreen(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Ink.ground)) {
        Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            actions()
        }
        content()
    }
}

@Composable
fun LogScreen(kvm: Kvm, back: () -> Unit, initial: List<String> = emptyList()) {
    val files = LocalFiles.current
    val lines = remember { mutableStateListOf<String>().apply { addAll(initial) } }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) {
        while (true) {
            try {
                lines.clear()
                lines.addAll(initial)
                kvm.client.log().collect { lines.add(it); if (lines.size > 5000) lines.removeRange(0, 500) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lines.add("(${e.message})")
            }
            delay(3000)
        }
    }
    // Follows new lines unless the reader has scrolled up
    val atEnd by remember { derivedStateOf { !list.canScrollForward } }
    LaunchedEffect(lines.size) { if (atEnd && lines.isNotEmpty()) list.scrollToItem(lines.lastIndex) }
    FullScreen("Log", back, {
        Act("Copy all") { copyText(lines.joinToString("\n")); kvm.notice("Log copied") }
        Act("Save", Modifier.padding(end = 8.dp)) { files.save("Save the log", "pikvm-log.txt") { it.writeText(lines.joinToString("\n")) } }
    }) {
        Box(Modifier.fillMaxSize()) {
            SelectionContainer {
                LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(12.dp, 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    items(lines) { l ->
                        Text(
                            l, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp,
                            color = when { "ERROR" in l || "CRITICAL" in l -> Ink.bad; "WARN" in l -> Ink.warn; else -> Ink.text },
                        )
                    }
                }
            }
            Bar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd))
        }
    }
}
