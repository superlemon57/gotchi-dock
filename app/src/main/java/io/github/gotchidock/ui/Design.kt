@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package io.github.gotchidock.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.gotchidock.R
import kotlinx.coroutines.launch

// The pieces every screen is made of. A screen that needs something else should add it here.

/** Space between the edge of the screen and its content. */
val EDGE = 16.dp

/** Space between two blocks. */
val GAP = 16.dp

private val ACTION_HEIGHT = 56.dp

/** The corner of every block: lists, tiles and panels. */
private val CORNER = 24.dp
val BLOCK = RoundedCornerShape(CORNER)

/** Row [index] of a block of [count]: round outside, nearly square where rows meet. */
@Composable
fun segment(index: Int, count: Int): ListItemShapes {
    val top = if (index == 0) CORNER else 4.dp
    val bottom = if (index == count - 1) CORNER else 4.dp
    return ListItemDefaults.shapes(RoundedCornerShape(top, top, bottom, bottom))
}

/** A page: a title that shrinks while scrolling, then content that receives the space taken by the bars. */
@Composable
fun Screen(
    title: String,
    back: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    floating: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val ground = MaterialTheme.colorScheme.surfaceContainer
    Scaffold(
        Modifier.fillMaxSize().nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Capped { Text(title, Modifier.semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                navigationIcon = { if (back != null) BarButton(R.drawable.ic_back, stringResource(R.string.back), onClick = back) },
                actions = actions,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ground, scrolledContainerColor = ground),
                scrollBehavior = behavior,
            )
        },
        floatingActionButton = floating,
        containerColor = ground,
        contentWindowInsets = WindowInsets.safeDrawing,
        content = content,
    )
}

/** A page whose content scrolls as one column, kept readable on wide screens. */
@Composable
fun ScrollScreen(
    title: String,
    back: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    width: Dp = 640.dp,
    content: @Composable ColumnScope.() -> Unit,
) = Screen(title, back, actions) { inner ->
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(inner), contentAlignment = Alignment.TopStart) {
        Column(
            Modifier.widthIn(max = width).fillMaxWidth().padding(start = EDGE, end = EDGE, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(GAP),
            content = content,
        )
    }
}

/** Bars have a fixed height, so their text stops growing at 1.3 times. Everything else follows the full font size. */
@Composable
fun Capped(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f)), content = content)
}

@Composable
fun BarButton(@DrawableRes icon: Int, description: String, modifier: Modifier = Modifier, active: Boolean = false, onClick: () -> Unit) = IconButton(
    onClick,
    shapes = IconButtonDefaults.shapes(),
    modifier = modifier,
    colors = if (active) IconButtonDefaults.filledTonalIconButtonColors() else IconButtonDefaults.iconButtonColors(),
) { Glyph(icon, description) }

/**
 * New content springs up into place. The old content leaves at once, on purpose: with both on screen, the one that
 * leaves would stop the log stream or the pairing that the new one has just started.
 */
@Composable
fun Arrive(target: Any?, content: @Composable () -> Unit) = key(target) {
    val progress = remember { Animatable(0f) }
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(Unit) { progress.animateTo(1f, spec) }
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            alpha = (progress.value * 1.5f).coerceIn(0f, 1f)
            translationY = (1 - progress.value) * 32.dp.toPx()
        },
    ) { content() }
}

// ---- lists

class GroupScope {
    internal val rows = mutableListOf<@Composable (ListItemShapes) -> Unit>()

    fun row(content: @Composable (ListItemShapes) -> Unit) {
        rows += content
    }
}

/** Rows that read as one rounded block, with an optional heading. */
@Composable
fun Group(modifier: Modifier = Modifier, @StringRes title: Int? = null, build: GroupScope.() -> Unit) {
    val rows = GroupScope().apply(build).rows
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        if (title != null) Heading(stringResource(title))
        rows.forEachIndexed { i, row -> row(segment(i, rows.size)) }
    }
}

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) = Text(
    text,
    modifier.padding(start = 4.dp, top = 8.dp, bottom = 6.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmallEmphasized,
    color = MaterialTheme.colorScheme.primary,
)

/** The only kind of row in the app. */
@Composable
fun Entry(
    shapes: ListItemShapes,
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    leading: @Composable (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    lines: Int = 2,
    below: @Composable (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val colors = ListItemDefaults.segmentedColors(
        containerColor = if (selected) scheme.secondaryContainer else scheme.surfaceBright,
        contentColor = if (selected) scheme.onSecondaryContainer else scheme.onSurface,
        disabledContainerColor = scheme.surfaceBright,
    )
    val support: @Composable (() -> Unit)? = if (detail == null && below == null) null else {
        {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (detail != null) Text(detail)
                below?.invoke()
            }
        }
    }
    val text = @Composable { Text(title, maxLines = lines, overflow = TextOverflow.Ellipsis) }
    val wide = modifier.fillMaxWidth()
    if (onClick == null) {
        SegmentedListItem(
            shapes, wide, enabled, leading, trailing, supportingContent = support,
            verticalAlignment = Alignment.CenterVertically, colors = colors, content = text,
        )
    } else {
        SegmentedListItem(
            onClick, shapes, wide, enabled, leading, trailing, supportingContent = support,
            verticalAlignment = Alignment.CenterVertically, colors = colors, content = text,
        )
    }
}

enum class Tone { PLAIN, ACCENT, GOOD, BAD }

/** An icon on a shape, so that every row starts the same way. */
@Composable
fun Seal(@DrawableRes icon: Int, description: String? = null, tone: Tone = Tone.PLAIN, shape: Shape = MaterialShapes.Cookie9Sided.toShape()) {
    val colors = MaterialTheme.colorScheme
    val (back, front) = when (tone) {
        Tone.PLAIN -> colors.secondaryContainer to colors.onSecondaryContainer
        Tone.ACCENT -> colors.tertiaryContainer to colors.onTertiaryContainer
        Tone.GOOD -> colors.primaryContainer to colors.onPrimaryContainer
        Tone.BAD -> colors.errorContainer to colors.onErrorContainer
    }
    Box(Modifier.size(40.dp).background(back, shape), contentAlignment = Alignment.Center) { Glyph(icon, description, Modifier.size(20.dp), front) }
}

/** A row with a switch. The whole row is the target. */
@Composable
fun SwitchEntry(shapes: ListItemShapes, title: String, icon: Int, on: Boolean, detail: String? = null, tone: Tone = Tone.PLAIN, change: (Boolean) -> Unit) = Entry(
    shapes, title,
    Modifier.semantics {
        role = Role.Switch
        toggleableState = ToggleableState(on)
    },
    detail = detail,
    onClick = { change(!on) },
    leading = { Seal(icon, tone = tone) },
    trailing = { Switch(on, null, thumbContent = if (on) ({ Glyph(R.drawable.ic_check, null, Modifier.size(16.dp)) }) else null) },
    lines = 2,
)

// ---- buttons

enum class Weight { MAIN, TONAL, DANGER }

@Composable
fun Action(@StringRes text: Int, @DrawableRes icon: Int, modifier: Modifier = Modifier, weight: Weight = Weight.TONAL, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) =
    Action(stringResource(text), icon, modifier, weight, enabled, busy, onClick)

@Composable
fun Action(text: String, @DrawableRes icon: Int, modifier: Modifier = Modifier, weight: Weight = Weight.TONAL, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) = Button(
    onClick,
    shapes = ButtonDefaults.shapesFor(ACTION_HEIGHT),
    modifier = modifier.heightIn(min = ACTION_HEIGHT),
    enabled = enabled && !busy,
    colors = when (weight) {
        Weight.MAIN -> ButtonDefaults.buttonColors()
        Weight.TONAL -> ButtonDefaults.filledTonalButtonColors()
        Weight.DANGER -> ButtonDefaults.buttonColors(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
    },
    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
) {
    if (busy) LoadingIndicator(Modifier.size(24.dp)) else Glyph(icon, null, Modifier.size(20.dp))
    Spacer(Modifier.width(8.dp))
    Text(text, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
}

/** Buttons of one size: side by side when every label fits on one line, otherwise stacked. */
@Composable
fun Buttons(modifier: Modifier = Modifier, content: @Composable () -> Unit) = Layout(content, modifier.fillMaxWidth()) { measurables, constraints ->
    val gap = 8.dp.roundToPx()
    val n = measurables.size
    val width = constraints.maxWidth
    if (n == 0) return@Layout layout(width, 0) {}
    val column = (width - gap * (n - 1)) / n
    val aside = measurables.all { it.maxIntrinsicWidth(Constraints.Infinity) <= column }
    val each = if (aside) column else width
    val height = measurables.maxOf { it.minIntrinsicHeight(each) }
    val placed = measurables.map { it.measure(Constraints.fixed(each, height)) }
    layout(width, if (aside) height else height * n + gap * (n - 1)) {
        placed.forEachIndexed { i, p -> if (aside) p.placeRelative(i * (each + gap), 0) else p.placeRelative(0, i * (height + gap)) }
    }
}

class Option<T>(val value: T, val label: String, @param:DrawableRes val icon: Int? = null, val enabled: Boolean = true)

/** One choice among a few, as a row of connected buttons of equal width. */
@Composable
fun <T> Choice(options: List<Option<T>>, chosen: T, modifier: Modifier = Modifier, change: (T) -> Unit) = Row(
    modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
) {
    options.forEachIndexed { i, option ->
        ToggleButton(
            option.value == chosen,
            { change(option.value) },
            Modifier.weight(1f).heightIn(min = 48.dp).semantics { role = Role.RadioButton },
            enabled = option.enabled,
            shapes = when (i) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            },
            colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            if (option.icon != null) {
                Glyph(option.icon, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(option.label, maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(8.sp, 14.sp, 0.5.sp))
        }
    }
}

// ---- the rest

/** A figure worth seeing from afar. */
@Composable
fun Tile(@DrawableRes icon: Int, value: String, label: String, modifier: Modifier = Modifier, tone: Tone = Tone.PLAIN, onClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val back = if (tone == Tone.ACCENT) colors.tertiaryContainer else colors.surfaceBright
    val front = if (tone == Tone.ACCENT) colors.onTertiaryContainer else colors.onSurface
    val quiet = if (tone == Tone.ACCENT) front else colors.onSurfaceVariant
    val inside = @Composable {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(icon, null, Modifier.size(20.dp), if (tone == Tone.ACCENT) front else colors.primary)
                Text(label, style = MaterialTheme.typography.labelLarge, color = quiet, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(value, style = MaterialTheme.typography.headlineMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val shape = BLOCK
    val merged = modifier.fillMaxHeight().semantics(mergeDescendants = true) {}
    if (onClick == null) Surface(merged, shape, back, front) { inside() } else Surface(onClick, merged, shape = shape, color = back, contentColor = front) { inside() }
}

/** Tiles two by two, all the same size. */
@Composable
fun Tiles(tiles: List<@Composable (Modifier) -> Unit>) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    tiles.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pair.forEach { it(Modifier.weight(1f)) }
        }
    }
}

@Composable
fun SearchField(query: String, label: String, modifier: Modifier = Modifier, limit: Int = 60, change: (String) -> Unit) = TextField(
    query, { change(it.take(limit)) },
    modifier.fillMaxWidth(),
    placeholder = { Text(label, maxLines = 1) },
    leadingIcon = { Glyph(R.drawable.ic_search, null) },
    trailingIcon = if (query.isEmpty()) null else ({ BarButton(R.drawable.ic_close, stringResource(R.string.close_search)) { change("") } }),
    singleLine = true,
    shape = CircleShape,
    colors = TextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
    ),
)

/** Signal strength as four bars. */
@Composable
fun Signal(rssi: Int) {
    val on = MaterialTheme.colorScheme.primary
    val off = MaterialTheme.colorScheme.surfaceContainerHighest
    val level = when {
        rssi >= -55 -> 4
        rssi >= -67 -> 3
        rssi >= -78 -> 2
        else -> 1
    }
    val spoken = stringResource(R.string.rssi_value, rssi)
    Canvas(Modifier.size(24.dp).semantics { contentDescription = spoken }) {
        val bar = size.width / 5.5f
        repeat(4) { i ->
            val tall = size.height * (0.35f + 0.2f * i)
            drawRoundRect(if (i < level) on else off, Offset(i * bar * 1.5f, size.height - tall), Size(bar, tall), CornerRadius(bar / 2))
        }
    }
}

/** What pwnagotchi itself draws for each mood. */
object Mood {
    const val AWAKE = "(◕‿‿◕)"
    const val ASLEEP = "(⇀‿‿↼)"
    const val BORED = "(-__-)"
    const val COOL = "(⌐■_■)"
    const val SAD = "(╥☁╥ )"
    const val LOOKING = "( ⚆_⚆)"
    const val LOST = "(☓‿‿☓)"
    val ALL = listOf(AWAKE, "(☉_☉ )", "(•‿‿•)", "(ᵔ◡◡ᵔ)", COOL, "(°▃▃°)", "(♥‿‿♥)", "(☼‿‿☼)", "(≖__≖)", "(✜‿‿✜)")
}

/** Poke it: it bounces and changes its mood. Decorative, so screen readers skip it. */
@Composable
fun Kaomoji(mood: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    var pokes by remember(mood) { mutableIntStateOf(0) }
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val spring = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    Text(
        if (pokes == 0) mood else Mood.ALL[(pokes + Mood.ALL.indexOf(mood)).mod(Mood.ALL.size)],
        modifier.clearAndSetSemantics {}
            .clickable(remember { MutableInteractionSource() }, null) {
                pokes++
                scope.launch {
                    scale.snapTo(0.7f)
                    scale.animateTo(1f, spring)
                }
            }
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value },
        color = color,
        style = MaterialTheme.typography.displayMedium,
        maxLines = 1,
        softWrap = false,
    )
}

/** Nothing to show: a face and a few words. */
@Composable
fun Empty(text: String, modifier: Modifier = Modifier, mood: String = Mood.BORED, busy: Boolean = false) = Column(
    modifier.fillMaxSize().padding(32.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    if (busy) LoadingIndicator(Modifier.size(64.dp)) else Kaomoji(mood)
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}
