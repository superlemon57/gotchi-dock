package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.gotchidock.Live
import io.github.gotchidock.R
import io.github.gotchidock.Saved
import io.github.gotchidock.link.Capture

@Composable
fun Captures(live: Live, saved: Saved, actions: Actions) {
    val pi = live.pis[saved.device?.id]
    val online = pi != null && !pi.plain
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var map by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(online, saved.device?.id) { if (online && live.captures == null) actions.loadCaptures(false) }
    val all = live.captures
    val selected = all?.firstOrNull { it.id == open }
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        when {
            selected != null -> {
                BackHandler { open = null }
                Detail(selected, saved, actions, online) { open = null }
            }
            all == null -> Empty(
                stringResource(
                    when {
                        pi?.plain == true -> R.string.captures_need_plugin
                        !online -> R.string.captures_offline
                        else -> R.string.loading
                    },
                ),
            )
            else -> Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.captures_count, live.capturesTotal),
                        Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    TextButton({ map = !map }) { Text(stringResource(if (map) R.string.show_list else R.string.show_map)) }
                }
                if (map) {
                    CaptureMap(all.filter { it.latitude != null }, saved, actions, Modifier.weight(1f)) { open = it.id }
                } else {
                    OutlinedTextField(
                        query, { query = it.take(60) },
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                        placeholder = { Text(stringResource(R.string.search_captures)) },
                        leadingIcon = { Glyph(R.drawable.ic_search, null) },
                        singleLine = true,
                        shape = MaterialTheme.shapes.extraLarge,
                    )
                    val found = remember(all, query) { all.filter { it.name.contains(query, ignoreCase = true) } }
                    if (found.isEmpty()) {
                        Empty(stringResource(if (query.isEmpty()) R.string.captures_none else R.string.search_none))
                    } else {
                        LazyColumn(Modifier.weight(1f).padding(top = 8.dp)) {
                            items(found, key = Capture::id) { capture ->
                                ListItem(
                                    supportingContent = { Text(dateTime(capture.time)) },
                                    trailingContent = if (capture.latitude == null) null else {
                                        { Glyph(R.drawable.ic_place, stringResource(R.string.has_position)) }
                                    },
                                    modifier = Modifier.animateItem().clickable { open = capture.id }.padding(horizontal = 8.dp),
                                ) { Text(capture.title(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                            if (all.size < live.capturesTotal) {
                                item {
                                    LaunchedEffect(all.size) { actions.loadCaptures(true) }
                                    Text(stringResource(R.string.loading), Modifier.padding(24.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** File names are `<network>_<12 hex digits>`. */
private fun Capture.title() = name.replace(Regex("_[0-9a-fA-F]{12}$"), "").ifEmpty { name }

private fun Capture.station() = Regex("_([0-9a-fA-F]{12})$").find(name)?.groupValues?.get(1)?.chunked(2)?.joinToString(":")

@Composable
fun Empty(text: String) = Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Detail(capture: Capture, saved: Saved, actions: Actions, online: Boolean, close: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    val size = android.text.format.Formatter.formatShortFileSize(LocalContext.current, capture.size)
    Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Back(close)
            Text(capture.title(), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Pair(R.string.capture_time, dateTime(capture.time)).Row()
        capture.station()?.let { Pair(R.string.capture_station, it).Row() }
        Pair(R.string.capture_size, size).Row()
        val lat = capture.latitude
        val lon = capture.longitude
        Pair(R.string.capture_position, if (lat == null || lon == null) stringResource(R.string.no_position) else "%.5f, %.5f".format(lat, lon)).Row()
        if (lat != null && saved.settings.mapTiles) CaptureMap(listOf(capture), saved, actions, Modifier.weight(1f, fill = false)) {}
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button({ actions.exportCapture(capture, capture.fileName()) }, enabled = online) { Text(stringResource(R.string.export)) }
            OutlinedButton({ asking = true }, enabled = online) { Text(stringResource(R.string.delete_from_pi)) }
        }
    }
    if (asking) {
        Confirm(
            stringResource(R.string.delete_question), stringResource(R.string.delete_detail), stringResource(R.string.delete),
            danger = true, dismiss = { asking = false },
        ) {
            actions.deleteCapture(capture)
            close()
        }
    }
}

@Composable
private fun Pair<Int, String>.Row() = Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(stringResource(first), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(second, style = MaterialTheme.typography.bodyLarge)
}

/** The name comes from a radio frame, so it is reduced before it becomes a file name. */
fun Capture.fileName() = name.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').take(60).ifEmpty { id } + extension
