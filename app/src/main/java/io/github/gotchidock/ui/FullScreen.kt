package io.github.gotchidock.ui

import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.gotchidock.Live
import io.github.gotchidock.R
import io.github.gotchidock.Saved
import kotlinx.coroutines.delay

private const val CONTROLS_MS = 3_000L
private const val SHIFT_MS = 60_000L
private val SHIFTS = listOf(0 to 0, 3 to 2, -3 to 2, -3 to -2, 3 to -2)

/** The Pi's screen alone, in landscape, with the phone kept awake. Always dark, whatever the theme. */
@Composable
fun FullScreen(live: Live, saved: Saved, close: () -> Unit) = GotchiTheme(dark = true, orange = saved.settings.orange) {
    val pi = live.pis[saved.device?.id]
    val shown = pi ?: live.last[saved.device?.id]
    val face = shown?.face
    val colors = MaterialTheme.colorScheme
    var controls by remember { mutableStateOf(true) }
    var shift by remember { mutableIntStateOf(0) }
    BackHandler(onBack = close)
    ImmersiveLandscape()
    LaunchedEffect(controls) {
        if (controls) {
            delay(CONTROLS_MS)
            controls = false
        }
    }
    // The picture hardly changes and the screen never turns off: moving it a little spares OLED screens.
    LaunchedEffect(Unit) {
        while (true) {
            delay(SHIFT_MS)
            shift = (shift + 1) % SHIFTS.size
        }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .clickable(remember { MutableInteractionSource() }, null, onClickLabel = stringResource(R.string.show_controls)) { controls = !controls },
        contentAlignment = Alignment.Center,
    ) {
        val (x, y) = SHIFTS[shift]
        if (face != null) {
            PiScreen(
                face,
                shown.status?.let { "${it.face} ${it.text}" }?.trim()?.ifEmpty { null } ?: stringResource(R.string.pi_screen),
                colors.primary,
                Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp).offset(x.dp, y.dp).alpha(if (pi != null) 1f else 0.5f),
            )
        } else {
            Text("(-__-)", style = MaterialTheme.typography.displayLarge, color = colors.onSurfaceVariant)
        }
        if (pi == null) {
            Text(
                stringResource(R.string.not_connected) +
                    if (shown != null && shown.faceAt > 0) " · " + stringResource(R.string.last_picture, clock(shown.faceAt)) else "",
                Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(8.dp).offset(x.dp, y.dp)
                    .background(Color.Black).padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
        AnimatedVisibility(controls, Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(12.dp), enter = fadeIn(), exit = fadeOut()) {
            FilledTonalIconButton(close) { Glyph(R.drawable.ic_close, stringResource(R.string.exit_full_screen)) }
        }
    }
}

@Composable
private fun ImmersiveLandscape() {
    val activity = LocalActivity.current
    val view = LocalView.current
    DisposableEffect(activity, view) {
        view.keepScreenOn = true
        val bars = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            view.keepScreenOn = false
            // Turning the phone rebuilds the activity: full screen goes on, so nothing is restored then.
            if (activity?.isChangingConfigurations == false) {
                bars?.show(WindowInsetsCompat.Type.systemBars())
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }
}
