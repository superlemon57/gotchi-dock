package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.toShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.gotchidock.Live
import io.github.gotchidock.R
import io.github.gotchidock.Saved
import io.github.gotchidock.link.Capture
import io.github.gotchidock.link.ConvertResult
import io.github.gotchidock.link.NetworkKind
import io.github.gotchidock.link.WifiAp
import io.github.gotchidock.link.WifiScan
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class CaptureTab { HANDSHAKES, APS }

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

/** Each kind of network has its own shape, so a list can be read at a glance. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun KindSeal(kind: NetworkKind?) = Seal(
    kindIcon(kind), stringResource(kindLabel(kind)),
    if (kind == NetworkKind.OPEN) Tone.ACCENT else Tone.PLAIN,
    when (kind) {
        NetworkKind.HOTSPOT -> MaterialShapes.Clover8Leaf
        NetworkKind.OPEN -> MaterialShapes.Clover4Leaf
        NetworkKind.ENTERPRISE -> MaterialShapes.Cookie4Sided
        NetworkKind.HIDDEN -> MaterialShapes.Ghostish
        NetworkKind.SECURE, null -> MaterialShapes.Cookie9Sided
    }.toShape(),
)

@Composable
fun Captures(live: Live, saved: Saved, actions: Actions, tab: CaptureTab, choose: (CaptureTab) -> Unit, open: String?, openCapture: (String?) -> Unit) {
    val pi = live.pis[saved.device?.id]
    val online = pi != null && !pi.plain
    var openAp by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var map by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf<NetworkKind?>(null) }
    var channelError by remember { mutableStateOf<String?>(null) }
    val handshakes = rememberLazyListState()
    val aps = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val chooseChannel = { channel: Int ->
        scope.launch { channelError = actions.setWifiChannel(channel) }
        Unit
    }
    LaunchedEffect(online, saved.device?.id) { if (online && live.captures == null) actions.loadCaptures(false) }
    LaunchedEffect(online, saved.device?.id, tab) {
        if (online && tab == CaptureTab.APS) {
            while (true) {
                actions.scanWifi()
                delay(3000)
            }
        }
    }
    val all = live.captures
    val selected = all?.firstOrNull { it.id == open }
    val selectedAp = live.wifi?.aps?.firstOrNull { it.id == openAp }?.takeIf { tab == CaptureTab.APS }
    Arrive(selected?.id ?: selectedAp?.id) {
        when {
            selected != null -> {
                BackHandler { openCapture(null) }
                Detail(selected, saved, actions, online, live.convertAvailable) { openCapture(null) }
            }
            selectedAp != null -> {
                BackHandler { openAp = null }
                ApDetail(selectedAp, chooseChannel, channelError) { openAp = null }
            }
            else -> Screen(
                stringResource(R.string.captures),
                actions = {
                    if (tab == CaptureTab.HANDSHAKES && all != null) {
                        BarButton(
                            if (map) R.drawable.ic_list else R.drawable.ic_map,
                            stringResource(if (map) R.string.show_list else R.string.show_map),
                        ) { map = !map }
                    }
                    if (tab == CaptureTab.APS && live.wifi?.available == true) ChannelMenu(live.wifi, chooseChannel)
                },
            ) { inner ->
                Column(Modifier.fillMaxSize().padding(inner)) {
                    val column = Modifier.widthIn(max = 720.dp)
                    Choice(
                        listOf(
                            Option(CaptureTab.HANDSHAKES, stringResource(R.string.captures_tab), R.drawable.ic_key),
                            Option(CaptureTab.APS, stringResource(R.string.aps_tab), R.drawable.ic_wifi),
                        ),
                        tab, column.padding(start = EDGE, end = EDGE, top = 8.dp, bottom = 8.dp),
                    ) {
                        choose(it)
                        query = ""
                        channelError = null
                    }
                    if (tab == CaptureTab.HANDSHAKES) {
                        Handshakes(live, saved, actions, online, pi?.plain == true, all, map, query, { query = it }, filter, { filter = it }, handshakes, column) { openCapture(it) }
                    } else {
                        Aps(online, pi?.plain == true, query, { query = it }, channelError, live.wifi, actions, aps, column) { openAp = it }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelMenu(scan: WifiScan, choose: (Int) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    val locked = scan.channels.isNotEmpty()
    val channels = remember(scan) { ((1..13) + scan.aps.map { it.channel } + scan.channels).filter { it in 1..253 }.distinct().sorted() }
    BarButton(R.drawable.ic_antenna, stringResource(R.string.channel_lock), active = locked) { open = true }
    DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.large) {
        (listOf(0) + channels).forEach { channel ->
            val on = if (channel == 0) !locked else channel in scan.channels
            DropdownMenuItem(
                { Text(if (channel == 0) stringResource(R.string.channel_auto) else stringResource(R.string.channel_value, channel)) },
                { open = false; choose(channel) },
                trailingIcon = if (on) ({ Glyph(R.drawable.ic_check, null) }) else null,
            )
        }
    }
}

private val LIST = PaddingValues(start = EDGE, end = EDGE, top = 8.dp, bottom = 24.dp)

@Composable
private fun ColumnScope.Handshakes(
    live: Live, saved: Saved, actions: Actions, online: Boolean, plain: Boolean, all: List<Capture>?, map: Boolean,
    query: String, changeQuery: (String) -> Unit, filter: NetworkKind?, changeFilter: (NetworkKind?) -> Unit,
    list: LazyListState, modifier: Modifier, open: (String) -> Unit,
) {
    if (all == null) return Waiting(online, plain)
    if (map) {
        CaptureMap(
            all.filter { it.latitude != null }, saved, actions,
            Modifier.weight(1f).padding(horizontal = EDGE).padding(top = 8.dp, bottom = 16.dp),
        ) { open(it.id) }
        return
    }
    SearchField(query, stringResource(R.string.search_captures), modifier.padding(horizontal = EDGE), change = changeQuery)
    val kinds = remember(all) { NetworkKind.entries.filter { k -> all.any { it.kind == k } } }
    if (kinds.size > 1) {
        Row(
            modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = EDGE).padding(top = 8.dp),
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
        return Empty(stringResource(if (query.isEmpty() && filter == null) R.string.captures_none else R.string.search_none), mood = Mood.SAD)
    }
    Refreshable(modifier.weight(1f), online = online, refresh = { actions.loadCaptures(false) }) {
        LazyColumn(Modifier.fillMaxSize(), list, LIST, verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            itemsIndexed(found, key = { _, c -> c.id }) { i, capture ->
                Entry(
                    segment(i, found.size), capture.title(), Modifier.animateItem(),
                    detail = dateTime(capture.time),
                    onClick = { open(capture.id) },
                    leading = { KindSeal(capture.kind) },
                    trailing = if (capture.latitude == null) null else ({ Glyph(R.drawable.ic_place, stringResource(R.string.has_position), Modifier.size(20.dp)) }),
                )
            }
            if (all.size < live.capturesTotal) {
                item {
                    LaunchedEffect(all.size) { actions.loadCaptures(true) }
                    Text(stringResource(R.string.loading), Modifier.padding(EDGE))
                }
            }
        }
    }
}

@Composable
private fun Waiting(online: Boolean, plain: Boolean) = when {
    plain -> Empty(stringResource(R.string.captures_need_plugin))
    !online -> Empty(stringResource(R.string.captures_offline))
    else -> Empty(stringResource(R.string.loading), busy = true)
}

@Composable
private fun ColumnScope.Aps(
    online: Boolean, plain: Boolean, query: String, changeQuery: (String) -> Unit, channelError: String?, scan: WifiScan?, actions: Actions,
    list: LazyListState, modifier: Modifier, open: (String) -> Unit,
) {
    if (!online || scan == null) return Waiting(online, plain)
    if (!scan.available) return Empty(stringResource(R.string.wifi_unavailable), mood = Mood.LOST)
    SearchField(query, stringResource(R.string.search_captures), modifier.padding(horizontal = EDGE), change = changeQuery)
    if (channelError != null) Problem(rogueMessage(channelError), modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 8.dp))
    val found = remember(scan.aps, query) { scan.aps.filter { it.name.contains(query, ignoreCase = true) } }
    if (found.isEmpty()) {
        return when {
            query.isNotEmpty() -> Empty(stringResource(R.string.search_none), mood = Mood.SAD)
            scan.running && scan.aps.isEmpty() -> Empty(stringResource(R.string.wifi_scanning), mood = Mood.LOOKING)
            else -> Empty(stringResource(R.string.wifi_no_aps), mood = Mood.SAD)
        }
    }
    Refreshable(modifier.weight(1f), online = true, refresh = { actions.scanWifi() }) {
        LazyColumn(Modifier.fillMaxSize(), list, LIST, verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            itemsIndexed(found, key = { _, ap -> ap.id }) { i, ap ->
                Entry(
                    segment(i, found.size), ap.name.ifBlank { stringResource(R.string.hidden_ssid) }, Modifier.animateItem(),
                    detail = stringResource(R.string.channel_value, ap.channel) + " · " + stringResource(R.string.clients_value, ap.clients),
                    onClick = { open(ap.id) },
                    leading = { KindSeal(ap.kind()) },
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (ap.handshake) Glyph(R.drawable.ic_key, stringResource(R.string.rogue_handshake_yes), Modifier.size(20.dp), MaterialTheme.colorScheme.primary)
                            Signal(ap.rssi)
                        }
                    },
                )
            }
        }
    }
}

private fun WifiAp.kind() = if (name.isBlank()) NetworkKind.HIDDEN else if (secure) NetworkKind.SECURE else NetworkKind.OPEN

/** Something went wrong, said the same way on every screen. */
@Composable
fun Problem(text: Int, modifier: Modifier = Modifier) = Surface(modifier, BLOCK, MaterialTheme.colorScheme.errorContainer) {
    Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Glyph(R.drawable.ic_error, null, Modifier.size(20.dp))
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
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
private fun ApDetail(ap: WifiAp, chooseChannel: (Int) -> Unit, channelError: String?, close: () -> Unit) =
    ScrollScreen(ap.name.ifBlank { stringResource(R.string.hidden_ssid) }, close) {
        val handshake = stringResource(if (ap.handshake) R.string.yes else R.string.no)
        Tiles(
            listOf(
                { m -> Tile(R.drawable.ic_antenna, ap.channel.toString(), stringResource(R.string.channel), m) },
                { m -> Tile(R.drawable.ic_wifi, stringResource(R.string.rssi_value, ap.rssi), stringResource(R.string.signal), m) },
                { m -> Tile(kindIcon(ap.kind()), stringResource(kindLabel(ap.kind())), stringResource(R.string.capture_kind), m) },
                { m -> Tile(R.drawable.ic_key, handshake, stringResource(R.string.rogue_handshake_yes), m, if (ap.handshake) Tone.ACCENT else Tone.PLAIN) },
            ),
        )
        Buttons { Action(stringResource(R.string.lock_to_channel, ap.channel), R.drawable.ic_lock) { chooseChannel(ap.channel) } }
        if (channelError != null) Problem(rogueMessage(channelError))
        Group(title = R.string.clients) {
            if (ap.stations.isEmpty()) row { Entry(it, stringResource(R.string.no_clients), leading = { Seal(R.drawable.ic_group) }) }
            ap.stations.forEach { station ->
                row {
                    Entry(
                        it, station.vendor.ifBlank { stringResource(R.string.unknown_vendor) },
                        detail = station.rssi?.let { r -> stringResource(R.string.rssi_value, r) },
                        leading = { Seal(R.drawable.ic_phone) },
                        trailing = station.rssi?.let { r -> { Signal(r) } },
                    )
                }
            }
        }
    }

/** File names are `<network>_<12 hex digits>`. */
fun Capture.title() = name.replace(Regex("_[0-9a-fA-F]{12}$"), "").ifEmpty { name }

private fun Capture.station() = Regex("_([0-9a-fA-F]{12})$").find(name)?.groupValues?.get(1)?.chunked(2)?.joinToString(":")

@Composable
private fun Detail(capture: Capture, saved: Saved, actions: Actions, online: Boolean, convert: Boolean, close: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    var converting by remember { mutableStateOf(false) }
    var converted by remember { mutableStateOf<ConvertResult.Ok?>(null) }
    var convertError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val size = android.text.format.Formatter.formatShortFileSize(LocalContext.current, capture.size)
    val lat = capture.latitude
    val lon = capture.longitude
    ScrollScreen(capture.title(), close) {
        Group {
            if (capture.kind != null) row { Entry(it, stringResource(kindLabel(capture.kind)), detail = stringResource(R.string.capture_kind), leading = { KindSeal(capture.kind) }) }
            row { Entry(it, dateTime(capture.time), detail = stringResource(R.string.capture_time), leading = { Seal(R.drawable.ic_schedule) }) }
            capture.station()?.let { mac -> row { Entry(it, mac, detail = stringResource(R.string.capture_station), leading = { Seal(R.drawable.ic_rogue) }) } }
            row { Entry(it, size, detail = stringResource(R.string.capture_size), leading = { Seal(R.drawable.ic_storage) }) }
            row {
                Entry(
                    it, if (lat == null || lon == null) stringResource(R.string.no_position) else "%.5f, %.5f".format(lat, lon),
                    detail = stringResource(R.string.capture_position), leading = { Seal(R.drawable.ic_place) },
                )
            }
        }
        if (lat != null && saved.settings.mapTiles) CaptureMap(listOf(capture), saved, actions, Modifier.height(220.dp)) {}
        convertError?.let { Problem(convertMessage(it)) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Buttons {
                Action(R.string.export, R.drawable.ic_download, weight = Weight.MAIN, enabled = online) { actions.exportCapture(capture, capture.fileName()) }
                if (convert) Action(R.string.convert, R.drawable.ic_swap, enabled = online, busy = converting) {
                    converting = true
                    convertError = null
                    scope.launch {
                        when (val r = actions.convert(capture)) {
                            is ConvertResult.Ok -> converted = r
                            is ConvertResult.Failed -> convertError = r.code
                        }
                        converting = false
                    }
                }
            }
            Buttons { Action(R.string.delete_from_pi, R.drawable.ic_delete, weight = Weight.DANGER, enabled = online) { asking = true } }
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
            icon = { Glyph(R.drawable.ic_key, null) },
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

/** The name comes from a radio frame, so it is reduced before it becomes a file name. */
fun Capture.fileName() = name.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').take(60).ifEmpty { id } + extension

/** The hashcat 22000 file name for the converted capture. */
fun Capture.hashName() = fileName().removeSuffix(extension) + ".hc22000"
