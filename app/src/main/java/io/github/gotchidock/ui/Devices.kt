package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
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
private fun version(): String {
    val context = LocalContext.current
    return remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
}

@Composable
private fun DeviceSection(live: Live, saved: Saved, actions: Actions, add: () -> Unit, diagnose: () -> Unit, plugins: () -> Unit) {
    val current = live.pis[saved.device?.id]
    val online = current != null && !current.plain
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var askingPassive by rememberSaveable { mutableStateOf(false) }
    Group(title = R.string.devices) {
        saved.devices.forEach { device ->
            row {
                val pi = live.pis[device.id]
                val chosen = device.id == saved.device?.id
                val link = stringResource(
                    when (pi?.transport) {
                        Transport.USB -> R.string.link_usb
                        Transport.BLUETOOTH -> R.string.link_bluetooth
                        Transport.NETWORK -> R.string.link_network
                        null -> R.string.not_connected
                    },
                )
                Entry(
                    it, device.name,
                    Modifier.semantics {
                        role = Role.RadioButton
                        selected = chosen
                    },
                    detail = link,
                    onClick = { actions.select(device.id) },
                    leading = { Seal(if (chosen) R.drawable.ic_check else R.drawable.ic_face, tone = if (chosen) Tone.GOOD else Tone.PLAIN) },
                    trailing = { BarButton(R.drawable.ic_delete, stringResource(R.string.remove_device, device.name)) { removing = device.id } },
                    below = if (!device.plain) null else ({
                        Text(stringResource(if (device.pwnDroid) R.string.plain_pwndroid else R.string.plain_web), color = MaterialTheme.colorScheme.error)
                    }),
                )
            }
        }
        row { Entry(it, stringResource(R.string.add_device), onClick = add, leading = { Seal(R.drawable.ic_add) }) }
    }
    Group {
        row { Entry(it, stringResource(R.string.plugins), onClick = plugins, enabled = online, leading = { Seal(R.drawable.ic_plugins) }, trailing = { Glyph(R.drawable.ic_forward, null) }) }
        row { Entry(it, stringResource(R.string.passive_mode), onClick = { askingPassive = true }, enabled = online, leading = { Seal(R.drawable.ic_pause) }) }
        row { Entry(it, stringResource(R.string.find_problem), onClick = diagnose, leading = { Seal(R.drawable.ic_build) }, trailing = { Glyph(R.drawable.ic_forward, null) }) }
    }
    if (askingPassive) {
        Confirm(
            stringResource(R.string.passive_question), stringResource(R.string.passive_detail),
            stringResource(R.string.passive_mode), dismiss = { askingPassive = false },
        ) { actions.command("passive") }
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
    val report = report(steps, way, live, saved, actions.phone(), version())
    ScrollScreen(
        stringResource(R.string.diagnosis), close,
        actions = { BarButton(R.drawable.ic_copy, stringResource(R.string.copy_report)) { actions.copy(report, false) } },
    ) {
        Choice(
            listOf(
                Option(Transport.USB, stringResource(R.string.way_usb), R.drawable.ic_usb),
                Option(Transport.BLUETOOTH, stringResource(R.string.way_bluetooth), R.drawable.ic_bluetooth),
                Option(Transport.NETWORK, stringResource(R.string.way_network), R.drawable.ic_wifi),
            ),
            way, change = choose,
        )
        Group { steps.forEach { step -> row { StepEntry(it, step, way, facts.usbOther, actions) } } }
        Group(title = R.string.known_causes) {
            if (way == Transport.USB) {
                row { Cause(it, R.string.cause_locked) }
                row {
                    Cause(it, R.string.cause_dwc2) {
                        TextButton({ actions.openLink("https://github.com/raspberrypi/linux/issues/7829") }) { Text(stringResource(R.string.cause_dwc2_link)) }
                    }
                }
            }
            if (way == Transport.BLUETOOTH) row { Cause(it, R.string.cause_bluetooth) }
            row { Cause(it, R.string.cause_vpn) }
            row { Cause(it, R.string.cause_network_permission) }
        }
    }
}

@Composable
private fun Cause(shapes: ListItemShapes, text: Int, more: @Composable () -> Unit = {}) = SegmentedListItem(shapes, Modifier.fillMaxWidth(), colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright)) {
    Column {
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
        more()
    }
}

@Composable
fun StepEntry(shapes: ListItemShapes, step: Step, way: Transport, usbOther: Boolean, actions: Actions) {
    val (icon, state, tone) = when (step.result) {
        Result.OK -> Triple(R.drawable.ic_check, R.string.done, Tone.GOOD)
        Result.FAILED -> Triple(R.drawable.ic_error, R.string.failed, Tone.BAD)
        Result.WAITING -> Triple(R.drawable.ic_schedule, R.string.waiting, Tone.ACCENT)
        Result.UNKNOWN -> Triple(R.drawable.ic_remove, R.string.not_checked, Tone.PLAIN)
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
    val open = step.result == Result.FAILED || step.result == Result.WAITING
    Entry(
        shapes, stringResource(name),
        detail = if (open && advice != null) stringResource(advice) else null,
        leading = { Seal(icon, stringResource(state), tone) },
        lines = 2,
        below = if (open && action != null) ({ FilledTonalButton(action.second) { Text(stringResource(action.first)) } }) else null,
    )
}

/** Contains no position, address, name or secret. */
fun report(steps: List<Step>, way: Transport, live: Live, saved: Saved, phone: String, version: String): String = buildString {
    appendLine("Gotchi Dock $version")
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
    val context = LocalContext.current
    val canLock = remember { biometricAvailable(context) }
    fun GroupScope.toggle(title: Int, detail: Int?, icon: Int, on: Boolean, change: (Boolean) -> Unit) =
        row { SwitchEntry(it, stringResource(title), icon, on, detail?.let { d -> stringResource(d) }, change = change) }
    ScrollScreen(stringResource(R.string.settings)) {
        DeviceSection(live, saved, actions, add, diagnose, plugins)
        Group(title = R.string.settings_link) {
            toggle(R.string.set_link, null, R.drawable.ic_link, s.enabled) { if (it) actions.start() else actions.stop() }
            toggle(R.string.set_network, R.string.set_network_detail, R.drawable.ic_wifi, s.network) { on -> actions.settings { it.copy(network = on) } }
            toggle(R.string.set_awake, null, R.drawable.ic_phone, s.keepAwake) { on -> actions.settings { it.copy(keepAwake = on) } }
        }
        Group(title = R.string.settings_position) {
            toggle(R.string.set_gps, R.string.set_gps_detail, R.drawable.ic_place, s.gps) { on -> actions.settings { it.copy(gps = on) } }
            if (s.gps) {
                row {
                    Chooser(it, R.string.set_interval, R.drawable.ic_schedule, listOf(2, 5, 10, 20).map { n -> Option(n, stringResource(R.string.seconds, n)) }, s.gpsSeconds) { n ->
                        actions.settings { it.copy(gpsSeconds = n) }
                    }
                }
                toggle(R.string.set_nmea, R.string.set_nmea_detail, R.drawable.ic_antenna, s.nmea) { on -> actions.settings { it.copy(nmea = on) } }
            }
        }
        Group(title = R.string.settings_look) {
            row {
                Chooser(
                    it, R.string.set_theme, R.drawable.ic_palette,
                    listOf(Option(false, stringResource(R.string.theme_system)), Option(true, stringResource(R.string.app_name))), s.orange,
                ) { v -> actions.settings { it.copy(orange = v) } }
            }
            row {
                Chooser(
                    it, R.string.set_shade, R.drawable.ic_dark_mode,
                    listOf(Option(Shade.AUTO, stringResource(R.string.shade_auto)), Option(Shade.LIGHT, stringResource(R.string.shade_light)), Option(Shade.DARK, stringResource(R.string.shade_dark))),
                    s.shade,
                ) { v -> actions.settings { it.copy(shade = v) } }
            }
        }
        Group(title = R.string.settings_privacy) {
            toggle(R.string.set_hide, R.string.set_hide_detail, R.drawable.ic_hidden, s.hideContent) { on -> actions.settings { it.copy(hideContent = on) } }
            if (canLock) toggle(R.string.set_lock, R.string.set_lock_detail, R.drawable.ic_fingerprint, s.biometricLock) { on -> actions.settings { it.copy(biometricLock = on) } }
            toggle(R.string.set_widget_screen, R.string.set_widget_screen_detail, R.drawable.ic_widgets, s.widgetScreen) { on -> actions.settings { it.copy(widgetScreen = on) } }
            toggle(R.string.set_map, R.string.set_map_detail, R.drawable.ic_map, s.mapTiles) { on -> actions.settings { it.copy(mapTiles = on) } }
        }
        Text(
            "Gotchi Dock ${version()}, GPL-3.0", Modifier.fillMaxWidth().padding(vertical = 8.dp), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A row that holds a choice under its title. */
@Composable
private fun <T> Chooser(shapes: ListItemShapes, title: Int, icon: Int, options: List<Option<T>>, chosen: T, change: (T) -> Unit) =
    SegmentedListItem(shapes, Modifier.fillMaxWidth(), colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Seal(icon)
                Text(stringResource(title))
            }
            Choice(options, chosen, change = change)
        }
    }
