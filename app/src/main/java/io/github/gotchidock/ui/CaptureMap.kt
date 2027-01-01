package io.github.gotchidock.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.gotchidock.R
import io.github.gotchidock.Saved
import io.github.gotchidock.link.Capture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.tan

/** Web Mercator, as a fraction of the world from the top left. */
fun mercator(lat: Double, lon: Double): Pair<Double, Double> {
    val y = asinh(tan(Math.toRadians(lat.coerceIn(-85.0, 85.0))))
    return (lon + 180) / 360 to (1 - y / PI) / 2
}

private data class Tile(val z: Int, val x: Int, val y: Int)

private object Tiles {
    private val memory = LruCache<Tile, ImageBitmap>(96)

    fun cached(tile: Tile): ImageBitmap? = memory[tile]

    /** Kept in memory only: tiles on disk would record the areas looked at. */
    suspend fun load(tile: Tile): ImageBitmap? = memory[tile] ?: withContext(Dispatchers.IO) {
        try {
            val url = URI("https://tile.openstreetmap.org/${tile.z}/${tile.x}/${tile.y}.png").toURL()
            val connection = url.openConnection() as HttpsURLConnection
            connection.setRequestProperty("User-Agent", "GotchiDock/0.1 (Android; open source pwnagotchi companion)")
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            val data = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val block = ByteArray(8192)
                while (true) {
                    val n = input.read(block)
                    if (n < 0) break
                    out.write(block, 0, n)
                    if (out.size() > 300_000) return@withContext null
                }
                out.toByteArray()
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (bounds.outWidth !in 1..512 || bounds.outHeight !in 1..512) return@withContext null
            BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap()?.also { memory.put(tile, it) }
        } catch (_: IOException) {
            null
        }
    }
}

@Composable
fun CaptureMap(captures: List<Capture>, saved: Saved, actions: Actions, modifier: Modifier = Modifier, open: (Capture) -> Unit) {
    if (!saved.settings.mapTiles) {
        Column(modifier.fillMaxWidth(), Arrangement.spacedBy(24.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Kaomoji(Mood.LOOKING)
            Text(stringResource(R.string.map_off), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Action(R.string.load_map, R.drawable.ic_map, weight = Weight.MAIN) { actions.settings { it.copy(mapTiles = true) } }
        }
        return
    }
    if (captures.isEmpty()) return Empty(stringResource(R.string.map_empty))
    val points = remember(captures) { captures.map { it to mercator(it.latitude!!, it.longitude!!) } }
    var x by rememberSaveable { mutableDoubleStateOf(points.map { it.second.first }.average()) }
    var y by rememberSaveable { mutableDoubleStateOf(points.map { it.second.second }.average()) }
    var zoom by rememberSaveable { mutableIntStateOf(15) }
    var pinch by remember { mutableStateOf(1f) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val images = remember { mutableStateMapOf<Tile, ImageBitmap>() }
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val tileSide = 256 * maxOf(1f, density / 1.5f)
    val world = tileSide * (1 shl zoom)

    LaunchedEffect(x, y, zoom, size) {
        images.keys.filter { it.z != zoom }.forEach(images::remove)
        visible(x, y, zoom, size, tileSide).forEach { tile ->
            if (tile !in images) launch { Tiles.load(tile)?.let { images[tile] = it } }
        }
    }
    Box(modifier.fillMaxWidth().heightIn(min = 220.dp).clip(BLOCK)) {
        val label = pluralStringResource(R.plurals.map_description, captures.size, captures.size)
        val pin = MaterialTheme.colorScheme.primary
        val rim = MaterialTheme.colorScheme.onPrimary
        Canvas(
            Modifier.fillMaxSize().onSizeChanged { size = it }.semantics { contentDescription = label }
                .pointerInput(world) {
                    detectTransformGestures { _, pan, scale, _ ->
                        x = (x - pan.x / world).coerceIn(0.0, 1.0)
                        y = (y - pan.y / world).coerceIn(0.0, 1.0)
                        pinch *= scale
                        if (pinch > 1.6f && zoom < 18) { zoom++; pinch = 1f }
                        if (pinch < 0.6f && zoom > 2) { zoom--; pinch = 1f }
                    }
                }
                .pointerInput(world, points) {
                    detectTapGestures { at ->
                        points.map { (c, p) ->
                            c to hypot(
                                at.x - (size.width / 2 + (p.first - x) * world),
                                at.y - (size.height / 2 + (p.second - y) * world),
                            )
                        }.minByOrNull { it.second }?.takeIf { it.second < 24 * density }?.let { open(it.first) }
                    }
                },
        ) {
            fun place(px: Double, py: Double) =
                Offset((this.size.width / 2 + (px - x) * world).toFloat(), (this.size.height / 2 + (py - y) * world).toFloat())
            for ((tile, image) in images) {
                val at = place(tile.x.toDouble() / (1 shl tile.z), tile.y.toDouble() / (1 shl tile.z))
                drawImage(
                    image,
                    dstOffset = IntOffset(floor(at.x).toInt(), floor(at.y).toInt()),
                    dstSize = IntSize(tileSide.toInt() + 1, tileSide.toInt() + 1),
                )
            }
            for ((_, p) in points) {
                val at = place(p.first, p.second)
                drawCircle(rim, 9 * density, at)
                drawCircle(pin, 7 * density, at)
            }
        }
        Column(Modifier.align(Alignment.TopEnd).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalIconButton({ if (zoom < 18) zoom++ }, Modifier.size(48.dp)) { Glyph(R.drawable.ic_add, stringResource(R.string.zoom_in)) }
            FilledTonalIconButton({ if (zoom > 2) zoom-- }, Modifier.size(48.dp)) { Glyph(R.drawable.ic_remove, stringResource(R.string.zoom_out)) }
        }
        Surface(Modifier.align(Alignment.BottomEnd), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)) {
            Text("© OpenStreetMap", Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun visible(x: Double, y: Double, zoom: Int, size: IntSize, side: Float): List<Tile> {
    if (size == IntSize.Zero) return emptyList()
    val n = 1 shl zoom
    fun span(centre: Double, pixels: Int): IntRange {
        val half = pixels / 2.0 / side
        return maxOf(0, floor(centre * n - half).toInt())..minOf(n - 1, floor(centre * n + half).toInt())
    }
    return span(y, size.height).flatMap { ty -> span(x, size.width).map { tx -> Tile(zoom, tx, ty) } }.take(80)
}
