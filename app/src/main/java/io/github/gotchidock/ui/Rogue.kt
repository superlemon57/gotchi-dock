package io.github.gotchidock.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.gotchidock.Live
import io.github.gotchidock.R
import io.github.gotchidock.Saved
import io.github.gotchidock.link.RogueAttack
import io.github.gotchidock.link.RogueState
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

    Screen(stringResource(R.string.rogue)) { inner ->
        val padded = Modifier.padding(inner)
        when {
            pi?.plain == true -> return@Screen Empty(stringResource(R.string.rogue_need_plugin), padded)
            !online -> return@Screen Empty(stringResource(R.string.rogue_offline), padded, Mood.ASLEEP)
            state == null -> return@Screen Empty(stringResource(R.string.rogue_waiting), padded, busy = true)
            !available -> return@Screen Empty(stringResource(R.string.rogue_unavailable), padded, Mood.LOST)
        }
        Box(padded.fillMaxSize(), contentAlignment = Alignment.TopStart) {
            LazyColumn(
                Modifier.widthIn(max = 720.dp).fillMaxSize(),
                contentPadding = PaddingValues(start = EDGE, end = EDGE, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                item {
                    Column(Modifier.padding(bottom = GAP), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Stage(
                            if (active) stringResource(if (state.portal) R.string.rogue_twin_active else R.string.rogue_active, activeTitle)
                            else selected?.title() ?: stringResource(R.string.rogue_idle),
                            if (active) Mood.COOL else if (selected != null) Mood.LOOKING else Mood.ASLEEP, active, state.portal, state.target,
                        )
                        if (active) {
                            Buttons {
                                Action(R.string.rogue_stop, R.drawable.ic_stop, weight = Weight.MAIN) {
                                    scope.launch {
                                        error = actions.stopRogue()
                                        notice = null
                                    }
                                }
                            }
                        } else {
                            if (selected != null) {
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!portal) FilterChip(
                                        encrypted, { encrypted = !encrypted }, { Text(stringResource(R.string.rogue_encrypted)) },
                                        leadingIcon = { Glyph(if (encrypted) R.drawable.ic_check else R.drawable.ic_lock, null, Modifier.size(18.dp)) },
                                    )
                                    if (state.portalAvailable) FilterChip(
                                        portal, { portal = !portal }, { Text(stringResource(R.string.rogue_portal)) },
                                        leadingIcon = { Glyph(if (portal) R.drawable.ic_check else R.drawable.ic_public, null, Modifier.size(18.dp)) },
                                    )
                                }
                            }
                            Buttons { Action(R.string.rogue_start, R.drawable.ic_play, weight = Weight.MAIN, enabled = selected != null) { asking = "start" } }
                            Buttons {
                                Action(R.string.rogue_deauth, R.drawable.ic_deauth, enabled = selected != null) { asking = "deauth" }
                                Action(R.string.rogue_assoc, R.drawable.ic_link, enabled = selected != null) { asking = "assoc" }
                            }
                        }
                        error?.let { Problem(rogueMessage(it)) }
                        notice?.let { text -> Group { row { Entry(it, stringResource(text), leading = { Seal(R.drawable.ic_check, tone = Tone.GOOD) }) } } }
                    }
                }
                if (active && state.twin) item { Diagnostics(state) }
                if (!active) item {
                    Column(Modifier.padding(bottom = 8.dp)) {
                        Heading(stringResource(R.string.rogue_choose))
                        SearchField(query, stringResource(R.string.search_captures)) { query = it }
                    }
                }
                if (!active) when {
                    all == null -> item { Note(R.string.loading) }
                    all.isEmpty() -> item { Note(R.string.rogue_no_captures) }
                    found.isNullOrEmpty() -> item { Note(R.string.search_none) }
                    else -> {
                        itemsIndexed(found, key = { _, c -> c.id }) { i, capture ->
                            val chosen = targetId == capture.id
                            Entry(
                                segment(i, found.size), capture.title(),
                                Modifier.semantics {
                                    role = Role.RadioButton
                                    this.selected = chosen
                                },
                                detail = dateTime(capture.time),
                                onClick = {
                                    selectedId = capture.id
                                    error = null
                                    notice = null
                                },
                                enabled = !active, selected = chosen,
                                leading = { KindSeal(capture.kind) },
                                trailing = { RadioButton(chosen, null, enabled = !active) },
                            )
                        }
                        if (all.size < live.capturesTotal) {
                            item {
                                LaunchedEffect(all.size) { actions.loadCaptures(true) }
                                Note(R.string.loading)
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
private fun Note(text: Int) = Text(stringResource(text), Modifier.padding(EDGE), color = MaterialTheme.colorScheme.onSurfaceVariant)

/** What the evil twin is catching while it runs: who joined, who got an address, what
 * they asked for, and what they typed into the portal. For an authorised test. */
@Composable
private fun Diagnostics(state: RogueState) = Column(
    Modifier.padding(bottom = GAP), verticalArrangement = Arrangement.spacedBy(GAP),
) {
    Section(R.string.twin_clients, state.clients.size) {
        if (state.clients.isEmpty()) row { Entry(it, stringResource(R.string.twin_none), leading = { Seal(R.drawable.ic_group) }) }
        else state.clients.forEach { c ->
            row { Entry(it, c.id.take(8), detail = c.rssi?.let { r -> stringResource(R.string.rssi_value, r) }, leading = { Seal(R.drawable.ic_group) }) }
        }
    }
    Section(R.string.twin_leases, state.leases.size) {
        if (state.leases.isEmpty()) row { Entry(it, stringResource(R.string.twin_none), leading = { Seal(R.drawable.ic_place, tone = Tone.ACCENT) }) }
        else state.leases.forEach { l ->
            row { Entry(it, l.ip, detail = l.name.ifEmpty { null }, leading = { Seal(R.drawable.ic_place, tone = Tone.ACCENT) }) }
        }
    }
    Section(R.string.twin_queries, state.queries.size) {
        if (state.queries.isEmpty()) row { Entry(it, stringResource(R.string.twin_none), leading = { Seal(R.drawable.ic_public) }) }
        else state.queries.forEach { q -> row { Entry(it, q, leading = { Seal(R.drawable.ic_public) }) } }
    }
    Section(R.string.twin_captured, state.captured.size) {
        if (state.captured.isEmpty()) row { Entry(it, stringResource(R.string.twin_none), leading = { Seal(R.drawable.ic_key, tone = Tone.BAD) }) }
        else state.captured.forEach { c ->
            row { Entry(it, c.password, detail = c.user.ifEmpty { null }, leading = { Seal(R.drawable.ic_key, tone = Tone.BAD) }) }
        }
    }
}

/** A diagnostics block: its heading carries a live count of what the twin has caught. */
@Composable
private fun Section(@androidx.annotation.StringRes label: Int, count: Int, build: GroupScope.() -> Unit) = Column(
    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
) {
    Heading(if (count > 0) stringResource(label) + "  ·  " + count else stringResource(label))
    Group(build = build)
}

/** What the Pi is doing. Red from edge to edge while it transmits, so it cannot be forgotten. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Stage(title: String, mood: String, active: Boolean, portal: Boolean, target: RogueTarget?) {
    val colors = MaterialTheme.colorScheme
    val back by animateColorAsState(if (active) colors.errorContainer else colors.surfaceBright, MaterialTheme.motionScheme.slowEffectsSpec(), label = "stage")
    val front = if (active) colors.onErrorContainer else colors.onSurface
    val corner by animateDpAsState(if (active) 48.dp else 24.dp, MaterialTheme.motionScheme.slowSpatialSpec(), label = "corner")
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(corner), back, front) {
        Column(Modifier.padding(24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            Kaomoji(mood, color = if (active) front else colors.primary)
            Text(title, style = MaterialTheme.typography.titleMediumEmphasized, textAlign = TextAlign.Center)
            if (portal || target != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (active && portal) Mark(R.drawable.ic_public, stringResource(R.string.rogue_portal_up))
                    if (target != null) {
                        Mark(
                            if (target.visible) R.drawable.ic_check else R.drawable.ic_close,
                            stringResource(if (target.visible) R.string.rogue_target_visible else R.string.rogue_target_absent),
                        )
                        if (target.visible) {
                            target.channel?.let { Mark(R.drawable.ic_antenna, stringResource(R.string.channel_value, it)) }
                            target.rssi?.let { Mark(R.drawable.ic_wifi, stringResource(R.string.rssi_value, it)) }
                            Mark(R.drawable.ic_group, stringResource(R.string.clients_value, target.clients))
                            Mark(R.drawable.ic_key, stringResource(if (target.handshake) R.string.rogue_handshake_yes else R.string.rogue_handshake_no))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Mark(@DrawableRes icon: Int, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    Glyph(icon, null, Modifier.size(18.dp))
    Text(text, style = MaterialTheme.typography.labelLarge)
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
