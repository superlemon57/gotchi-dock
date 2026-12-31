package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.gotchidock.Check
import io.github.gotchidock.Live
import io.github.gotchidock.R
import io.github.gotchidock.Result
import io.github.gotchidock.Saved
import io.github.gotchidock.diagnose
import io.github.gotchidock.link.Pairing
import io.github.gotchidock.link.PlainWeb
import io.github.gotchidock.link.Transport
import kotlinx.coroutines.launch

enum class Page { WAY, CONNECT, PLUGIN, PAIR, PLAIN, POSITION }

const val REPOSITORY = "https://github.com/superlemon57/gotchi-dock"

val INSTALL = """
    # /etc/pwnagotchi/config.toml: add this address to custom_plugin_repos
    $REPOSITORY/archive/main.zip

    sudo pwnagotchi plugins update
    sudo pwnagotchi plugins install gotchidock
    sudo systemctl restart pwnagotchi
""".trimIndent()

@Composable
fun Setup(live: Live, saved: Saved, pairing: Pairing, actions: Actions, canLeave: Boolean, startPage: Page = Page.WAY, done: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(startPage) }
    var way by rememberSaveable { mutableStateOf(Transport.USB) }
    val back = {
        page = when (page) {
            Page.WAY, Page.CONNECT -> Page.WAY
            Page.PLUGIN -> Page.CONNECT
            Page.PAIR, Page.PLAIN -> Page.PLUGIN
            Page.POSITION -> Page.POSITION
        }
    }
    BackHandler(page != Page.WAY || canLeave) { if (page == Page.WAY || page == Page.POSITION) done() else back() }
    LaunchedEffect(pairing) { if (pairing is Pairing.Done) page = Page.POSITION }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Readable(spacing = 20) {
            if (page != Page.WAY || canLeave) {
                Back { if (page == Page.WAY || page == Page.POSITION) done() else back() }
            }
            when (page) {
                Page.WAY -> ChooseWay {
                    way = it
                    if (it == Transport.NETWORK) actions.settings { s -> s.copy(network = true) }
                    actions.start()
                    page = Page.CONNECT
                }
                Page.CONNECT -> Connect(live, way, actions) { page = Page.PLUGIN }
                Page.PLUGIN -> InstallPlugin(way, actions, plain = { page = Page.PLAIN }) { page = Page.PAIR }
                Page.PAIR -> Pair(way, pairing, actions)
                Page.PLAIN -> Plain(actions, done)
                Page.POSITION -> Position(saved, actions, way, done)
            }
        }
    }
}

@Composable
private fun Title(text: Int) = Text(stringResource(text), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)

@Composable
private fun ChooseWay(choose: (Transport) -> Unit) {
    Title(R.string.setup_way)
    listOf(
        Triple(Transport.USB, R.drawable.ic_usb, R.string.way_usb to R.string.way_usb_detail),
        Triple(Transport.BLUETOOTH, R.drawable.ic_bluetooth, R.string.way_bluetooth to R.string.way_bluetooth_detail),
        Triple(Transport.NETWORK, R.drawable.ic_wifi, R.string.way_network to R.string.way_network_detail),
    ).forEach { (way, icon, texts) ->
        Surface({ choose(way) }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(Modifier.padding(24.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(icon, null, Modifier.size(32.dp), MaterialTheme.colorScheme.primary)
                Column {
                    Text(stringResource(texts.first), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(texts.second), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Connect(live: Live, way: Transport, actions: Actions, next: () -> Unit) {
    rememberNow()
    val facts = actions.facts(way)
    val steps = diagnose(facts).filter { it.check in setOf(Check.PERMISSION, Check.USB, Check.SHARING) }
    Title(R.string.setup_connect)
    Text(
        stringResource(
            when (way) {
                Transport.USB -> R.string.setup_usb
                Transport.BLUETOOTH -> R.string.setup_bluetooth
                Transport.NETWORK -> R.string.setup_network
            },
        ),
    )
    steps.forEach { StepRow(it, way, facts.usbOther, actions) }
    if (way == Transport.USB && live.boot == null && !facts.usbPi) {
        FilledTonalButton(actions.plugged) { Text(stringResource(R.string.just_plugged)) }
    }
    live.boot?.let { if (it.end == null) Text(stringResource(R.string.boot_elapsed, duration(it.seconds(rememberNow())))) }
    Button(next, enabled = steps.all { it.result == Result.OK }) { Text(stringResource(R.string.next)) }
}

@Composable
private fun InstallPlugin(way: Transport, actions: Actions, plain: () -> Unit, next: () -> Unit) {
    Title(R.string.setup_plugin)
    Text(stringResource(R.string.setup_plugin_detail))
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        SelectionContainer {
            Text(
                INSTALL + if (way == Transport.NETWORK) "\n\n# config.toml\nmain.plugins.gotchidock.listen = true" else "",
                Modifier.fillMaxWidth().padding(16.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    OutlinedButton({ actions.copy(INSTALL, false) }) { Text(stringResource(R.string.copy_commands)) }
    Button(next) { Text(stringResource(R.string.plugin_installed)) }
    TextButton(plain) { Text(stringResource(R.string.use_without_plugin)) }
}

@Composable
private fun Pair(way: Transport, pairing: Pairing, actions: Actions) {
    DisposableEffect(Unit) {
        actions.openPairing()
        onDispose {
            actions.closePairing()
            actions.setPairingAddress(null)
        }
    }
    var code by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(pairing) { if (pairing !is Pairing.NeedsCode) code = "" }
    Title(R.string.setup_pair)
    if (way == Transport.NETWORK && pairing == Pairing.Waiting) {
        OutlinedTextField(address, { address = it.trim().take(253) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.pi_address)) }, singleLine = true)
        Button({ actions.setPairingAddress(address) }, enabled = PlainWeb.isHost(address)) { Text(stringResource(R.string.connect)) }
    }
    val message = when (pairing) {
        Pairing.Closed, Pairing.Waiting -> stringResource(R.string.pair_waiting)
        is Pairing.NeedsCode -> stringResource(R.string.pair_code)
        Pairing.Checking -> stringResource(R.string.pair_checking)
        is Pairing.WrongCode -> stringResource(R.string.pair_wrong)
        is Pairing.Locked -> stringResource(R.string.pair_locked, duration(pairing.seconds.toLong()))
        Pairing.Refused -> stringResource(R.string.pair_refused)
        Pairing.Expired -> stringResource(R.string.pair_expired)
        is Pairing.Done -> stringResource(R.string.pair_done, pairing.name)
    }
    val bad = pairing is Pairing.WrongCode || pairing is Pairing.Locked || pairing == Pairing.Refused || pairing == Pairing.Expired
    Text(
        message,
        Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        style = MaterialTheme.typography.bodyLarge,
        color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
    if (pairing is Pairing.NeedsCode) {
        OutlinedTextField(
            code, { code = it.filter(Char::isDigit).take(6) },
            label = { Text(stringResource(R.string.code)) },
            textStyle = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            singleLine = true,
        )
        Button({ actions.submitCode(code) }, enabled = code.length == 6) { Text(stringResource(R.string.pair)) }
    } else if (!bad && pairing !is Pairing.Done) {
        CircularProgressIndicator()
    }
}

@Composable
private fun Plain(actions: Actions, done: () -> Unit) {
    val scope = rememberCoroutineScope()
    var address by rememberSaveable { mutableStateOf("") }
    var user by rememberSaveable { mutableStateOf("") }
    // Not saveable: saved state may be written to disk.
    val password = remember { TextFieldState() }
    var searching by remember { mutableStateOf(false) }
    var missed by remember { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf<Boolean?>(null) }
    Title(R.string.setup_plain)
    Text(stringResource(R.string.setup_plain_detail))
    OutlinedTextField(address, { address = it.trim().take(253) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.pi_address)) }, singleLine = true)
    OutlinedButton(
        {
            searching = true
            scope.launch {
                val found = actions.findWeb()
                missed = found == null
                if (found != null) address = found
                searching = false
            }
        },
        enabled = !searching,
    ) { Text(stringResource(if (searching) R.string.searching else R.string.find_address)) }
    if (missed) Text(stringResource(R.string.find_failed), color = MaterialTheme.colorScheme.error)
    OutlinedTextField(user, { user = it.take(100) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.web_user)) }, singleLine = true)
    OutlinedSecureTextField(password, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.web_password)) })
    Button({ asking = false }, enabled = PlainWeb.isHost(address)) { Text(stringResource(R.string.use_web)) }
    OutlinedButton({ asking = true }, enabled = PlainWeb.isHost(address)) { Text(stringResource(R.string.use_pwndroid)) }
    asking?.let { pwnDroid ->
        Confirm(
            stringResource(R.string.plain_question),
            stringResource(if (pwnDroid) R.string.plain_pwndroid_detail else R.string.plain_web_detail),
            stringResource(R.string.plain_accept), danger = true, dismiss = { asking = null },
        ) {
            actions.addPlain(address, user, password.text.toString().take(200), pwnDroid)
            done()
        }
    }
}

@Composable
private fun Position(saved: Saved, actions: Actions, way: Transport, done: () -> Unit) {
    rememberNow()
    val allowed = actions.facts(way).gpsAllowed
    Title(R.string.setup_position)
    Text(stringResource(R.string.setup_position_detail, saved.device?.name.orEmpty()))
    if (allowed) {
        Line(R.drawable.ic_check, stringResource(R.string.position_allowed), tint = MaterialTheme.colorScheme.primary)
        Button(done) { Text(stringResource(R.string.finish)) }
    } else {
        Button(actions.allowLocation) { Text(stringResource(R.string.allow_location)) }
        TextButton({ actions.settings { it.copy(gps = false) }; done() }) { Text(stringResource(R.string.without_position)) }
    }
}
