package io.github.gotchidock.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.gotchidock.Boot
import io.github.gotchidock.BootEnd
import io.github.gotchidock.BootStage
import io.github.gotchidock.Live
import io.github.gotchidock.PiLive
import io.github.gotchidock.R
import io.github.gotchidock.Saved
import io.github.gotchidock.WebProblem
import io.github.gotchidock.link.Transport

@Composable
fun Home(live: Live, saved: Saved, actions: Actions, diagnose: () -> Unit, enlarge: () -> Unit) {
    val device = saved.device
    val pi = live.pis[device?.id]
    val shown = pi ?: live.last[device?.id]
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth > 720.dp && maxWidth > maxHeight
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            TitleRow(saved, pi != null || device?.web == true && live.running, actions, enlarge.takeIf { shown?.face != null })
            val boot = live.boot
            if (boot != null && pi == null) {
                BootPanel(boot, live, saved, actions, diagnose)
            } else if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                    FacePanel(shown, pi != null, enlarge, Modifier.weight(3f))
                    Facts(live, saved, pi, actions, diagnose, Modifier.weight(2f))
                }
            } else {
                FacePanel(shown, pi != null, enlarge, Modifier.widthIn(max = 720.dp).fillMaxWidth().align(Alignment.CenterHorizontally))
                Facts(live, saved, pi, actions, diagnose, Modifier.widthIn(max = 720.dp).fillMaxWidth().align(Alignment.CenterHorizontally))
            }
        }
    }
}

@Composable
private fun TitleRow(saved: Saved, canCommand: Boolean, actions: Actions, enlarge: (() -> Unit)?) {
    var switching by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var asked by rememberSaveable { mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Text(
                saved.device?.name ?: stringResource(R.string.app_name),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (saved.devices.size > 1) {
            Box {
                TextButton({ switching = true }) { Text(stringResource(R.string.switch_device)) }
                DropdownMenu(switching, { switching = false }) {
                    saved.devices.forEach { DropdownMenuItem({ Text(it.name) }, { switching = false; actions.select(it.id) }) }
                }
            }
        }
        if (enlarge != null) IconButton(enlarge) { Glyph(R.drawable.ic_fullscreen, stringResource(R.string.full_screen)) }
        if (canCommand) {
            Box {
                IconButton({ menu = true }) { Glyph(R.drawable.ic_power, stringResource(R.string.power_menu)) }
                DropdownMenu(menu, { menu = false }) {
                    COMMANDS.forEach { (name, texts) ->
                        DropdownMenuItem({ Text(stringResource(texts.first)) }, { menu = false; asked = name })
                    }
                }
            }
        }
    }
    asked?.let { name ->
        val (label, detail) = COMMANDS.getValue(name)
        Confirm(
            stringResource(R.string.command_question, stringResource(label)),
            stringResource(detail),
            stringResource(label),
            danger = name == "shutdown",
            dismiss = { asked = null },
        ) { actions.command(name) }
    }
}

private val COMMANDS = linkedMapOf(
    "restart_auto" to (R.string.restart_auto to R.string.restart_auto_detail),
    "restart_manual" to (R.string.restart_manual to R.string.restart_manual_detail),
    "reboot" to (R.string.reboot to R.string.reboot_detail),
    "shutdown" to (R.string.shutdown to R.string.shutdown_detail),
)

/** The corners open up when the Pi is there and tighten when it is gone. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FacePanel(shown: PiLive?, connected: Boolean, enlarge: () -> Unit, modifier: Modifier) {
    val corner by animateDpAsState(if (connected) 56.dp else 16.dp, MaterialTheme.motionScheme.slowSpatialSpec(), label = "corner")
    val colors = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(topStart = corner, topEnd = corner, bottomStart = 16.dp, bottomEnd = corner),
            color = if (connected) colors.primaryContainer else colors.surfaceContainerHigh,
        ) {
            val face = shown?.face
            if (face != null) {
                PiScreen(
                    face,
                    shown.status?.let { "${it.face} ${it.text}" }?.trim()?.ifEmpty { null } ?: stringResource(R.string.pi_screen),
                    if (connected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.full_screen), onClick = enlarge).padding(20.dp)
                        .aspectRatio((face.bitmap.width.toFloat() / face.bitmap.height).coerceIn(0.5f, 4f))
                        .alpha(if (connected) 1f else 0.5f),
                )
            } else {
                Box(Modifier.fillMaxWidth().aspectRatio(2.05f), contentAlignment = Alignment.Center) {
                    if (connected) CircularProgressIndicator()
                    else Text("(-__-)", style = MaterialTheme.typography.displayMedium, color = colors.onSurfaceVariant, modifier = Modifier.alpha(0.6f))
                }
            }
        }
        if (!connected && shown != null && shown.faceAt > 0) {
            Text(
                stringResource(R.string.last_picture, clock(shown.faceAt)),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Facts(live: Live, saved: Saved, pi: PiLive?, actions: Actions, diagnose: () -> Unit, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        when {
            !live.running -> {
                Line(R.drawable.ic_pause, stringResource(R.string.link_stopped), strong = true)
                Button(actions.start) { Text(stringResource(R.string.start_link)) }
            }
            pi == null -> Disconnected(live, saved, actions, diagnose)
            else -> Connected(live, saved, pi, actions)
        }
    }
}

@Composable
private fun Disconnected(live: Live, saved: Saved, actions: Actions, diagnose: () -> Unit) {
    val problem = when {
        !live.localNetworkAllowed -> R.string.problem_permission
        saved.device?.web == true && live.webProblem == WebProblem.PASSWORD -> R.string.problem_web_password
        saved.device?.web == true && live.webProblem == WebProblem.UNREACHABLE -> R.string.problem_web
        live.usbPi && Transport.USB !in live.links -> R.string.problem_sharing_usb
        live.links.isEmpty() -> R.string.problem_no_link
        else -> R.string.problem_no_answer
    }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Line(R.drawable.ic_error, stringResource(R.string.not_connected), strong = true, tint = MaterialTheme.colorScheme.error)
        Text(stringResource(problem), Modifier.padding(start = 36.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (problem) {
            R.string.problem_permission -> Button(actions.allowNetwork) { Text(stringResource(R.string.allow_network)) }
            R.string.problem_sharing_usb -> Button(actions.openSharing) { Text(stringResource(R.string.open_sharing)) }
            else -> Button(actions.plugged) { Text(stringResource(R.string.just_plugged)) }
        }
        OutlinedButton(diagnose) { Text(stringResource(R.string.find_problem)) }
    }
}

@Composable
private fun Connected(live: Live, saved: Saved, pi: PiLive, actions: Actions) {
    val (icon, text) = when (pi.transport) {
        Transport.USB -> R.drawable.ic_usb to R.string.link_usb
        Transport.BLUETOOTH -> R.drawable.ic_bluetooth to R.string.link_bluetooth
        Transport.NETWORK -> R.drawable.ic_wifi to R.string.link_network
    }
    Line(icon, stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, strong = true, tint = MaterialTheme.colorScheme.primary)
    if (pi.plain) {
        Text(stringResource(R.string.plain_mode), color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        GpsLine(live, saved, pi, actions)
    }
    val status = pi.status ?: return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AnimatedContent(status.captures, label = "captures") { Count(it.toString(), stringResource(R.string.captures)) }
        if (status.aps.isNotBlank()) Count(status.aps.substringBefore(' '), stringResource(R.string.access_points))
        if (status.channel.isNotBlank()) Count(status.channel, stringResource(R.string.channel))
        status.temperature?.let { Count(stringResource(R.string.degrees, it), stringResource(R.string.temperature)) }
    }
}

@Composable
private fun GpsLine(live: Live, saved: Saved, pi: PiLive, actions: Actions) {
    val facts = actions.facts(pi.transport)
    val fix = live.fix
    when {
        !saved.settings.gps -> Line(R.drawable.ic_place, stringResource(R.string.gps_off))
        !facts.gpsAllowed -> Row(verticalAlignment = Alignment.CenterVertically) {
            Line(R.drawable.ic_place, stringResource(R.string.gps_denied), Modifier.weight(1f))
            FilledTonalButton(actions.allowLocation) { Text(stringResource(R.string.allow)) }
        }
        !facts.gpsOn -> Row(verticalAlignment = Alignment.CenterVertically) {
            Line(R.drawable.ic_place, stringResource(R.string.gps_disabled), Modifier.weight(1f))
            FilledTonalButton(actions.openLocation) { Text(stringResource(R.string.turn_on)) }
        }
        fix == null -> Line(R.drawable.ic_place, stringResource(R.string.gps_searching))
        pi.status?.gps == "ok" -> Line(
            R.drawable.ic_place,
            fix.accuracy?.let { stringResource(R.string.gps_sent_accuracy, it.toInt()) } ?: stringResource(R.string.gps_sent),
        )
        else -> Line(R.drawable.ic_place, stringResource(R.string.gps_sending))
    }
}

@Composable
private fun Count(value: String, label: String) = Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(value, style = MaterialTheme.typography.headlineSmall)
    Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---- start tracking

@Composable
fun BootPanel(boot: Boot, live: Live, saved: Saved, actions: Actions, diagnose: () -> Unit) {
    val now = rememberNow()
    DisposableEffect(Unit) {
        actions.watchLogs("system")
        onDispose { actions.watchLogs(null) }
    }
    Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Column {
            Text(
                stringResource(
                    when (boot.end) {
                        BootEnd.FAILED -> R.string.boot_failed
                        BootEnd.TIMEOUT -> R.string.boot_timeout
                        BootEnd.READY -> R.string.boot_ready
                        else -> R.string.boot_running
                    },
                ),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleLarge,
            )
            if (boot.end == null || boot.end == BootEnd.FAILED) {
                Text(duration(boot.seconds(now)), style = MaterialTheme.typography.displayLarge, color = MaterialTheme.colorScheme.primary)
            }
            val typical = boot.typicalSeconds
            Text(
                if (typical == null) stringResource(R.string.boot_no_estimate) else stringResource(R.string.boot_estimate, duration(typical)),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Stages(boot)
        if (boot.progress?.failed?.isNotEmpty() == true) {
            Text(stringResource(R.string.boot_failed_units, boot.progress.failed.joinToString()), color = MaterialTheme.colorScheme.error)
        }
        if (boot.isLate(now)) Text(stringResource(R.string.boot_late))
        if (live.logs.isNotEmpty()) {
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(16.dp)) {
                    live.logs.takeLast(if (boot.end == BootEnd.FAILED) 20 else 6).forEach {
                        Text(it.text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (boot.end == null && saved.settings.keepAwake) Line(R.drawable.ic_schedule, stringResource(R.string.screen_kept_on))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (boot.isLate(now) || boot.end == BootEnd.FAILED || boot.end == BootEnd.TIMEOUT) {
                Button(diagnose) { Text(stringResource(R.string.find_problem)) }
            }
            OutlinedButton(actions.cancelBoot) { Text(stringResource(R.string.stop_following)) }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Stages(boot: Boot) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    val names = listOf(R.string.stage_pi, R.string.stage_link, R.string.stage_network, R.string.stage_services, R.string.stage_ready)
    BootStage.entries.forEachIndexed { i, stage ->
        val done = stage in boot.reached
        val current = !done && stage == boot.stage
        Row(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                when {
                    done -> Glyph(R.drawable.ic_check, stringResource(R.string.done), tint = MaterialTheme.colorScheme.primary)
                    current && boot.end == BootEnd.FAILED -> Glyph(R.drawable.ic_error, stringResource(R.string.failed), tint = MaterialTheme.colorScheme.error)
                    current && boot.end == null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 3.dp)
                }
            }
            Text(
                stringResource(names[i]),
                Modifier.weight(1f),
                style = if (current) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                color = if (done || current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val progress = boot.progress
            val detail = when {
                done -> boot.duration(stage)?.takeIf { it > 0 }?.let { duration(it) }
                current && stage == BootStage.SERVICES && progress != null && progress.total > 0 ->
                    stringResource(R.string.services_count, progress.done, progress.total)
                else -> null
            }
            if (detail != null) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
