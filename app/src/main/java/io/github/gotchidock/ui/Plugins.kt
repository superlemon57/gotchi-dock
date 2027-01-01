package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Readable(spacing = 8) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Back(close)
                ScreenTitle(stringResource(R.string.plugins))
            }
            when {
                !online -> Text(stringResource(R.string.plugins_offline), color = MaterialTheme.colorScheme.onSurfaceVariant)
                plugins == null && !error -> Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() }
                error || plugins == null -> Text(stringResource(R.string.plugins_failed), color = MaterialTheme.colorScheme.error)
                plugins!!.isEmpty() -> Text(stringResource(R.string.plugins_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> {
                    if (notice) Text(stringResource(R.string.plugin_restarting), color = MaterialTheme.colorScheme.primary)
                    plugins!!.forEach { plugin -> PluginRow(plugin) { asking = plugin } }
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

@Composable
private fun PluginRow(plugin: Plugin, toggle: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Glyph(
        R.drawable.ic_plugins, null, Modifier.size(24.dp),
        if (plugin.running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Column(Modifier.weight(1f)) {
        Text(plugin.name, style = MaterialTheme.typography.bodyLarge)
        if (plugin.running) Text(stringResource(R.string.plugin_running), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(plugin.enabled, { toggle() })
}
