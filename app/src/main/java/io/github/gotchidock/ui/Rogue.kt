package io.github.gotchidock.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.gotchidock.Live
import io.github.gotchidock.R
import io.github.gotchidock.Saved
import io.github.gotchidock.link.Capture
import io.github.gotchidock.link.RogueAttack
import io.github.gotchidock.link.RogueTarget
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
    var encrypted by rememberSaveable { mutableStateOf(false) }
    var portal by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val all = live.captures
    val selected = all?.firstOrNull { it.id == selectedId }
    val activeId = state?.item?.takeIf { active }
    val targetId = activeId ?: selectedId
    val activeTitle = activeId?.let { id -> all?.firstOrNull { it.id == id }?.title() }
        ?: stringResource(R.string.rogue_current)

    LaunchedEffect(online, saved.device?.id) { if (online && live.captures == null) actions.loadCaptures(false) }
    LaunchedEffect(online, saved.device?.id, targetId) {
        if (online) {
            while (true) {
                actions.refreshRogue(targetId)
                delay(2000)
            }
        }
    }

    val found = remember(all, query) { all?.filter { it.title().contains(query, ignoreCase = true) } }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        ScreenTitle(stringResource(R.string.rogue), Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                            else -> {
                                if (active) {
                                    Text(
                                        stringResource(if (state.portal) R.string.rogue_twin_active else R.string.rogue_active, activeTitle),
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    if (state.portal) Tag(R.drawable.ic_link, stringResource(R.string.rogue_portal_up), MaterialTheme.colorScheme.primary)
                                    state.target?.let { TargetInfo(it) }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        FilledTonalIconButton({
                                            scope.launch {
                                                val code = actions.stopRogue()
                                                error = code
                                                notice = null
                                            }
                                        }) { Glyph(R.drawable.ic_stop, stringResource(R.string.rogue_stop)) }
                                    }
                                } else {
                                    Text(stringResource(R.string.rogue_idle), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    state.target?.let { TargetInfo(it) }
                                    if (selected != null) {
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            FilterChip(
                                                encrypted,
                                                { encrypted = !encrypted },
                                                { Text(stringResource(R.string.rogue_encrypted)) },
                                                leadingIcon = { Glyph(R.drawable.ic_lock, null, Modifier.size(18.dp)) },
                                            )
                                            if (state.portalAvailable) FilterChip(
                                                portal,
                                                { portal = !portal },
                                                { Text(stringResource(R.string.rogue_portal)) },
                                                leadingIcon = { Glyph(R.drawable.ic_link, null, Modifier.size(18.dp)) },
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Button({ asking = "start" }, enabled = selected != null) {
                                            Glyph(R.drawable.ic_play, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text(stringResource(R.string.rogue_start))
                                        }
                                    }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        FilledTonalIconButton({ asking = "deauth" }, enabled = selected != null) {
                                            Glyph(R.drawable.ic_deauth, stringResource(R.string.rogue_deauth))
                                        }
                                        FilledTonalIconButton({ asking = "assoc" }, enabled = selected != null) {
                                            Glyph(R.drawable.ic_link, stringResource(R.string.rogue_assoc))
                                        }
                                    }
                                }
                                error?.let { Text(stringResource(rogueMessage(it)), color = MaterialTheme.colorScheme.error) }
                                notice?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.primary) }
                            }
                        }
                    }
                }
            }
            if (online) {
                item {
                    OutlinedTextField(
                        query, { query = it.take(60) },
                        Modifier.fillMaxWidth(),
                        placeholder = { Text(stringResource(R.string.search_captures)) },
                        leadingIcon = { Glyph(R.drawable.ic_search, null) },
                        trailingIcon = if (query.isEmpty()) null else {
                            { IconButton({ query = "" }) { Glyph(R.drawable.ic_close, stringResource(R.string.close_search)) } }
                        },
                        singleLine = true,
                        shape = MaterialTheme.shapes.extraLarge,
                    )
                }
                when {
                    all == null -> item { Text(stringResource(R.string.loading), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    all.isEmpty() -> item { Text(stringResource(R.string.rogue_no_captures), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    found.isNullOrEmpty() -> item { Text(stringResource(R.string.search_none), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    else -> {
                        item { Heading(stringResource(R.string.rogue_choose)) }
                        items(found, key = Capture::id) { capture ->
                            CaptureChoice(capture, (activeId ?: selectedId) == capture.id, enabled = !active) {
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
            stringResource(if (portal) R.string.rogue_twin_question else R.string.rogue_start_question),
            stringResource(if (portal) R.string.rogue_twin_detail else R.string.rogue_start_detail),
            stringResource(R.string.rogue_start), danger = true, dismiss = { asking = null },
        ) {
            asking = null
            error = null
            notice = null
            scope.launch { error = actions.startRogue(target, encrypted, portal) }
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
private fun TargetInfo(target: RogueTarget) = FlowRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    Tag(
        if (target.visible) R.drawable.ic_check else R.drawable.ic_close,
        stringResource(if (target.visible) R.string.rogue_target_visible else R.string.rogue_target_absent),
        if (target.visible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
    )
    if (target.visible) {
        target.channel?.let { Tag(R.drawable.ic_wifi, stringResource(R.string.channel_value, it)) }
        target.rssi?.let { Tag(null, stringResource(R.string.rssi_value, it)) }
        Tag(R.drawable.ic_list, stringResource(R.string.clients_value, target.clients))
        Tag(
            if (target.handshake) R.drawable.ic_link else null,
            stringResource(if (target.handshake) R.string.rogue_handshake_yes else R.string.rogue_handshake_no),
            if (target.handshake) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Tag(@DrawableRes icon: Int?, text: String, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Surface(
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

fun rogueMessage(code: String): Int = when (code) {
    "bad_request" -> R.string.rogue_error_failed
    "not_found" -> R.string.rogue_error_not_found
    "unavailable" -> R.string.rogue_error_unavailable
    "busy" -> R.string.rogue_error_busy
    "no_ap" -> R.string.rogue_error_no_ap
    "no_target" -> R.string.rogue_error_no_target
    "no_portal" -> R.string.rogue_error_no_portal
    else -> R.string.rogue_error_failed
}
