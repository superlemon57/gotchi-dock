package io.github.gotchidock.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import io.github.gotchidock.Level
import io.github.gotchidock.Live
import io.github.gotchidock.LogBuffer
import io.github.gotchidock.LogLine
import io.github.gotchidock.R
import io.github.gotchidock.Saved
import kotlinx.coroutines.launch

private val SOURCES = listOf("pwnagotchi" to R.string.source_pwnagotchi, "bettercap" to R.string.source_bettercap, "system" to R.string.source_system)
private val LEVELS = listOf(Level.DEBUG to R.string.level_all, Level.INFO to R.string.level_info, Level.WARNING to R.string.level_warning, Level.ERROR to R.string.level_error)

@Composable
fun Logs(live: Live, saved: Saved, actions: Actions) {
    val pi = live.pis[saved.device?.id]
    var source by rememberSaveable { mutableStateOf("pwnagotchi") }
    var level by rememberSaveable { mutableStateOf(Level.DEBUG) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var wrap by rememberSaveable { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    var held by remember { mutableStateOf<List<LogLine>?>(null) }

    // Streams only while visible: the Pi stops reading its log as soon as the screen is left.
    LifecycleStartEffect(source, pi != null) {
        if (pi != null) actions.watchLogs(source)
        onStopOrDispose { actions.watchLogs(null) }
    }
    val all = held ?: live.logs
    val lines = remember(all, level, query) {
        all.filter { (it.level == Level.NOTE || it.level >= level) && (query.isEmpty() || it.text.contains(query, ignoreCase = true)) }
    }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var follow by rememberSaveable { mutableStateOf(true) }
    val atEnd by remember { derivedStateOf { !list.canScrollForward } }
    LaunchedEffect(list.isScrollInProgress, atEnd) {
        if (list.isScrollInProgress && !atEnd && list.lastScrolledBackward) follow = false else if (atEnd) follow = true
    }
    LaunchedEffect(lines.lastOrNull()?.id, follow) { if (follow && lines.isNotEmpty()) list.scrollToItem(lines.lastIndex) }

    Screen(
        stringResource(R.string.logs),
        actions = {
            BarButton(
                if (searching) R.drawable.ic_close else R.drawable.ic_search,
                stringResource(if (searching) R.string.close_search else R.string.search),
            ) { searching = !searching; if (!searching) query = "" }
            BarButton(
                if (held == null) R.drawable.ic_pause else R.drawable.ic_play,
                stringResource(if (held == null) R.string.pause else R.string.resume), active = held != null,
            ) { held = if (held == null) live.logs else null }
            Box {
                BarButton(R.drawable.ic_more, stringResource(R.string.more)) { menu = true }
                DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.large) {
                    DropdownMenuItem({ Text(stringResource(if (wrap) R.string.wrap_off else R.string.wrap_on)) }, { wrap = !wrap; menu = false }, leadingIcon = { Glyph(R.drawable.ic_logs, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.export)) }, { exporting = true; menu = false }, leadingIcon = { Glyph(R.drawable.ic_download, null) }, enabled = lines.isNotEmpty())
                }
            }
        },
        floating = {
            if (!follow && lines.isNotEmpty()) {
                ExtendedFloatingActionButton({ follow = true; scope.launch { list.scrollToItem(lines.lastIndex) } }) {
                    Glyph(R.drawable.ic_down, null)
                    Text(stringResource(R.string.latest), Modifier.padding(start = 8.dp))
                }
            }
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).padding(horizontal = EDGE), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice(
                SOURCES.map { (key, label) -> Option(key, stringResource(label), enabled = pi?.plain != true || key == "pwnagotchi") },
                source, Modifier.padding(top = 8.dp),
            ) { source = it; held = null; follow = true }
            if (searching) SearchField(query, stringResource(R.string.search_logs), limit = 100) { query = it }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LEVELS.forEach { (value, label) -> FilterChip(level == value, { level = value }, { Text(stringResource(label)) }) }
            }
            if (lines.isEmpty()) {
                when {
                    pi == null && all.isEmpty() -> Empty(stringResource(R.string.logs_offline))
                    all.isNotEmpty() -> Empty(stringResource(R.string.search_none), mood = Mood.SAD)
                    else -> Empty(stringResource(R.string.logs_waiting), mood = Mood.LOOKING)
                }
                return@Column
            }
            Surface(Modifier.weight(1f).padding(bottom = 8.dp), BLOCK, MaterialTheme.colorScheme.surfaceBright) {
                SelectionContainer {
                    val sideways = rememberScrollState()
                    LazyColumn(
                        Modifier.fillMaxSize().then(if (wrap) Modifier else Modifier.horizontalScroll(sideways)),
                        state = list,
                        contentPadding = PaddingValues(16.dp),
                    ) {
                        items(lines, key = LogLine::id, contentType = { it.level }) { LogRow(it, wrap) }
                    }
                }
            }
        }
    }
    if (exporting) {
        fun export(mask: Boolean) {
            exporting = false
            actions.exportText("$source.log", lines.joinToString("\n") { "${it.time} ${it.level} ${if (mask) LogBuffer.mask(it.text) else it.text}" })
        }
        AlertDialog(
            onDismissRequest = { exporting = false },
            title = { Text(stringResource(R.string.export_logs)) },
            text = { Text(stringResource(R.string.export_logs_detail)) },
            confirmButton = { TextButton({ export(true) }) { Text(stringResource(R.string.export_masked)) } },
            dismissButton = { TextButton({ export(false) }) { Text(stringResource(R.string.export_full)) } },
        )
    }
}

@Composable
private fun LogRow(line: LogLine, wrap: Boolean) {
    val colors = MaterialTheme.colorScheme
    val tint: Color = when (line.level) {
        Level.ERROR -> colors.error
        Level.WARNING -> colors.tertiary
        Level.NOTE -> colors.primary
        Level.DEBUG -> colors.onSurfaceVariant
        Level.INFO -> colors.onSurface
    }
    Text(
        buildAnnotatedString {
            if (line.time.isNotEmpty()) withStyle(SpanStyle(color = colors.onSurfaceVariant)) { append(line.time + " ") }
            append(line.text)
        },
        Modifier.padding(vertical = 2.dp),
        color = tint,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        softWrap = wrap,
    )
}
