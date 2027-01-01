package io.github.gotchidock.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.github.gotchidock.FaceImage
import io.github.gotchidock.R
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

@Composable
fun Glyph(@DrawableRes id: Int, description: String?, modifier: Modifier = Modifier, tint: Color = Color.Unspecified) =
    if (tint == Color.Unspecified) Icon(painterResource(id), description, modifier) else Icon(painterResource(id), description, modifier, tint)

/** Draws the Pi's screen with whole-pixel scaling and no smoothing. */
@Composable
fun PiScreen(face: FaceImage, description: String, tint: Color, modifier: Modifier = Modifier) {
    val image = remember(face) { face.bitmap.asImageBitmap() }
    Canvas(modifier.semantics { contentDescription = description }) {
        val fit = minOf(size.width / image.width, size.height / image.height)
        val scale = if (fit >= 1) kotlin.math.floor(fit) else fit
        val target = IntSize((image.width * scale).toInt(), (image.height * scale).toInt())
        drawImage(
            image,
            dstOffset = IntOffset(((size.width - target.width) / 2).toInt(), ((size.height - target.height) / 2).toInt()),
            dstSize = target,
            colorFilter = if (face.ink) ColorFilter.tint(tint) else null,
            filterQuality = FilterQuality.None,
        )
    }
}

@Composable
fun Confirm(title: String, text: String?, action: String, danger: Boolean = false, dismiss: () -> Unit, confirm: () -> Unit) =
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = text?.let { { Text(it) } },
        confirmButton = {
            TextButton(
                { dismiss(); confirm() },
                colors = if (danger) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors(),
            ) { Text(action) }
        },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } },
    )

/** `elapsedRealtime`, refreshed every second while on screen. */
@Composable
fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = android.os.SystemClock.elapsedRealtime()
        }
    }
    return now
}

@Composable
fun duration(seconds: Long): String =
    if (seconds < 60) stringResource(R.string.seconds, seconds) else stringResource(R.string.minutes_seconds, seconds / 60, seconds % 60)

fun clock(millis: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(millis))

fun dateTime(seconds: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(seconds * 1000))
