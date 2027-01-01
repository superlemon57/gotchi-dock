package io.github.gotchidock.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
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
    val leave = { if (page == Page.WAY || page == Page.POSITION) done() else back() }
    val title = when (page) {
        Page.WAY -> R.string.setup_way
        Page.CONNECT -> R.string.setup_connect
        Page.PLUGIN -> R.string.setup_plugin
        Page.PAIR -> R.string.setup_pair
        Page.PLAIN -> R.string.setup_plain
        Page.POSITION -> R.string.setup_position
    }
    Arrive(page) {
        ScrollScreen(stringResource(title), leave.takeIf { page != Page.WAY || canLeave }) {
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

/** A large face at the top of a step. */
@Composable
private fun Hero(mood: String) = Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) { Kaomoji(mood) }

@Composable
private fun ChooseWay(choose: (Transport) -> Unit) {
    Hero(Mood.LOOKING)
    Group {
        listOf(
            Triple(Transport.USB, R.drawable.ic_usb, R.string.way_usb to R.string.way_usb_detail),
            Triple(Transport.BLUETOOTH, R.drawable.ic_bluetooth, R.string.way_bluetooth to R.string.way_bluetooth_detail),
            Triple(Transport.NETWORK, R.drawable.ic_wifi, R.string.way_network to R.string.way_network_detail),
        ).forEach { (way, icon, texts) ->
            row {
                Entry(
                    it, stringResource(texts.first), detail = stringResource(texts.second), onClick = { choose(way) },
                    leading = { Seal(icon, tone = Tone.GOOD) }, trailing = { Glyph(R.drawable.ic_forward, null) },
                )
            }
        }
    }
}

@Composable
private fun Connect(live: Live, way: Transport, actions: Actions, next: () -> Unit) {
    rememberNow()
    val facts = actions.facts(way)
    val steps = diagnose(facts).filter { it.check in setOf(Check.PERMISSION, Check.USB, Check.SHARING) }
    Text(
        stringResource(
            when (way) {
                Transport.USB -> R.string.setup_usb
                Transport.BLUETOOTH -> R.string.setup_bluetooth
                Transport.NETWORK -> R.string.setup_network
            },
        ),
    )
    Group { steps.forEach { step -> row { StepEntry(it, step, way, facts.usbOther, actions) } } }
    live.boot?.let { if (it.end == null) Text(stringResource(R.string.boot_elapsed, duration(it.seconds(rememberNow())))) }
    Buttons {
        if (way == Transport.USB && live.boot == null && !facts.usbPi) Action(R.string.just_plugged, R.drawable.ic_usb, onClick = actions.plugged)
        Action(R.string.next, R.drawable.ic_forward, weight = Weight.MAIN, enabled = steps.all { it.result == Result.OK }, onClick = next)
    }
}

@Composable
private fun InstallPlugin(way: Transport, actions: Actions, plain: () -> Unit, next: () -> Unit) {
    Text(stringResource(R.string.setup_plugin_detail))
    Surface(shape = BLOCK, color = MaterialTheme.colorScheme.surfaceBright) {
        SelectionContainer {
            Text(
                INSTALL + if (way == Transport.NETWORK) "\n\n# config.toml\nmain.plugins.gotchidock.listen = true" else "",
                Modifier.fillMaxWidth().padding(16.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    Buttons {
        Action(R.string.copy_commands, R.drawable.ic_copy) { actions.copy(INSTALL, false) }
        Action(R.string.use_without_plugin, R.drawable.ic_close, onClick = plain)
        Action(R.string.plugin_installed, R.drawable.ic_check, weight = Weight.MAIN, onClick = next)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
    if (way == Transport.NETWORK && pairing == Pairing.Waiting) {
        OutlinedTextField(address, { address = it.trim().take(253) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.pi_address)) }, singleLine = true, shape = MaterialTheme.shapes.large)
        Buttons { Action(R.string.connect, R.drawable.ic_link, weight = Weight.MAIN, enabled = PlainWeb.isHost(address)) { actions.setPairingAddress(address) } }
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
    Hero(if (bad) Mood.SAD else if (pairing is Pairing.NeedsCode) Mood.AWAKE else Mood.LOOKING)
    Text(
        message,
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive },
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyLarge,
        color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
    if (pairing is Pairing.NeedsCode) {
        OutlinedTextField(
            code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.code)) },
            textStyle = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            singleLine = true,
            shape = MaterialTheme.shapes.large,
        )
        Buttons { Action(R.string.pair, R.drawable.ic_link, weight = Weight.MAIN, enabled = code.length == 6) { actions.submitCode(code) } }
    } else if (!bad && pairing !is Pairing.Done) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(64.dp)) }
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
    Text(stringResource(R.string.setup_plain_detail))
    OutlinedTextField(address, { address = it.trim().take(253) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.pi_address)) }, singleLine = true, shape = MaterialTheme.shapes.large)
    Buttons {
        Action(if (searching) R.string.searching else R.string.find_address, R.drawable.ic_search, busy = searching) {
            searching = true
            scope.launch {
                val found = actions.findWeb()
                missed = found == null
                if (found != null) address = found
                searching = false
            }
        }
    }
    if (missed) Problem(R.string.find_failed)
    OutlinedTextField(user, { user = it.take(100) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.web_user)) }, singleLine = true, shape = MaterialTheme.shapes.large)
    OutlinedSecureTextField(password, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.web_password)) }, shape = MaterialTheme.shapes.large)
    Buttons {
        Action(R.string.use_web, R.drawable.ic_public, weight = Weight.MAIN, enabled = PlainWeb.isHost(address)) { asking = false }
        Action(R.string.use_pwndroid, R.drawable.ic_place, enabled = PlainWeb.isHost(address)) { asking = true }
    }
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
    Text(stringResource(R.string.setup_position_detail, saved.device?.name.orEmpty()))
    if (allowed) {
        Group { row { Entry(it, stringResource(R.string.position_allowed), leading = { Seal(R.drawable.ic_check, tone = Tone.GOOD) }) } }
        Buttons { Action(R.string.finish, R.drawable.ic_face, weight = Weight.MAIN, onClick = done) }
    } else {
        Buttons {
            Action(R.string.without_position, R.drawable.ic_close) { actions.settings { it.copy(gps = false) }; done() }
            Action(R.string.allow_location, R.drawable.ic_place, weight = Weight.MAIN, onClick = actions.allowLocation)
        }
    }
}
