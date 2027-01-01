package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.gotchidock.Event
import io.github.gotchidock.EventKind
import io.github.gotchidock.Live
import io.github.gotchidock.R

/** The bell, with the number of unread lines. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Bell(unseen: Int, open: () -> Unit) {
    val spoken = if (unseen > 0) stringResource(R.string.notifications_count, unseen) else stringResource(R.string.notifications)
    IconButton(open, shapes = IconButtonDefaults.shapes(), modifier = Modifier.semantics { contentDescription = spoken }) {
        BadgedBox(badge = { if (unseen > 0) Badge(Modifier.clearAndSetSemantics {}) { Capped { Text(if (unseen > 9) "9+" else unseen.toString()) } } }) {
            Glyph(R.drawable.ic_notifications, null)
        }
    }
}

@Composable
fun Events(live: Live, actions: Actions, close: () -> Unit, open: (Event) -> Unit) {
    BackHandler(onBack = close)
    // Also for what arrives while the list is on screen.
    LaunchedEffect(live.unseen) { if (live.unseen > 0) actions.seen() }
    Screen(
        stringResource(R.string.notifications), close,
        actions = { if (live.events.isNotEmpty()) BarButton(R.drawable.ic_delete, stringResource(R.string.clear_all), onClick = actions.clearEvents) },
    ) { inner ->
        if (live.events.isEmpty()) {
            Empty(stringResource(R.string.notifications_none), Modifier.padding(inner), Mood.ASLEEP)
            return@Screen
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(inner),
            contentPadding = PaddingValues(start = EDGE, end = EDGE, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            itemsIndexed(live.events, key = { _, e -> e.id }) { i, event ->
                val (icon, text, tone) = when (event.kind) {
                    EventKind.CAPTURE -> Triple(R.drawable.ic_key, R.string.event_capture, Tone.ACCENT)
                    EventKind.CONNECTED -> Triple(R.drawable.ic_link, R.string.event_connected, Tone.GOOD)
                    EventKind.LOST -> Triple(R.drawable.ic_deauth, R.string.event_lost, Tone.PLAIN)
                    EventKind.BOOT_FAILED -> Triple(R.drawable.ic_error, R.string.event_boot_failed, Tone.BAD)
                }
                Entry(
                    segment(i, live.events.size), event.name, Modifier.animateItem(),
                    detail = stringResource(text),
                    onClick = { open(event) },
                    leading = { Seal(icon, tone = tone) },
                    trailing = { Text(clock(event.at), style = MaterialTheme.typography.labelMedium) },
                )
            }
        }
    }
}
