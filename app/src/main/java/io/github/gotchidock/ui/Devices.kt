package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.gotchidock.Check
import io.github.gotchidock.Live
import io.github.gotchidock.R
import io.github.gotchidock.Remedy
import io.github.gotchidock.Result
import io.github.gotchidock.Saved
import io.github.gotchidock.Shade
import io.github.gotchidock.Step
import io.github.gotchidock.diagnose
import io.github.gotchidock.link.Transport

@Composable
fun DeviceSection(live: Live, saved: Saved, actions: Actions, add: () -> Unit, diagnose: () -> Unit, plugins: () -> Unit) {
    val pi = live.pis[saved.device?.id]
    val online = pi != null && !pi.plain
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    Heading(stringResource(R.string.devices), Modifier.padding(top = 8.dp))
    saved.devices.forEach { device ->
        val pi = live.pis[device.id]
        Row(
            Modifier.fillMaxWidth().selectable(device.id == saved.device?.id, role = Role.RadioButton) { actions.select(device.id) }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(device.id == saved.device?.id, null, Modifier.padding(12.dp))
            Column(Modifier.weight(1f)) {
                Text(device.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(
                        when (pi?.transport) {
                            Transport.USB -> R.string.link_usb
                            Transport.BLUETOOTH -> R.string.link_bluetooth
                            Transport.NETWORK -> R.string.link_network
                            null -> R.string.not_connected
                        },
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (device.plain) {
                    Text(stringResource(if (device.pwnDroid) R.string.plain_pwndroid else R.string.plain_web), color = MaterialTheme.colorScheme.error)
                }
            }
            IconButton({ removing = device.id }) { Glyph(R.drawable.ic_delete, stringResource(R.string.remove_device, device.name)) }
        }
    }
    var askingPassive by rememberSaveable { mutableStateOf(false) }
    // A two-by-two grid so the four buttons share one width and line up in columns.
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(add, Modifier.weight(1f)) { Text(stringResource(R.string.add_device)) }
            OutlinedButton(diagnose, Modifier.weight(1f)) { Text(stringResource(R.string.find_problem)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ askingPassive = true }, Modifier.weight(1f), enabled = online) {
                Glyph(R.drawable.ic_pause, null, Modifier.size(18.dp))
                Text(stringResource(R.string.passive_mode), Modifier.padding(start = 8.dp))
            }
            OutlinedButton(plugins, Modifier.weight(1f), enabled = online) {
                Glyph(R.drawable.ic_plugins, null, Modifier.size(18.dp))
                Text(stringResource(R.string.plugins), Modifier.padding(start = 8.dp))
            }
        }
    }
    if (askingPassive) {
        Confirm(
            stringResource(R.string.passive_question), stringResource(R.string.passive_detail),
            stringResource(R.string.passive_mode), dismiss = { askingPassive = false },
        ) {
            askingPassive = false
            actions.command("passive")
        }
    }
    removing?.let { id ->
        Confirm(
            stringResource(R.string.remove_question, saved.devices.firstOrNull { it.id == id }?.name.orEmpty()),
            stringResource(R.string.remove_detail), stringResource(R.string.remove), danger = true, dismiss = { removing = null },
        ) { actions.removeDevice(id) }
    }
}

@Composable
fun Diagnosis(live: Live, saved: Saved, actions: Actions, way: Transport, choose: (Transport) -> Unit, close: () -> Unit) {
    BackHandler(onBack = close)
    // Recomputed on each state change; permissions are read again every second.
    rememberNow()
    val facts = actions.facts(way)
    val steps = diagnose(facts)
    val report = report(steps, way, live, saved, actions.phone())
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Readable(spacing = 20) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Back(close)
                ScreenTitle(stringResource(R.string.diagnosis))
            }
            Ways(way, choose)
            steps.forEach { StepRow(it, way, facts.usbOther, actions) }
            HorizontalDivider()
            Heading(stringResource(R.string.known_causes))
            if (way == Transport.USB) {
                Text(stringResource(R.string.cause_locked))
                Text(stringResource(R.string.cause_dwc2))
                TextButton({ actions.openLink("https://github.com/raspberrypi/linux/issues/7829") }) { Text(stringResource(R.string.cause_dwc2_link)) }
            }
            if (way == Transport.BLUETOOTH) Text(stringResource(R.string.cause_bluetooth))
            Text(stringResource(R.string.cause_vpn))
            Text(stringResource(R.string.cause_network_permission))
            OutlinedButton({ actions.copy(report, false) }) { Text(stringResource(R.string.copy_report)) }
        }
    }
}

@Composable
fun Ways(way: Transport, choose: (Transport) -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    listOf(Transport.USB to R.string.way_usb, Transport.BLUETOOTH to R.string.way_bluetooth, Transport.NETWORK to R.string.way_network)
        .forEach { (value, label) -> FilterChip(way == value, { choose(value) }, { Text(stringResource(label)) }) }
}

@Composable
fun StepRow(step: Step, way: Transport, usbOther: Boolean, actions: Actions) {
    val colors = MaterialTheme.colorScheme
    val (icon, state, tint) = when (step.result) {
        Result.OK -> Triple(R.drawable.ic_check, R.string.done, colors.primary)
        Result.FAILED -> Triple(R.drawable.ic_error, R.string.failed, colors.error)
        Result.WAITING -> Triple(R.drawable.ic_schedule, R.string.waiting, colors.tertiary)
        Result.UNKNOWN -> Triple(R.drawable.ic_remove, R.string.not_checked, colors.onSurfaceVariant)
    }
    val name = when (step.check) {
        Check.SERVICE -> R.string.check_service
        Check.PERMISSION -> R.string.check_permission
        Check.USB -> R.string.check_usb
        Check.SHARING -> when (way) {
            Transport.USB -> R.string.check_sharing_usb
            Transport.BLUETOOTH -> R.string.check_sharing_bluetooth
            Transport.NETWORK -> R.string.check_sharing_network
        }
        Check.PI -> R.string.check_pi
        Check.PLUGIN -> R.string.check_plugin
        Check.GPS -> R.string.check_gps
    }
    val advice = when (step.fix) {
        Remedy.HELP_CABLE -> if (usbOther) R.string.fix_other_usb else R.string.fix_cable
        Remedy.OPEN_SHARING -> if (way == Transport.USB) R.string.fix_sharing_usb else R.string.fix_sharing_bluetooth
        Remedy.OPEN_NETWORK_SETTING -> R.string.fix_network
        Remedy.HELP_PLUGIN -> R.string.fix_plugin
        Remedy.PAIR -> R.string.fix_pair
        Remedy.ALLOW_NETWORK -> R.string.fix_permission
        else -> null
    }
    val action: Pair<Int, () -> Unit>? = when (step.fix) {
        Remedy.START -> R.string.start_link to actions.start
        Remedy.ALLOW_NETWORK -> R.string.allow to actions.allowNetwork
        Remedy.OPEN_SHARING -> R.string.open_sharing to actions.openSharing
        Remedy.OPEN_NETWORK_SETTING -> R.string.turn_on_network to { actions.settings { it.copy(network = true) } }
        Remedy.ALLOW_LOCATION -> R.string.allow to actions.allowLocation
        Remedy.OPEN_LOCATION -> R.string.open_location to actions.openLocation
        else -> null
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Glyph(icon, stringResource(state), Modifier.size(24.dp), tint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(name),
                style = MaterialTheme.typography.titleMedium,
                color = if (step.result == Result.UNKNOWN) colors.onSurfaceVariant else colors.onSurface,
            )
            if (step.result == Result.FAILED || step.result == Result.WAITING) {
                if (advice != null) Text(stringResource(advice), color = colors.onSurfaceVariant)
                if (action != null) FilledTonalButton(action.second) { Text(stringResource(action.first)) }
            }
        }
    }
}

/** Contains no position, address, name or secret. */
fun report(steps: List<Step>, way: Transport, live: Live, saved: Saved, phone: String): String = buildString {
    appendLine("Gotchi Dock 0.1.0")
    appendLine(phone)
    appendLine("way: $way, links: ${live.links.sorted()}, usb: ${if (live.usbPi) "pi" else if (live.usbOther) "other" else "none"}")
    appendLine("devices: ${saved.devices.count { !it.plain }} paired, ${saved.devices.count { it.plain }} plain")
    appendLine("plugin: ${live.pis[saved.device?.id]?.status?.version?.filter { it.isLetterOrDigit() || it == '.' }?.ifEmpty { null } ?: "-"}")
    live.boot?.let { appendLine("start: ${it.stage}, end: ${it.end}, failed: ${it.progress?.failed.orEmpty().size}") }
    steps.forEach { appendLine("${it.check}: ${it.result}") }
}

@Composable
fun SettingsScreen(live: Live, saved: Saved, actions: Actions, add: () -> Unit, diagnose: () -> Unit, plugins: () -> Unit) {
    val s = saved.settings
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Readable(spacing = 12) {
            ScreenTitle(stringResource(R.string.settings))
            DeviceSection(live, saved, actions, add, diagnose, plugins)
            Heading(stringResource(R.string.settings_link), Modifier.padding(top = 8.dp))
            Toggle(R.string.set_link, null, s.enabled) { if (it) actions.start() else actions.stop() }
            Toggle(R.string.set_network, R.string.set_network_detail, s.network) { on -> actions.settings { it.copy(network = on) } }
            Toggle(R.string.set_awake, null, s.keepAwake) { on -> actions.settings { it.copy(keepAwake = on) } }
            Heading(stringResource(R.string.settings_position), Modifier.padding(top = 8.dp))
            Toggle(R.string.set_gps, R.string.set_gps_detail, s.gps) { on -> actions.settings { it.copy(gps = on) } }
            if (s.gps) {
                Text(stringResource(R.string.set_interval))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2, 5, 10, 20).forEach { n ->
                        FilterChip(s.gpsSeconds == n, { actions.settings { it.copy(gpsSeconds = n) } }, { Text(stringResource(R.string.seconds, n)) })
                    }
                }
                Toggle(R.string.set_nmea, R.string.set_nmea_detail, s.nmea) { on -> actions.settings { it.copy(nmea = on) } }
            }
            Heading(stringResource(R.string.settings_look), Modifier.padding(top = 8.dp))
            Choices(R.string.set_theme, listOf(false to R.string.theme_system, true to R.string.app_name), s.orange) { v -> actions.settings { it.copy(orange = v) } }
            Choices(
                R.string.set_shade,
                listOf(Shade.AUTO to R.string.shade_auto, Shade.LIGHT to R.string.shade_light, Shade.DARK to R.string.shade_dark),
                s.shade,
            ) { v -> actions.settings { it.copy(shade = v) } }
            Heading(stringResource(R.string.settings_privacy), Modifier.padding(top = 8.dp))
            Toggle(R.string.set_hide, R.string.set_hide_detail, s.hideContent) { on -> actions.settings { it.copy(hideContent = on) } }
            val lockContext = LocalContext.current
            if (remember { biometricAvailable(lockContext) }) {
                Toggle(R.string.set_lock, R.string.set_lock_detail, s.biometricLock) { on -> actions.settings { it.copy(biometricLock = on) } }
            }
            Toggle(R.string.set_widget_screen, R.string.set_widget_screen_detail, s.widgetScreen) { on -> actions.settings { it.copy(widgetScreen = on) } }
            Toggle(R.string.set_map, R.string.set_map_detail, s.mapTiles) { on -> actions.settings { it.copy(mapTiles = on) } }
            val context = LocalContext.current
            val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            Text("Gotchi Dock $version, GPL-3.0", Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun <T> Choices(title: Int, options: List<Pair<T, Int>>, chosen: T, change: (T) -> Unit) = Column {
    Text(stringResource(title))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) -> FilterChip(value == chosen, { change(value) }, { Text(stringResource(label)) }) }
    }
}

@Composable
private fun Toggle(title: Int, detail: Int?, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).padding(vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
        if (detail != null) Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Box { Switch(on, null) }
}
