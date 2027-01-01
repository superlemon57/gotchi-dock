package io.github.gotchidock.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import io.github.gotchidock.Dock
import io.github.gotchidock.Facts
import io.github.gotchidock.Settings
import io.github.gotchidock.link.Capture
import io.github.gotchidock.link.ConvertResult
import io.github.gotchidock.link.Plugin
import io.github.gotchidock.link.RogueAttack
import io.github.gotchidock.link.Transport

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GotchiTheme(dark: Boolean = isSystemInDarkTheme(), orange: Boolean = false, content: @Composable () -> Unit) {
    val context = LocalContext.current
    MaterialExpressiveTheme(
        colorScheme = when {
            orange -> if (dark) OrangeDark else OrangeLight
            dark -> dynamicDarkColorScheme(context)
            else -> dynamicLightColorScheme(context)
        },
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}

/** Everything a screen can ask for. The defaults do nothing, for tests. */
class Actions(
    val start: () -> Unit = {},
    val stop: () -> Unit = {},
    val allowNetwork: () -> Unit = {},
    val allowLocation: () -> Unit = {},
    val openSharing: () -> Unit = {},
    val openLocation: () -> Unit = {},
    val openAppSettings: () -> Unit = {},
    val openLink: (String) -> Unit = {},
    val copy: (String, Boolean) -> Unit = { _, _ -> },
    val plugged: () -> Unit = {},
    val seen: () -> Unit = {},
    val clearEvents: () -> Unit = {},
    val cancelBoot: () -> Unit = {},
    val openPairing: () -> Unit = {},
    val closePairing: () -> Unit = {},
    val submitCode: (String) -> Unit = {},
    val setPairingAddress: (String?) -> Unit = {},
    val settings: ((Settings) -> Settings) -> Unit = {},
    val select: (String) -> Unit = {},
    val removeDevice: (String) -> Unit = {},
    val findWeb: suspend () -> String? = { null },
    val addPlain: (address: String, user: String?, password: String?, pwnDroid: Boolean) -> Unit = { _, _, _, _ -> },
    val command: (String) -> Unit = {},
    val watchLogs: (String?) -> Unit = {},
    val exportText: (String, String) -> Unit = { _, _ -> },
    val loadCaptures: suspend (Boolean) -> Unit = {},
    val exportCapture: (Capture, String) -> Unit = { _, _ -> },
    val deleteCapture: (Capture) -> Unit = {},
    val convert: suspend (Capture) -> ConvertResult = { ConvertResult.Failed("failed") },
    val refreshRogue: suspend (String?) -> Unit = {},
    val startRogue: suspend (Capture, Boolean, Boolean) -> String? = { _, _, _ -> null },
    val stopRogue: suspend () -> String? = { null },
    val attackRogue: suspend (Capture, RogueAttack) -> String? = { _, _ -> null },
    val scanWifi: suspend () -> Unit = {},
    val setWifiChannel: suspend (Int) -> String? = { null },
    val listPlugins: suspend () -> List<Plugin>? = { null },
    val togglePlugin: suspend (String, Boolean) -> String? = { _, _ -> null },
    val facts: (Transport) -> Facts = { Facts(it) },
    val phone: () -> String = { "" },
)
