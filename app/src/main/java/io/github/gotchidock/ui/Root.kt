package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.gotchidock.EventKind
import io.github.gotchidock.Live
import io.github.gotchidock.R
import io.github.gotchidock.Saved
import io.github.gotchidock.link.Pairing
import io.github.gotchidock.link.Transport

enum class Tab(val label: Int, val icon: Int) {
    HOME(R.string.home, R.drawable.ic_face),
    CAPTURES(R.string.captures, R.drawable.ic_wifi),
    LOGS(R.string.logs, R.drawable.ic_logs),
    ROGUE(R.string.rogue, R.drawable.ic_rogue),
    SETTINGS(R.string.settings, R.drawable.ic_tune),
}

enum class Over { NONE, SETUP, DIAGNOSIS, FACE, PLUGINS, EVENTS }

@Composable
fun Root(live: Live, saved: Saved, pairing: Pairing, actions: Actions, startTab: Tab = Tab.HOME) {
    var tab by rememberSaveable { mutableStateOf(startTab) }
    var over by rememberSaveable { mutableStateOf(Over.NONE) }
    var way by rememberSaveable { mutableStateOf(Transport.USB) }
    var captureTab by rememberSaveable { mutableStateOf(CaptureTab.HANDSHAKES) }
    var capture by rememberSaveable { mutableStateOf<String?>(null) }
    val holder = rememberSaveableStateHolder()
    val diagnose = {
        way = live.last[saved.device?.id]?.transport ?: way
        over = Over.DIAGNOSIS
    }
    val showCaptures = { which: CaptureTab, id: String? ->
        captureTab = which
        capture = id
        over = Over.NONE
        tab = Tab.CAPTURES
    }
    val shown = if (saved.devices.isEmpty() && over == Over.NONE && tab == Tab.HOME) Over.SETUP else over
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Arrive(shown) {
            when (shown) {
                Over.SETUP -> Setup(live, saved, pairing, actions, canLeave = saved.devices.isNotEmpty()) { over = Over.NONE; tab = Tab.HOME }
                Over.DIAGNOSIS -> Diagnosis(live, saved, actions, way, { way = it }) { over = Over.NONE }
                Over.PLUGINS -> Plugins(live, saved, actions) { over = Over.NONE }
                Over.FACE -> FullScreen(live, saved) { over = Over.NONE }
                Over.EVENTS -> Events(live, actions, close = { over = Over.NONE }) { event ->
                    if (event.deviceId != null && event.deviceId != saved.device?.id) actions.select(event.deviceId)
                    when (event.kind) {
                        EventKind.CAPTURE -> showCaptures(CaptureTab.HANDSHAKES, event.captureId)
                        EventKind.CONNECTED -> { over = Over.NONE; tab = Tab.HOME }
                        EventKind.LOST, EventKind.BOOT_FAILED -> diagnose()
                    }
                }
                Over.NONE -> {
                    BackHandler(tab != Tab.HOME) { tab = Tab.HOME }
                    NavigationSuiteScaffold(
                        navigationItems = {
                            Tab.entries.forEach { t ->
                                NavigationSuiteItem(
                                    selected = t == tab,
                                    onClick = { tab = t },
                                    icon = { Glyph(t.icon, null) },
                                    label = { Capped { Text(stringResource(t.label), maxLines = 1, softWrap = false) } },
                                )
                            }
                        },
                        navigationSuiteColors = NavigationSuiteDefaults.colors(
                            wideNavigationRailColors = WideNavigationRailDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        ),
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Arrive(tab) {
                            holder.SaveableStateProvider(tab) {
                                when (tab) {
                                    Tab.HOME -> Home(live, saved, actions, diagnose, enlarge = { over = Over.FACE }, events = { over = Over.EVENTS }) { showCaptures(it, null) }
                                    Tab.CAPTURES -> Captures(live, saved, actions, captureTab, { captureTab = it }, capture) { capture = it }
                                    Tab.LOGS -> Logs(live, saved, actions)
                                    Tab.ROGUE -> Rogue(live, saved, actions)
                                    Tab.SETTINGS -> SettingsScreen(live, saved, actions, add = { over = Over.SETUP }, diagnose = diagnose, plugins = { over = Over.PLUGINS })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
