package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.gotchidock.Live
import io.github.gotchidock.R
import io.github.gotchidock.Saved
import io.github.gotchidock.link.Plugin
import kotlinx.coroutines.launch

@Composable
fun Plugins(live: Live, saved: Saved, actions: Actions, close: () -> Unit) {
    BackHandler(onBack = close)
    val pi = live.pis[saved.device?.id]
    val online = pi != null && !pi.plain
    var plugins by remember { mutableStateOf<List<Plugin>?>(null) }
    var error by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Plugin?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(online) {
        if (online) {
            plugins = actions.listPlugins()
            error = plugins == null
        }
    }
    val known = plugins
    when {
        !online -> Screen(stringResource(R.string.plugins), close) { Empty(stringResource(R.string.plugins_offline), Modifier.padding(it)) }
        error -> Screen(stringResource(R.string.plugins), close) { Empty(stringResource(R.string.plugins_failed), Modifier.padding(it), Mood.LOST) }
        known == null -> Screen(stringResource(R.string.plugins), close) { Empty(stringResource(R.string.loading), Modifier.padding(it), busy = true) }
        known.isEmpty() -> Screen(stringResource(R.string.plugins), close) { Empty(stringResource(R.string.plugins_none), Modifier.padding(it), Mood.SAD) }
        else -> ScrollScreen(stringResource(R.string.plugins), close) {
            if (notice) Group { row { Entry(it, stringResource(R.string.plugin_restarting), leading = { Seal(R.drawable.ic_restart, tone = Tone.ACCENT) }, lines = 3) } }
            Group {
                known.forEach { plugin ->
                    row {
                        SwitchEntry(
                            it, plugin.name, R.drawable.ic_plugins, plugin.enabled,
                            detail = if (plugin.running) stringResource(R.string.plugin_running) else null,
                            tone = if (plugin.running) Tone.GOOD else Tone.PLAIN,
                        ) { asking = plugin }
                    }
                }
            }
        }
    }
    asking?.let { plugin ->
        val enable = !plugin.enabled
        Confirm(
            stringResource(if (enable) R.string.plugin_enable_question else R.string.plugin_disable_question, plugin.name),
            stringResource(R.string.plugin_toggle_detail), stringResource(R.string.restart),
            danger = !enable, dismiss = { asking = null },
        ) {
            asking = null
            scope.launch {
                if (actions.togglePlugin(plugin.name, enable) == null) {
                    plugins = plugins?.map { if (it.name == plugin.name) it.copy(enabled = enable) else it }
                    notice = true
                }
            }
        }
    }
}
