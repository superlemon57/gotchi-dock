package io.github.gotchidock.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.gotchidock.Live
import io.github.gotchidock.R
import io.github.gotchidock.Saved
import io.github.gotchidock.link.Capture
import io.github.gotchidock.link.RogueAttack
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun Rogue(live: Live, saved: Saved, actions: Actions) {
    val pi = live.pis[saved.device?.id]
    val online = pi != null && !pi.plain
    val state = live.rogue
    val available = state?.available == true
    val active = state?.active == true
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val all = live.captures
    val selected = all?.firstOrNull { it.id == selectedId }
    val activeTitle = state?.item?.let { id -> all?.firstOrNull { it.id == id }?.title() }
        ?: stringResource(R.string.rogue_current)

    LaunchedEffect(online, saved.device?.id) { if (online && live.captures == null) actions.loadCaptures(false) }
    LaunchedEffect(online, saved.device?.id) {
        if (online) {
            while (true) {
                actions.refreshRogue()
                delay(2000)
            }
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        ScreenTitle(stringResource(R.string.rogue), Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                        Text(
                            stringResource(R.string.rogue_lab),
                            Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    Heading(stringResource(R.string.rogue_beacon))
                    when {
                        !online -> Text(
                            stringResource(if (pi?.plain == true) R.string.rogue_need_plugin else R.string.rogue_offline),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        state == null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(stringResource(R.string.rogue_waiting))
                        }
                        !state.available -> Text(stringResource(R.string.rogue_unavailable), color = MaterialTheme.colorScheme.error)
                        active -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.rogue_active, activeTitle), style = MaterialTheme.typography.titleMedium)
                            Button({
                                scope.launch {
                                    val code = actions.stopRogue()
                                    error = code
                                    notice = null
                                }
                            }) { Text(stringResource(R.string.rogue_stop)) }
                        }
                        else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.rogue_idle), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button({ asking = "start" }, enabled = selected != null) { Text(stringResource(R.string.rogue_start)) }
                        }
                    }
                    if (online && available && !active) {
                        Heading(stringResource(R.string.rogue_attacks), Modifier.padding(top = 4.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton({ asking = "deauth" }, enabled = selected != null) { Text(stringResource(R.string.rogue_deauth)) }
                            OutlinedButton({ asking = "assoc" }, enabled = selected != null) { Text(stringResource(R.string.rogue_assoc)) }
                        }
                    }
                    error?.let { Text(stringResource(rogueMessage(it)), color = MaterialTheme.colorScheme.error) }
                    notice?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.primary) }
                }
            }
            if (online) {
                when {
                    all == null -> item { Text(stringResource(R.string.loading), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    all.isEmpty() -> item { Text(stringResource(R.string.rogue_no_captures), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    else -> {
                        item { Heading(stringResource(R.string.rogue_choose)) }
                        items(all, key = Capture::id) { capture ->
                            CaptureChoice(capture, selectedId == capture.id, enabled = !active) {
                                selectedId = capture.id
                                error = null
                                notice = null
                            }
                        }
                        if (all.size < live.capturesTotal) {
                            item {
                                LaunchedEffect(all.size) { actions.loadCaptures(true) }
                                Text(stringResource(R.string.loading), Modifier.padding(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    val target = selected
    when (asking) {
        "start" -> if (target != null) Confirm(
            stringResource(R.string.rogue_start_question), stringResource(R.string.rogue_start_detail),
            stringResource(R.string.rogue_start), danger = true, dismiss = { asking = null },
        ) {
            asking = null
            error = null
            notice = null
            scope.launch { error = actions.startRogue(target) }
        }
        "deauth" -> if (target != null) Confirm(
            stringResource(R.string.rogue_deauth_question), stringResource(R.string.rogue_deauth_detail),
            stringResource(R.string.rogue_deauth), danger = true, dismiss = { asking = null },
        ) {
            asking = null
            error = null
            notice = null
            scope.launch {
                val code = actions.attackRogue(target, RogueAttack.DEAUTH)
                error = code
                if (code == null) notice = R.string.rogue_attack_sent
            }
        }
        "assoc" -> if (target != null) Confirm(
            stringResource(R.string.rogue_assoc_question), stringResource(R.string.rogue_assoc_detail),
            stringResource(R.string.rogue_assoc), danger = true, dismiss = { asking = null },
        ) {
            asking = null
            error = null
            notice = null
            scope.launch {
                val code = actions.attackRogue(target, RogueAttack.ASSOC)
                error = code
                if (code == null) notice = R.string.rogue_attack_sent
            }
        }
    }
}

@Composable
private fun CaptureChoice(capture: Capture, chosen: Boolean, enabled: Boolean, choose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(chosen, enabled = enabled, role = Role.RadioButton, onClick = choose).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(chosen, null, Modifier.padding(12.dp), enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(capture.title(), style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Text(dateTime(capture.time), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun rogueMessage(code: String): Int = when (code) {
    "bad_request" -> R.string.rogue_error_failed
    "not_found" -> R.string.rogue_error_not_found
    "unavailable" -> R.string.rogue_error_unavailable
    "busy" -> R.string.rogue_error_busy
    "no_ap" -> R.string.rogue_error_no_ap
    "no_target" -> R.string.rogue_error_no_target
    else -> R.string.rogue_error_failed
}
