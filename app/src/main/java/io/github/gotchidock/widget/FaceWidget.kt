package io.github.gotchidock.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.material3.ColorProviders
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import io.github.gotchidock.Dock
import io.github.gotchidock.FaceImage
import io.github.gotchidock.MainActivity
import io.github.gotchidock.R
import io.github.gotchidock.dock
import io.github.gotchidock.link.flag
import io.github.gotchidock.link.integer
import io.github.gotchidock.link.raw
import io.github.gotchidock.ui.OrangeDark
import io.github.gotchidock.ui.OrangeLight
import io.github.gotchidock.ui.clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException

/** What the widget shows. Network names and the position are never part of it. */
data class WidgetState(
    val name: String = "",
    val face: String = "",
    val at: Long = 0,
    val connected: Boolean = false,
    val captures: Int = 0,
    val gps: Boolean = false,
) {
    fun save(context: Context) {
        try {
            file(context).writeText(
                buildJsonObject {
                    put("name", name)
                    put("face", face)
                    put("at", at)
                    put("connected", connected)
                    put("captures", captures)
                    put("gps", gps)
                }.toString(),
            )
        } catch (_: IOException) {
        }
    }

    companion object {
        private fun file(context: Context) = File(context.filesDir, "widget.json")

        fun load(context: Context): WidgetState = try {
            val o = Json.parseToJsonElement(file(context).readText()) as JsonObject
            WidgetState(
                o.raw("name").orEmpty(), o.raw("face").orEmpty(), o.integer("at", 0L..Long.MAX_VALUE) ?: 0,
                o.flag("connected"), o.integer("captures", 0L..10_000_000L)?.toInt() ?: 0, o.flag("gps"),
            )
        } catch (_: IOException) {
            WidgetState()
        } catch (_: IllegalArgumentException) {
            WidgetState()
        }

        fun of(dock: Dock): WidgetState? {
            val device = dock.store.saved.value.device ?: return WidgetState()
            val live = dock.live.value
            val pi = live.pis[device.id]
            val shown = pi ?: live.last[device.id] ?: return null
            // A face may be configured as an image file name. Only text is drawn.
            val face = shown.status?.face?.takeIf { it.length <= 16 && '/' !in it && '.' !in it } ?: ""
            return WidgetState(device.name, face, shown.faceAt, pi != null, shown.status?.captures ?: 0, pi?.status?.gps == "ok")
        }
    }
}

/**
 * Pushes a new image when something visible changed, at most every [EVERY_MS], and only with the screen on.
 * These updates come from a running service, so the 30 minute limit of `updatePeriodMillis` does not apply.
 */
class WidgetUpdater(private val context: Context, private val dock: Dock) {
    suspend fun run() {
        val power = context.getSystemService(PowerManager::class.java)
        var last: WidgetState? = null
        while (true) {
            val next = WidgetState.of(dock)
            val changed = next != null && next.copy(at = next.at / 60_000) != last?.let { it.copy(at = it.at / 60_000) }
            if (changed && power.isInteractive) {
                next.save(context)
                FaceWidget.refresh(context)
                last = next
            }
            delay(EVERY_MS)
        }
    }

    companion object {
        const val EVERY_MS = 10_000L

        fun stopped(context: Context, dock: Dock) {
            CoroutineScope(Dispatchers.Default).launch {
                (WidgetState.of(dock) ?: WidgetState.load(context)).copy(connected = false, gps = false).save(context)
                FaceWidget.refresh(context)
            }
        }
    }
}

class FaceWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = FaceWidget()
}

class FaceWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(SMALL, WIDE, LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val dock = context.dock
        // Glance keeps this content alive for a while and only recomposes it, so everything is read inside.
        provideContent {
            val changes by CHANGES.collectAsState()
            val saved by dock.store.saved.collectAsState()
            val (state, face) = remember(changes, saved) { current(context, dock) }
            val screen = face.takeIf { saved.settings.widgetScreen && !saved.settings.hideContent }
            WidgetTheme(saved.settings.orange) { WidgetContent(state, screen, saved.settings.hideContent) }
        }
    }

    private fun current(context: Context, dock: Dock): Pair<WidgetState, FaceImage?> {
        val live = dock.live.value
        val id = dock.store.saved.value.device?.id
        val state = WidgetState.load(context)
        return (if (live.running) state else state.copy(connected = false, gps = false)) to (live.pis[id] ?: live.last[id])?.face
    }

    companion object {
        private val CHANGES = MutableStateFlow(0)

        suspend fun refresh(context: Context) {
            CHANGES.update { it + 1 }
            FaceWidget().updateAll(context)
        }

        val SMALL = DpSize(110.dp, 40.dp)
        val WIDE = DpSize(200.dp, 100.dp)
        val LARGE = DpSize(250.dp, 170.dp)
    }
}

private val ORANGE = ColorProviders(OrangeLight, OrangeDark)

@Composable
fun WidgetTheme(orange: Boolean, content: @Composable () -> Unit) = if (orange) GlanceTheme(ORANGE, content) else GlanceTheme(content = content)

@Composable
fun WidgetContent(state: WidgetState, screen: FaceImage?, hidden: Boolean) {
    val context = LocalContext.current
    val size = LocalSize.current
    val colors = GlanceTheme.colors
    val live = state.connected
    val ink = if (live) colors.onPrimaryContainer else colors.onSurfaceVariant
    val time = if (state.at > 0) context.getString(if (live) R.string.widget_at else R.string.last_picture, clock(state.at)) else ""
    val label = when {
        hidden -> context.getString(R.string.app_name)
        state.at == 0L -> context.getString(R.string.widget_empty)
        live -> context.getString(R.string.connected)
        else -> context.getString(R.string.not_connected)
    }
    val captures = context.resources.getQuantityString(R.plurals.widget_captures, state.captures, state.captures)
    Column(
        GlanceModifier.fillMaxSize().appWidgetBackground().cornerRadius(24.dp)
            .background(if (live) colors.primaryContainer else colors.surfaceVariant)
            .clickable(actionStartActivity<MainActivity>())
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics { contentDescription = if (hidden || state.at == 0L) label else "$label. $captures. $time" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (hidden) {
            Text(label, style = TextStyle(color = ink, fontSize = 16.sp))
            return@Column
        }
        val image = screen?.bitmap ?: faceBitmap(state.face.ifEmpty { "(-__-)" })
        Image(
            ImageProvider(image),
            null,
            GlanceModifier.fillMaxWidth().defaultWeight(),
            contentScale = ContentScale.Fit,
            colorFilter = if (screen == null || screen.ink) ColorFilter.tint(ink) else null,
        )
        if (size.height >= FaceWidget.LARGE.height) {
            Text(state.name, style = TextStyle(color = ink, fontSize = 18.sp, fontWeight = FontWeight.Medium), maxLines = 1)
        }
        // The count comes first: it is all that the smallest size shows under the face.
        if (state.at > 0) {
            val gps = if (state.gps && size.height >= FaceWidget.LARGE.height) " · " + context.getString(R.string.widget_gps) else ""
            Text(captures + gps, style = TextStyle(color = ink, fontSize = 14.sp, fontWeight = FontWeight.Medium), maxLines = 1)
        }
        if (size.height >= FaceWidget.WIDE.height) {
            Text(if (live) time else "$label · $time".trimEnd(' ', '·'), style = TextStyle(color = ink, fontSize = 12.sp), maxLines = 1)
        }
    }
}

/** The face as text, drawn once at a size every widget can scale down. */
fun faceBitmap(face: String): Bitmap {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = 120f
    }
    val bounds = android.graphics.Rect()
    paint.getTextBounds(face, 0, face.length, bounds)
    val bitmap = createBitmap(bounds.width().coerceIn(1, 1600) + 8, bounds.height().coerceIn(1, 300) + 8)
    Canvas(bitmap).drawText(face, 4f - bounds.left, 4f - bounds.top, paint)
    return bitmap
}
