package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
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

enum class Over { NONE, SETUP, DIAGNOSIS, FACE, PLUGINS }

@Composable
fun Root(live: Live, saved: Saved, pairing: Pairing, actions: Actions, startTab: Tab = Tab.HOME) {
    var tab by rememberSaveable { mutableStateOf(startTab) }
    var over by rememberSaveable { mutableStateOf(Over.NONE) }
    var way by rememberSaveable { mutableStateOf(Transport.USB) }
    val diagnose = {
        way = live.last[saved.device?.id]?.transport ?: way
        over = Over.DIAGNOSIS
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        when {
            over == Over.SETUP || saved.devices.isEmpty() && over == Over.NONE && tab == Tab.HOME ->
                Setup(live, saved, pairing, actions, canLeave = saved.devices.isNotEmpty()) { over = Over.NONE; tab = Tab.HOME }
            over == Over.DIAGNOSIS -> Diagnosis(live, saved, actions, way, { way = it }) { over = Over.NONE }
            over == Over.PLUGINS -> Plugins(live, saved, actions) { over = Over.NONE }
            over == Over.FACE -> FullScreen(live, saved) { over = Over.NONE }
            else -> {
                BackHandler(tab != Tab.HOME) { tab = Tab.HOME }
                val holder = rememberSaveableStateHolder()
                NavigationSuiteScaffold(
                    navigationSuiteItems = {
                        Tab.entries.forEach { t ->
                            item(
                                selected = t == tab,
                                onClick = { tab = t },
                                icon = { Glyph(t.icon, null) },
                                label = { TabLabel(stringResource(t.label)) },
                            )
                        }
                    },
                ) {
                    holder.SaveableStateProvider(tab) {
                        when (tab) {
                            Tab.HOME -> Home(live, saved, actions, diagnose) { over = Over.FACE }
                            Tab.CAPTURES -> Captures(live, saved, actions)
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

/** Five labels only fit the bar up to 1.3 times the normal size. Screens themselves follow the full font size. */
@Composable
private fun TabLabel(text: String) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f))) {
        Text(text, maxLines = 1, softWrap = false)
    }
}
