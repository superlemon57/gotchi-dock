@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.gotchidock.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
fun Home(live: Live, saved: Saved, actions: Actions, diagnose: () -> Unit, enlarge: () -> Unit, events: () -> Unit, captures: (CaptureTab) -> Unit) {
    val device = saved.device
    val pi = live.pis[device?.id]
    val shown = pi ?: live.last[device?.id]
    val boot = live.boot
    var asked by rememberSaveable { mutableStateOf<String?>(null) }
    ScrollScreen(
        device?.name ?: stringResource(R.string.app_name),
        width = 1400.dp,
        actions = {
            Bell(live.unseen, events)
            if (saved.devices.size > 1) Switcher(saved, actions)
            if (shown?.face != null) BarButton(R.drawable.ic_fullscreen, stringResource(R.string.full_screen), onClick = enlarge)
            if (pi != null || device?.web == true && live.running) PowerMenu { asked = it }
        },
    ) {
        if (boot != null && pi == null) {
            BootPanel(boot, live, saved, actions, diagnose)
            return@ScrollScreen
        }
        BoxWithConstraints {
            if (maxWidth > 680.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
                    FacePanel(shown, pi != null, enlarge, Modifier.weight(3f))
                    Facts(live, saved, pi, actions, diagnose, captures, Modifier.weight(2f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
                    FacePanel(shown, pi != null, enlarge, Modifier.fillMaxWidth())
                    Facts(live, saved, pi, actions, diagnose, captures, Modifier.fillMaxWidth())
                }
            }
        }
    }
    asked?.let { name ->
        val command = COMMANDS.getValue(name)
        Confirm(
            stringResource(R.string.command_question, stringResource(command.label)),
            stringResource(command.detail),
            stringResource(command.label),
            danger = name == "shutdown",
            dismiss = { asked = null },
        ) { actions.command(name) }
    }
}

private class Command(val label: Int, val detail: Int, val icon: Int)

private val COMMANDS = linkedMapOf(
    "restart_auto" to Command(R.string.restart_auto, R.string.restart_auto_detail, R.drawable.ic_play),
    "restart_manual" to Command(R.string.restart_manual, R.string.restart_manual_detail, R.drawable.ic_pause),
    "reboot" to Command(R.string.reboot, R.string.reboot_detail, R.drawable.ic_restart),
    "shutdown" to Command(R.string.shutdown, R.string.shutdown_detail, R.drawable.ic_power),
)

@Composable
private fun PowerMenu(ask: (String) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    BarButton(R.drawable.ic_power, stringResource(R.string.power_menu)) { open = true }
    DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.large) {
        COMMANDS.forEach { (name, command) ->
            DropdownMenuItem({ Text(stringResource(command.label)) }, { open = false; ask(name) }, leadingIcon = { Glyph(command.icon, null) })
        }
    }
}

@Composable
private fun Switcher(saved: Saved, actions: Actions) = Box {
    var open by remember { mutableStateOf(false) }
    BarButton(R.drawable.ic_swap, stringResource(R.string.switch_device)) { open = true }
    DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.large) {
        saved.devices.forEach {
            DropdownMenuItem(
                { Text(it.name) }, { open = false; actions.select(it.id) },
                leadingIcon = { Glyph(if (it.id == saved.device?.id) R.drawable.ic_check else R.drawable.ic_phone, null) },
            )
        }
    }
}

/** The corners open up when the Pi is there and tighten when it is gone. */
@Composable
private fun FacePanel(shown: PiLive?, connected: Boolean, enlarge: () -> Unit, modifier: Modifier) {
    val corner by animateDpAsState(if (connected) 48.dp else 24.dp, MaterialTheme.motionScheme.slowSpatialSpec(), label = "corner")
    val colors = MaterialTheme.colorScheme
    val front = if (connected) colors.onPrimaryContainer else colors.onSurfaceVariant
    Surface(modifier, shape = RoundedCornerShape(corner), color = if (connected) colors.primaryContainer else colors.surfaceContainerHighest, contentColor = front) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val face = shown?.face
            if (face != null) {
                PiScreen(
                    face,
                    shown.status?.let { "${it.face} ${it.text}" }?.trim()?.ifEmpty { null } ?: stringResource(R.string.pi_screen),
                    front,
                    Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.full_screen), onClick = enlarge).padding(24.dp)
                        .aspectRatio((face.bitmap.width.toFloat() / face.bitmap.height).coerceIn(0.5f, 4f))
                        .alpha(if (connected) 1f else 0.5f),
                )
            } else {
                Box(Modifier.fillMaxWidth().aspectRatio(2.05f), contentAlignment = Alignment.Center) {
                    if (connected) LoadingIndicator(Modifier.size(64.dp)) else Kaomoji(Mood.BORED, color = front)
                }
            }
            if (!connected && shown != null && shown.faceAt > 0) {
                Text(stringResource(R.string.last_picture, clock(shown.faceAt)), Modifier.padding(bottom = 20.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun Facts(live: Live, saved: Saved, pi: PiLive?, actions: Actions, diagnose: () -> Unit, captures: (CaptureTab) -> Unit, modifier: Modifier) =
    Column(modifier, verticalArrangement = Arrangement.spacedBy(GAP)) {
        when {
            !live.running -> {
                Group { row { Entry(it, stringResource(R.string.link_stopped), leading = { Seal(R.drawable.ic_pause) }) } }
                Buttons { Action(R.string.start_link, R.drawable.ic_play, weight = Weight.MAIN, onClick = actions.start) }
            }
            pi == null -> Disconnected(live, saved, actions, diagnose)
            else -> Connected(live, saved, pi, actions, captures)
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
    Group(modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        row { Entry(it, stringResource(R.string.not_connected), detail = stringResource(problem), leading = { Seal(R.drawable.ic_error, tone = Tone.BAD) }) }
    }
    Buttons {
        when (problem) {
            R.string.problem_permission -> Action(R.string.allow_network, R.drawable.ic_check, weight = Weight.MAIN, onClick = actions.allowNetwork)
            R.string.problem_sharing_usb -> Action(R.string.open_sharing, R.drawable.ic_usb, weight = Weight.MAIN, onClick = actions.openSharing)
            else -> Action(R.string.just_plugged, R.drawable.ic_usb, weight = Weight.MAIN, onClick = actions.plugged)
        }
        Action(R.string.find_problem, R.drawable.ic_build, onClick = diagnose)
    }
}

@Composable
private fun Connected(live: Live, saved: Saved, pi: PiLive, actions: Actions, captures: (CaptureTab) -> Unit) {
    val status = pi.status
    if (status != null) {
        val none = stringResource(R.string.no_value)
        Tiles(
            listOf(
                { m -> Tile(R.drawable.ic_key, status.captures.toString(), stringResource(R.string.captures), m, Tone.ACCENT) { captures(CaptureTab.HANDSHAKES) } },
                { m -> Tile(R.drawable.ic_wifi, status.aps.substringBefore(' ').ifBlank { none }, stringResource(R.string.access_points), m) { captures(CaptureTab.APS) } },
                { m -> Tile(R.drawable.ic_antenna, status.channel.ifBlank { none }, stringResource(R.string.channel), m) },
                { m -> Tile(R.drawable.ic_thermostat, status.temperature?.let { stringResource(R.string.degrees, it) } ?: none, stringResource(R.string.temperature), m) },
            ),
        )
    }
    val (icon, text) = when (pi.transport) {
        Transport.USB -> R.drawable.ic_usb to R.string.link_usb
        Transport.BLUETOOTH -> R.drawable.ic_bluetooth to R.string.link_bluetooth
        Transport.NETWORK -> R.drawable.ic_wifi to R.string.link_network
    }
    Group {
        row {
            Entry(
                it, stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                detail = if (pi.plain) stringResource(R.string.plain_mode) else null,
                leading = { Seal(icon, tone = Tone.GOOD) },
            )
        }
        if (!pi.plain) row { Position(it, live, saved, pi, actions) }
    }
}

@Composable
private fun Position(shapes: androidx.compose.material3.ListItemShapes, live: Live, saved: Saved, pi: PiLive, actions: Actions) {
    val facts = actions.facts(pi.transport)
    val fix = live.fix
    val shared = pi.status?.gps == "ok"
    val text = when {
        !saved.settings.gps -> stringResource(R.string.gps_off)
        !facts.gpsAllowed -> stringResource(R.string.gps_denied)
        !facts.gpsOn -> stringResource(R.string.gps_disabled)
        fix == null -> stringResource(R.string.gps_searching)
        shared -> fix.accuracy?.let { stringResource(R.string.gps_sent_accuracy, it.toInt()) } ?: stringResource(R.string.gps_sent)
        else -> stringResource(R.string.gps_sending)
    }
    val fixIt: Pair<Int, () -> Unit>? = when {
        !saved.settings.gps -> null
        !facts.gpsAllowed -> R.string.allow to actions.allowLocation
        !facts.gpsOn -> R.string.turn_on to actions.openLocation
        else -> null
    }
    Entry(
        shapes, text,
        leading = { Seal(R.drawable.ic_place, tone = if (shared && fix != null && fixIt == null && saved.settings.gps) Tone.GOOD else Tone.PLAIN) },
        trailing = fixIt?.let { (label, act) -> { FilledTonalButton(act) { Text(stringResource(label)) } } },
        lines = 2,
    )
}

// ---- start tracking

@Composable
fun BootPanel(boot: Boot, live: Live, saved: Saved, actions: Actions, diagnose: () -> Unit) {
    val now = rememberNow()
    DisposableEffect(Unit) {
        actions.watchLogs("system")
        onDispose { actions.watchLogs(null) }
    }
    val broken = boot.end == BootEnd.FAILED || boot.end == BootEnd.TIMEOUT
    val colors = MaterialTheme.colorScheme
    val front = if (broken) colors.onErrorContainer else colors.onPrimaryContainer
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(48.dp), color = if (broken) colors.errorContainer else colors.primaryContainer, contentColor = front) {
        Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Kaomoji(if (broken) Mood.LOST else if (boot.end == BootEnd.READY) Mood.AWAKE else Mood.ASLEEP, color = front)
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
                style = MaterialTheme.typography.titleMedium,
            )
            if (boot.end == null || boot.end == BootEnd.FAILED) {
                Text(duration(boot.seconds(now)), style = MaterialTheme.typography.displaySmallEmphasized, maxLines = 1)
            }
            val typical = boot.typicalSeconds
            if (boot.end == null) {
                val wave = Modifier.fillMaxWidth()
                val rest = front.copy(alpha = 0.25f)
                if (typical == null || typical <= 0) LinearWavyProgressIndicator(wave, front, rest)
                else LinearWavyProgressIndicator({ (boot.seconds(now).toFloat() / typical).coerceIn(0f, 1f) }, wave, front, rest)
            }
            Text(
                when {
                    boot.isLate(now) -> stringResource(R.string.boot_late)
                    typical == null -> stringResource(R.string.boot_no_estimate)
                    else -> stringResource(R.string.boot_estimate, duration(typical))
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    Stages(boot)
    if (boot.progress?.failed?.isNotEmpty() == true) {
        Text(stringResource(R.string.boot_failed_units, boot.progress.failed.joinToString()), Modifier.padding(horizontal = EDGE), color = colors.error)
    }
    if (live.logs.isNotEmpty()) {
        Surface(Modifier.fillMaxWidth(), shape = BLOCK, color = colors.surfaceBright) {
            Column(Modifier.padding(16.dp)) {
                live.logs.takeLast(if (boot.end == BootEnd.FAILED) 20 else 6).forEach {
                    Text(it.text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    if (boot.end == null && saved.settings.keepAwake) {
        Text(stringResource(R.string.screen_kept_on), Modifier.padding(horizontal = EDGE), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    Buttons {
        if (boot.isLate(now) || broken) Action(R.string.find_problem, R.drawable.ic_build, weight = Weight.MAIN, onClick = diagnose)
        Action(R.string.stop_following, R.drawable.ic_close, onClick = actions.cancelBoot)
    }
}

@Composable
private fun Stages(boot: Boot) = Group {
    val names = listOf(R.string.stage_pi, R.string.stage_link, R.string.stage_network, R.string.stage_services, R.string.stage_ready)
    BootStage.entries.forEachIndexed { i, stage ->
        row { shapes ->
            val done = stage in boot.reached
            val current = !done && stage == boot.stage
            val progress = boot.progress
            val detail = when {
                done -> boot.duration(stage)?.takeIf { it > 0 }?.let { duration(it) }
                current && stage == BootStage.SERVICES && progress != null && progress.total > 0 ->
                    stringResource(R.string.services_count, progress.done, progress.total)
                else -> null
            }
            Entry(
                shapes, stringResource(names[i]), enabled = done || current,
                leading = {
                    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                        when {
                            done -> Glyph(R.drawable.ic_check, stringResource(R.string.done), tint = MaterialTheme.colorScheme.primary)
                            current && boot.end == BootEnd.FAILED -> Glyph(R.drawable.ic_error, stringResource(R.string.failed), tint = MaterialTheme.colorScheme.error)
                            current && boot.end == null -> LoadingIndicator(Modifier.size(32.dp))
                            else -> Glyph(R.drawable.ic_schedule, stringResource(R.string.waiting))
                        }
                    }
                },
                trailing = detail?.let { { Text(it, style = MaterialTheme.typography.labelLarge) } },
            )
        }
    }
}
