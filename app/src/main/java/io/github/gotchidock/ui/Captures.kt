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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import io.github.gotchidock.link.ConvertResult
import io.github.gotchidock.link.NetworkKind
import io.github.gotchidock.link.Station
import io.github.gotchidock.link.WifiAp
import io.github.gotchidock.link.WifiScan
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class CaptureTab { HANDSHAKES, APS }

fun kindIcon(kind: NetworkKind?) = when (kind) {
    NetworkKind.HOTSPOT -> R.drawable.ic_hotspot
    NetworkKind.OPEN -> R.drawable.ic_public
    NetworkKind.SECURE -> R.drawable.ic_lock
    NetworkKind.ENTERPRISE -> R.drawable.ic_business
    NetworkKind.HIDDEN -> R.drawable.ic_hidden
    null -> R.drawable.ic_wifi
}

fun kindLabel(kind: NetworkKind?) = when (kind) {
    NetworkKind.HOTSPOT -> R.string.kind_hotspot
    NetworkKind.OPEN -> R.string.kind_open
    NetworkKind.SECURE -> R.string.kind_secure
    NetworkKind.ENTERPRISE -> R.string.kind_enterprise
    NetworkKind.HIDDEN -> R.string.kind_hidden
    null -> R.string.kind_unknown
}

@Composable
fun Captures(live: Live, saved: Saved, actions: Actions) {
    val pi = live.pis[saved.device?.id]
    val online = pi != null && !pi.plain
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var openAp by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var map by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf<NetworkKind?>(null) }
    var tab by rememberSaveable { mutableStateOf(CaptureTab.HANDSHAKES) }
    var seen by rememberSaveable { mutableStateOf(live.lastCapture?.id) }
    var channelMenu by remember { mutableStateOf(false) }
    var channelError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(online, saved.device?.id) { if (online && live.captures == null) actions.loadCaptures(false) }
    LaunchedEffect(online, saved.device?.id, tab, openAp) {
        if (online && tab == CaptureTab.APS) {
            while (true) {
                actions.scanWifi()
                delay(3000)
            }
        }
    }
    val all = live.captures
    val selected = all?.firstOrNull { it.id == open }
    val selectedAp = live.wifi?.aps?.firstOrNull { it.id == openAp }
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        when {
            selected != null -> {
                BackHandler { open = null }
                Detail(selected, saved, actions, online, live.convertAvailable) { open = null }
            }
            selectedAp != null -> {
                BackHandler { openAp = null }
                ApDetail(selectedAp, { scope.launch { channelError = actions.setWifiChannel(it) } }, channelError) { openAp = null }
            }
            else -> Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (tab == CaptureTab.HANDSHAKES) stringResource(R.string.captures_count, live.capturesTotal)
                        else stringResource(R.string.aps_tab),
                        Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    if (tab == CaptureTab.HANDSHAKES && all != null) {
                        IconButton({ map = !map }) {
                            Glyph(
                                if (map) R.drawable.ic_list else R.drawable.ic_map,
                                stringResource(if (map) R.string.show_list else R.string.show_map),
                            )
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
                    Handshakes(live, saved, actions, all, map, query, { query = it }, filter, { filter = it }) { open = it }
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
                        channelMenu, { channelMenu = it }, channelError, live.wifi, actions,
                        { channel -> scope.launch { channelError = actions.setWifiChannel(channel) } },
                    ) { openAp = it }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.Handshakes(
    live: Live, saved: Saved, actions: Actions, all: List<Capture>?, map: Boolean,
    query: String, changeQuery: (String) -> Unit, filter: NetworkKind?, changeFilter: (NetworkKind?) -> Unit,
    openCapture: (String) -> Unit,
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
    val kinds = remember(all) { NetworkKind.entries.filter { k -> all.any { it.kind == k } } }
    if (kinds.size > 1) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            kinds.forEach { kind ->
                FilterChip(
                    filter == kind,
                    { changeFilter(if (filter == kind) null else kind) },
                    { Text(stringResource(kindLabel(kind))) },
                    leadingIcon = { Glyph(kindIcon(kind), null, Modifier.size(18.dp)) },
                )
            }
        }
    }
    val found = remember(all, query, filter) {
        all.filter { (filter == null || it.kind == filter) && it.name.contains(query, ignoreCase = true) }
    }
    if (found.isEmpty()) {
        Empty(stringResource(if (query.isEmpty() && filter == null) R.string.captures_none else R.string.search_none))
    } else {
        val online = live.pis[saved.device?.id].let { it != null && !it.plain }
        Refreshable(Modifier.weight(1f), online = online, refresh = { actions.loadCaptures(false) }) {
            LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
                items(found, key = Capture::id) { capture ->
                    ListItem(
                        leadingContent = { Glyph(kindIcon(capture.kind), stringResource(kindLabel(capture.kind)), Modifier.size(24.dp)) },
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
}

@Composable
private fun ColumnScope.Aps(
    live: Live, saved: Saved, online: Boolean, plain: Boolean, query: String, changeQuery: (String) -> Unit,
    channelMenu: Boolean, menu: (Boolean) -> Unit, channelError: String?, scan: WifiScan?, actions: Actions,
    chooseChannel: (Int) -> Unit, openAp: (String) -> Unit,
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
    Refreshable(Modifier.weight(1f), online = true, refresh = { actions.scanWifi() }) {
        LazyColumn(Modifier.fillMaxSize().padding(top = 4.dp)) {
            items(found, key = WifiAp::id) { ap -> ApRow(ap) { openAp(ap.id) } }
        }
    }
}

/** Wraps a list with pull-to-refresh. The lambda runs once per pull. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun Refreshable(modifier: Modifier, online: Boolean, refresh: suspend () -> Unit, content: @Composable () -> Unit) {
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    PullToRefreshBox(
        refreshing,
        {
            if (online) scope.launch {
                refreshing = true
                refresh()
                refreshing = false
            }
        },
        modifier,
    ) { content() }
}

@Composable
private fun ApRow(ap: WifiAp, open: () -> Unit) {
    val name = ap.name.ifBlank { stringResource(R.string.hidden_ssid) }
    val detail = listOf(
        stringResource(R.string.channel_value, ap.channel),
        stringResource(R.string.rssi_value, ap.rssi),
        stringResource(R.string.clients_value, ap.clients),
    ).joinToString(" · ")
    ListItem(
        leadingContent = {
            Glyph(if (ap.secure) R.drawable.ic_lock else R.drawable.ic_public, null, Modifier.size(20.dp))
        },
        headlineContent = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(detail) },
        trailingContent = if (ap.handshake) {
            { Glyph(R.drawable.ic_link, stringResource(R.string.rogue_handshake_yes), Modifier.size(20.dp), MaterialTheme.colorScheme.primary) }
        } else null,
        modifier = Modifier.clickable(onClick = open).padding(horizontal = 8.dp),
    )
}

@Composable
private fun ApDetail(ap: WifiAp, chooseChannel: (Int) -> Unit, channelError: String?, close: () -> Unit) {
    Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Back(close)
            Glyph(if (ap.secure) R.drawable.ic_lock else R.drawable.ic_public, null, Modifier.size(24.dp))
            Text(
                ap.name.ifBlank { stringResource(R.string.hidden_ssid) },
                Modifier.padding(start = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            InfoTag(R.drawable.ic_wifi, stringResource(R.string.channel_value, ap.channel))
            InfoTag(null, stringResource(R.string.rssi_value, ap.rssi))
            InfoTag(R.drawable.ic_list, stringResource(R.string.clients_value, ap.clients))
            if (ap.handshake) InfoTag(R.drawable.ic_link, stringResource(R.string.rogue_handshake_yes), MaterialTheme.colorScheme.primary)
        }
        FilledTonalButton({ chooseChannel(ap.channel) }) {
            Glyph(R.drawable.ic_lock, null, Modifier.size(18.dp))
            Text(stringResource(R.string.lock_to_channel, ap.channel), Modifier.padding(start = 8.dp))
        }
        if (channelError != null) Text(stringResource(rogueMessage(channelError)), color = MaterialTheme.colorScheme.error)
        Heading(stringResource(R.string.clients))
        if (ap.stations.isEmpty()) {
            Text(stringResource(R.string.no_clients), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(ap.stations, key = Station::id) { s -> StationRow(s) }
            }
        }
    }
}

@Composable
private fun StationRow(station: Station) = ListItem(
    leadingContent = { Glyph(R.drawable.ic_link, null, Modifier.size(20.dp)) },
    headlineContent = { Text(station.vendor.ifBlank { stringResource(R.string.unknown_vendor) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    trailingContent = station.rssi?.let { { Text(stringResource(R.string.rssi_value, it)) } },
    modifier = Modifier.padding(horizontal = 4.dp),
)

@Composable
private fun InfoTag(icon: Int?, text: String, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Surface(
    shape = MaterialTheme.shapes.small,
    color = MaterialTheme.colorScheme.surfaceContainerHighest,
) {
    Row(
        Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Glyph(icon, null, Modifier.size(16.dp), tint)
        Text(text, style = MaterialTheme.typography.labelMedium, color = tint)
    }
}

/** File names are `<network>_<12 hex digits>`. */
fun Capture.title() = name.replace(Regex("_[0-9a-fA-F]{12}$"), "").ifEmpty { name }

private fun Capture.station() = Regex("_([0-9a-fA-F]{12})$").find(name)?.groupValues?.get(1)?.chunked(2)?.joinToString(":")

@Composable
fun Empty(text: String, modifier: Modifier = Modifier) = Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Detail(capture: Capture, saved: Saved, actions: Actions, online: Boolean, convert: Boolean, close: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    var converting by remember { mutableStateOf(false) }
    var converted by remember { mutableStateOf<ConvertResult.Ok?>(null) }
    var convertError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val size = android.text.format.Formatter.formatShortFileSize(LocalContext.current, capture.size)
    Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Back(close)
            Glyph(kindIcon(capture.kind), stringResource(kindLabel(capture.kind)), Modifier.size(24.dp))
            Text(
                capture.title(), Modifier.padding(start = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (capture.kind != null) Pair(R.string.capture_kind, stringResource(kindLabel(capture.kind))).Row()
        Pair(R.string.capture_time, dateTime(capture.time)).Row()
        capture.station()?.let { Pair(R.string.capture_station, it).Row() }
        Pair(R.string.capture_size, size).Row()
        val lat = capture.latitude
        val lon = capture.longitude
        Pair(R.string.capture_position, if (lat == null || lon == null) stringResource(R.string.no_position) else "%.5f, %.5f".format(lat, lon)).Row()
        if (lat != null && saved.settings.mapTiles) CaptureMap(listOf(capture), saved, actions, Modifier.weight(1f, fill = false)) {}
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button({ actions.exportCapture(capture, capture.fileName()) }, enabled = online) { Text(stringResource(R.string.export)) }
            if (convert) OutlinedButton(
                {
                    converting = true
                    convertError = null
                    scope.launch {
                        when (val r = actions.convert(capture)) {
                            is ConvertResult.Ok -> converted = r
                            is ConvertResult.Failed -> convertError = r.code
                        }
                        converting = false
                    }
                },
                enabled = online && !converting,
            ) {
                if (converting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Text(stringResource(R.string.convert))
            }
            OutlinedButton({ asking = true }, enabled = online) { Text(stringResource(R.string.delete_from_pi)) }
        }
        convertError?.let {
            Text(stringResource(convertMessage(it)), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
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
    converted?.let { ok ->
        AlertDialog(
            onDismissRequest = { converted = null },
            title = { Text(stringResource(R.string.convert_22000)) },
            text = { Text(stringResource(if (ok.truncated) R.string.convert_done_truncated else R.string.convert_done, ok.count)) },
            confirmButton = {
                TextButton({ actions.exportText(capture.hashName(), ok.hashes); converted = null }) { Text(stringResource(R.string.export)) }
            },
            dismissButton = {
                TextButton({ actions.copy(ok.hashes, false); converted = null }) { Text(stringResource(R.string.copy)) }
            },
        )
    }
}

private fun convertMessage(code: String) = when (code) {
    "no_hash" -> R.string.convert_none
    "unavailable" -> R.string.convert_unavailable
    else -> R.string.convert_failed
}

@Composable
private fun Pair<Int, String>.Row() = Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(stringResource(first), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(second, style = MaterialTheme.typography.bodyLarge)
}

/** The name comes from a radio frame, so it is reduced before it becomes a file name. */
fun Capture.fileName() = name.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').take(60).ifEmpty { id } + extension

/** The hashcat 22000 file name for the converted capture. */
fun Capture.hashName() = fileName().removeSuffix(extension) + ".hc22000"
