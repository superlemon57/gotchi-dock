package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import io.github.gotchidock.link.WifiAp
import io.github.gotchidock.link.WifiScan
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class CaptureTab { HANDSHAKES, APS }

@Composable
fun Captures(live: Live, saved: Saved, actions: Actions) {
    val pi = live.pis[saved.device?.id]
    val online = pi != null && !pi.plain
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var map by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(CaptureTab.HANDSHAKES) }
    var seen by rememberSaveable { mutableStateOf(live.lastCapture?.id) }
    var channelMenu by remember { mutableStateOf(false) }
    var channelError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(online, saved.device?.id) { if (online && live.captures == null) actions.loadCaptures(false) }
    LaunchedEffect(online, saved.device?.id, tab, open) {
        if (online && tab == CaptureTab.APS && open == null) {
            while (true) {
                actions.scanWifi()
                delay(3000)
            }
        }
    }
    val all = live.captures
    val selected = all?.firstOrNull { it.id == open }
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        when {
            selected != null -> {
                BackHandler { open = null }
                Detail(selected, saved, actions, online) { open = null }
            }
            else -> Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (tab == CaptureTab.HANDSHAKES) stringResource(R.string.captures_count, live.capturesTotal)
                        else stringResource(R.string.aps_tab),
                        Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    if (tab == CaptureTab.HANDSHAKES) {
                        if (all != null) TextButton({ map = !map }) { Text(stringResource(if (map) R.string.show_list else R.string.show_map)) }
                        IconButton({ scope.launch { actions.loadCaptures(false) } }, enabled = online) {
                            Glyph(R.drawable.ic_refresh, stringResource(R.string.refresh))
                        }
                    } else {
                        IconButton({ scope.launch { actions.scanWifi() } }, enabled = online) {
                            Glyph(R.drawable.ic_refresh, stringResource(R.string.wifi_scan))
                        }
                    }
                }
                TabRow(selectedTabIndex = tab.ordinal) {
                    Tab(
                        tab == CaptureTab.HANDSHAKES,
                        { tab = CaptureTab.HANDSHAKES; query = ""; channelError = null },
                        icon = { Glyph(R.drawable.ic_link, null, Modifier.size(18.dp)) },
                        text = { Text(stringResource(R.string.captures_tab)) },
                    )
                    Tab(
                        tab == CaptureTab.APS,
                        { tab = CaptureTab.APS; query = ""; channelError = null },
                        icon = { Glyph(R.drawable.ic_wifi, null, Modifier.size(18.dp)) },
                        text = { Text(stringResource(R.string.aps_tab)) },
                    )
                }
                if (tab == CaptureTab.HANDSHAKES) {
                    Handshakes(live, saved, actions, all, open, map, query, { query = it }) { open = it }
                    val fresh = live.lastCapture
                    if (fresh != null && fresh.id != seen) {
                        Surface(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).clickable {
                                seen = fresh.id
                                open = fresh.id
                            },
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Glyph(R.drawable.ic_check, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSecondaryContainer)
                                Text(
                                    stringResource(R.string.new_capture, fresh.title()),
                                    Modifier.weight(1f).padding(horizontal = 12.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                IconButton({ seen = fresh.id }) { Glyph(R.drawable.ic_close, stringResource(R.string.cancel), Modifier.size(20.dp)) }
                            }
                        }
                    }
                } else {
                    Aps(
                        live, saved, online, pi?.plain == true, query, { query = it },
                        channelMenu, { channelMenu = it }, channelError, live.wifi,
                    ) { channel -> scope.launch { channelError = actions.setWifiChannel(channel) } }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.Handshakes(
    live: Live, saved: Saved, actions: Actions, all: List<Capture>?, open: String?, map: Boolean,
    query: String, changeQuery: (String) -> Unit, openCapture: (String) -> Unit,
) {
    if (all == null) {
        val pi = live.pis[saved.device?.id]
        val online = pi != null && !pi.plain
        Empty(
            stringResource(
                when {
                    pi?.plain == true -> R.string.captures_need_plugin
                    !online -> R.string.captures_offline
                    else -> R.string.loading
                },
            ),
        )
        return
    }
    if (map) {
        CaptureMap(all.filter { it.latitude != null }, saved, actions, Modifier.weight(1f).fillMaxWidth()) { openCapture(it.id) }
        return
    }
    OutlinedTextField(
        query, { changeQuery(it.take(60)) },
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        placeholder = { Text(stringResource(R.string.search_captures)) },
        leadingIcon = { Glyph(R.drawable.ic_search, null) },
        trailingIcon = if (query.isEmpty()) null else {
            { IconButton({ changeQuery("") }) { Glyph(R.drawable.ic_close, stringResource(R.string.close_search)) } }
        },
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
                    modifier = Modifier.animateItem().clickable { openCapture(capture.id) }.padding(horizontal = 8.dp),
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

@Composable
private fun ColumnScope.Aps(
    live: Live, saved: Saved, online: Boolean, plain: Boolean, query: String, changeQuery: (String) -> Unit,
    channelMenu: Boolean, menu: (Boolean) -> Unit, channelError: String?, scan: WifiScan?,
    chooseChannel: (Int) -> Unit,
) {
    if (!online) {
        Empty(stringResource(if (plain) R.string.captures_need_plugin else R.string.captures_offline))
        return
    }
    if (scan == null) {
        Empty(stringResource(R.string.loading))
        return
    }
    if (!scan.available) {
        Empty(stringResource(R.string.wifi_unavailable))
        return
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            query, { changeQuery(it.take(60)) },
            Modifier.weight(1f),
            placeholder = { Text(stringResource(R.string.search_captures)) },
            leadingIcon = { Glyph(R.drawable.ic_search, null) },
            trailingIcon = if (query.isEmpty()) null else {
                { IconButton({ changeQuery("") }) { Glyph(R.drawable.ic_close, stringResource(R.string.close_search)) } }
            },
            singleLine = true,
            shape = MaterialTheme.shapes.extraLarge,
        )
        Box {
            FilledTonalIconButton({ menu(true) }) {
                Glyph(
                    R.drawable.ic_lock,
                    stringResource(R.string.channel_lock),
                    tint = if (scan.channels.isNotEmpty()) MaterialTheme.colorScheme.primary else Color.Unspecified,
                )
            }
            val choices = remember(scan) { ((1..13) + scan.aps.map { it.channel } + scan.channels).filter { it in 1..253 }.distinct().sorted() }
            DropdownMenu(channelMenu, { menu(false) }) {
                DropdownMenuItem({ Text(stringResource(R.string.channel_auto)) }, {
                    menu(false)
                    chooseChannel(0)
                })
                choices.forEach { channel ->
                    DropdownMenuItem({ Text(stringResource(R.string.channel_value, channel)) }, {
                        menu(false)
                        chooseChannel(channel)
                    })
                }
            }
        }
    }
    if (channelError != null) {
        Text(
            stringResource(rogueMessage(channelError)),
            Modifier.padding(horizontal = 24.dp),
            color = MaterialTheme.colorScheme.error,
        )
    }
    val found = remember(scan.aps, query) { scan.aps.filter { it.name.contains(query, ignoreCase = true) } }
    if (found.isEmpty()) {
        Empty(
            when {
                query.isNotEmpty() -> stringResource(R.string.search_none)
                scan.running && scan.aps.isEmpty() -> stringResource(R.string.wifi_scanning)
                else -> stringResource(R.string.wifi_no_aps)
            },
        )
        return
    }
    LazyColumn(Modifier.weight(1f).padding(top = 4.dp)) {
        items(found, key = WifiAp::id) { ap -> ApRow(ap) }
    }
}

@Composable
private fun ApRow(ap: WifiAp) {
    val name = ap.name.ifBlank { stringResource(R.string.hidden_ssid) }
    val detail = listOf(
        stringResource(R.string.channel_value, ap.channel),
        stringResource(R.string.rssi_value, ap.rssi),
        stringResource(R.string.clients_value, ap.clients),
    ).joinToString(" · ")
    ListItem(
        leadingContent = {
            Glyph(if (ap.secure) R.drawable.ic_lock else R.drawable.ic_wifi, null, Modifier.size(20.dp))
        },
        headlineContent = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(detail) },
        trailingContent = if (ap.handshake) {
            { Glyph(R.drawable.ic_link, stringResource(R.string.rogue_handshake_yes), Modifier.size(20.dp), MaterialTheme.colorScheme.primary) }
        } else null,
        modifier = Modifier.padding(horizontal = 8.dp),
    )
}

/** File names are `<network>_<12 hex digits>`. */
fun Capture.title() = name.replace(Regex("_[0-9a-fA-F]{12}$"), "").ifEmpty { name }

private fun Capture.station() = Regex("_([0-9a-fA-F]{12})$").find(name)?.groupValues?.get(1)?.chunked(2)?.joinToString(":")

@Composable
fun Empty(text: String, modifier: Modifier = Modifier) = Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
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
