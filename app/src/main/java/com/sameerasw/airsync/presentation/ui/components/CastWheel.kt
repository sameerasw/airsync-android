package com.sameerasw.airsync.presentation.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.sameerasw.airsync.utils.HapticUtil
import kotlin.math.max
import kotlin.math.roundToInt

private const val CMD = "command"
private const val SHIFT = "shift"
private const val OPT = "option"
private const val CTRL = "ctrl"

/** One menu entry: either a Mac key combo (virtual key code + modifiers) or a multi-finger gesture. */
private class MItem(
    val label: String,
    val hint: String = "",
    val key: Int = -1,
    val mods: List<String> = emptyList(),
    val gesture: String? = null,
    val dir: String? = null,
)

private class MGroup(val label: String, val items: List<MItem>)

// Right edge: everything you do with text and selections.
private val EDIT = MGroup(
    "Edit", listOf(
        MItem("Cut", "⌘X", 7, listOf(CMD)),
        MItem("Copy", "⌘C", 8, listOf(CMD)),
        MItem("Paste", "⌘V", 9, listOf(CMD)),
        MItem("Select all", "⌘A", 0, listOf(CMD)),
        MItem("Undo", "⌘Z", 6, listOf(CMD)),
        MItem("Redo", "⇧⌘Z", 6, listOf(CMD, SHIFT)),
    )
)

// Left edge: all the rest, in four groups.
private val LEFT_GROUPS = listOf(
    MGroup(
        "Gestures", listOf(
            MItem("Mission Control", gesture = "swipe", dir = "up"),
            MItem("App windows", gesture = "swipe", dir = "down"),
            MItem("Next Space", gesture = "swipe", dir = "left"),
            MItem("Previous Space", gesture = "swipe", dir = "right"),
            MItem("Show Desktop", gesture = "spread"),
            MItem("Launchpad", gesture = "pinch"),
        )
    ),
    MGroup(
        "Apps", listOf(
            MItem("Switch app", "⌘⇥", 48, listOf(CMD)),
            MItem("Close window", "⌘W", 13, listOf(CMD)),
            MItem("Quit app", "⌘Q", 12, listOf(CMD)),
            MItem("New tab", "⌘T", 17, listOf(CMD)),
            MItem("Spotlight", "⌘Space", 49, listOf(CMD)),
            MItem("Minimise", "⌘M", 46, listOf(CMD)),
        )
    ),
    MGroup(
        "More", listOf(
            MItem("Find", "⌘F", 3, listOf(CMD)),
            MItem("Save", "⌘S", 1, listOf(CMD)),
            MItem("Hide app", "⌘H", 4, listOf(CMD)),
            MItem("Screenshot", "⇧⌘4", 21, listOf(CMD, SHIFT)),
            MItem("Force quit", "⌥⌘⎋", 53, listOf(CMD, OPT)),
            MItem("Lock Mac", "⌃⌘Q", 12, listOf(CTRL, CMD)),
        )
    ),
    MGroup(
        "Keys", listOf(
            MItem("Esc", "⎋", 53),
            MItem("Tab", "⇥", 48),
            MItem("Return", "↩", 36),
            MItem("Delete", "⌫", 51),
        )
    ),
)

// Extended display: a tap on an edge switches desktops, a drag offers these (the Mac takes no typed keys there).
private val EXTEND_DRAG = MGroup(
    "Gestures", listOf(
        MItem("Mission Control", gesture = "swipe", dir = "up"),
        MItem("App windows", gesture = "swipe", dir = "down"),
        MItem("Show Desktop", gesture = "spread"),
        MItem("Launchpad", gesture = "pinch"),
    )
)

/**
 * Where everything sits for one open menu. All horizontal maths is done as "distance from the edge the finger started
 * on", so the left and right menus are the same code mirrored.
 *
 * Column 1 is a stack of pills centred on where the finger touched down. On the left edge it holds the four groups and a
 * second column of that group's items opens beside it; on the right edge (and on an extended display) it already holds
 * the items.
 */
private class EdgeGeo(
    val left: Boolean, val w: Float, val h: Float, val anchorY: Float,
    val groups: List<MGroup>, val twoLevel: Boolean,
    val pitch: Float, val rowH: Float, val inset: Float, val catW: Float, val itemW: Float,
    val gap: Float, val slack: Float, val pad: Float,
) {
    val col1Count: Int = if (twoLevel) groups.size else groups[0].items.size
    val col1Width: Float = if (twoLevel) catW else itemW
    val col1Top: Float = (anchorY - col1Count * pitch / 2f).coerceIn(pad, max(pad, h - pad - col1Count * pitch))

    fun xOf(dFromEdge: Float, width: Float): Float = if (left) dFromEdge else w - dFromEdge - width

    fun col2Top(cat: Int): Float {
        val m = groups.getOrNull(cat)?.items?.size ?: 0
        val centre = col1Top + (cat + 0.5f) * pitch
        return (centre - m * pitch / 2f).coerceIn(pad, max(pad, h - pad - m * pitch))
    }

    private fun dist(f: Offset): Float = if (left) f.x else w - f.x

    /** Row of column 1 under the finger, or -1. The finger has to slide in onto the pills first, so just touching the edge picks nothing. */
    fun hitCol1(f: Offset): Int {
        if (f.y < col1Top || f.y >= col1Top + col1Count * pitch) return -1
        val d = dist(f)
        val upper = if (twoLevel) inset + catW + gap / 2f else inset + itemW + slack
        if (d < inset || d > upper) return -1
        return ((f.y - col1Top) / pitch).toInt().coerceIn(0, col1Count - 1)
    }

    /** Row of column 2 under the finger, or -1. */
    fun hitCol2(f: Offset, cat: Int): Int {
        val items = groups.getOrNull(cat)?.items ?: return -1
        val top = col2Top(cat)
        if (f.y < top || f.y >= top + items.size * pitch) return -1
        val d = dist(f)
        if (d <= inset + catW + gap / 2f || d > inset + catW + gap + itemW + slack) return -1
        return ((f.y - top) / pitch).toInt().coerceIn(0, items.size - 1)
    }
}

/** Works out which group (column 1) and which item the finger is on. -1 means none. The group stays open until another one is touched. */
private fun select(g: EdgeGeo, f: Offset, cat: Int): Pair<Int, Int> {
    if (!g.twoLevel) return Pair(0, g.hitCol1(f))
    var c = cat
    val r = g.hitCol1(f)
    if (r >= 0) c = r
    val h = if (c >= 0) g.hitCol2(f, c) else -1
    return Pair(c, h)
}

/**
 * Two translucent strips on the extreme left and right edges of the screen. Just put a finger on one and drag inwards:
 * no long press. A menu fans out from where you touched, slide onto an entry and lift to run it; lifting anywhere else
 * cancels.
 *
 *  - Right edge: Cut, Copy, Paste, Select all, Undo, Redo.
 *  - Left edge: Gestures, Apps, More, Keys (slide onto a group and its items open next to it).
 *  - Extended display: a plain tap on the left or right strip switches desktop, a drag opens the gesture list.
 *
 * Only the two thin strips take touches. The menu is drawn over the picture but never intercepts, so every other touch
 * still goes straight to the Mac.
 */
@Composable
fun CastWheel(
    enabled: Boolean,
    gesturesOnly: Boolean,
    onKey: (Int, List<String>) -> Unit,
    onGesture: (String, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val onKeyNow by rememberUpdatedState(onKey)
    val onGestureNow by rememberUpdatedState(onGesture)
    val extendNow by rememberUpdatedState(gesturesOnly)

    var box by remember { mutableStateOf(IntSize.Zero) }
    var open by remember { mutableStateOf(false) }
    var leftSide by remember { mutableStateOf(true) }
    var geo by remember { mutableStateOf<EdgeGeo?>(null) }
    var cat by remember { mutableIntStateOf(-1) }
    var hot by remember { mutableIntStateOf(-1) }
    var leftOrigin by remember { mutableStateOf(Offset.Zero) }
    var rightOrigin by remember { mutableStateOf(Offset.Zero) }

    // a light tick each time the finger lands on a new group or item
    LaunchedEffect(cat, hot) {
        if (open && (cat >= 0 || hot >= 0)) HapticUtil.performLightTick(haptics)
    }
    LaunchedEffect(enabled) {
        if (!enabled) { open = false; cat = -1; hot = -1 }
    }

    fun makeGeo(left: Boolean, y: Float): EdgeGeo {
        fun px(v: Float): Float = with(density) { v.dp.toPx() }
        val ext = extendNow
        val groups = if (ext) listOf(EXTEND_DRAG) else if (left) LEFT_GROUPS else listOf(EDIT)
        return EdgeGeo(
            left = left, w = box.width.toFloat(), h = box.height.toFloat(), anchorY = y,
            groups = groups, twoLevel = !ext && left,
            pitch = px(48f), rowH = px(44f), inset = px(36f), catW = px(108f), itemW = px(160f),
            gap = px(8f), slack = px(28f), pad = px(12f),
        )
    }

    fun fire(item: MItem) {
        HapticUtil.performClick(haptics)
        val gs = item.gesture
        if (gs != null) onGestureNow(gs, item.dir) else onKeyNow(item.key, item.mods)
    }

    // one finger's whole life on a strip: down, drag, lift
    suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.strip(left: Boolean) {
        val down = awaitFirstDown(requireUnconsumed = false)
        down.consume()
        val origin = if (left) leftOrigin else rightOrigin
        val start = origin + down.position
        val slop = viewConfiguration.touchSlop
        val extend = extendNow
        var shown = false

        fun openMenu() {
            geo = makeGeo(left, start.y)
            leftSide = left
            cat = -1; hot = -1
            open = true
            shown = true
            HapticUtil.performLightTick(haptics)
        }

        // on an extended display a quick tap must stay a tap, so the menu waits until the finger really drags
        if (!extend) openMenu()

        while (true) {
            val ev = awaitPointerEvent()
            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
            c.consume()
            val f = origin + c.position
            if (!shown && (f - start).getDistance() > slop) openMenu()
            if (shown) {
                val g = geo
                if (g != null) {
                    val s = select(g, f, cat)
                    cat = s.first; hot = s.second
                }
            }
            if (!c.pressed) break
        }

        val g = geo
        var item: MItem? = null
        if (shown && g != null) {
            item = if (g.twoLevel) g.groups.getOrNull(cat)?.items?.getOrNull(hot)
            else g.groups[0].items.getOrNull(hot)
        }
        val wasShown = shown
        open = false; cat = -1; hot = -1

        if (item != null) {
            fire(item)
        } else if (!wasShown && extend) {
            // plain tap on an extended display: switch desktop (left edge goes to the desktop on the left)
            HapticUtil.performClick(haptics)
            android.util.Log.d("CastGesture", "extend edge tap -> swipe ${if (left) "right" else "left"}")
            onGestureNow("swipe", if (left) "right" else "left")
        }
    }

    // this layer is only drawing space: apart from the two strips it has no pointer input, so touches fall through to the Mac viewer
    Box(modifier = modifier.onSizeChanged { box = it }) {
        if (enabled && box.width > 0) {
            if (open) {
                val g = geo
                if (g != null) MenuLayer(g, cat, hot)
            }
            EdgeStrip(
                left = true, active = open && leftSide,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .onGloballyPositioned { leftOrigin = it.positionInParent() }
                    .pointerInput(Unit) { awaitEachGesture { strip(true) } },
            )
            EdgeStrip(
                left = false, active = open && !leftSide,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .onGloballyPositioned { rightOrigin = it.positionInParent() }
                    .pointerInput(Unit) { awaitEachGesture { strip(false) } },
            )
        }
    }
}

/** Just a faint grab line on the screen edge. The 30dp strip around it is invisible but still catches the touch. */
@Composable
private fun EdgeStrip(left: Boolean, active: Boolean, modifier: Modifier) {
    val a by animateFloatAsState(if (active) 0.7f else 0.2f)
    Box(
        modifier = modifier
            .fillMaxHeight(0.62f)
            .width(30.dp)
    ) {
        Box(
            modifier = Modifier
                .align(if (left) Alignment.CenterStart else Alignment.CenterEnd)
                .padding(horizontal = 6.dp)
                .width(3.dp)
                .height(36.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = a))
        )
    }
}

/** The open menu: one or two columns of pills, drawn with the app's own Material colours. */
@Composable
private fun MenuLayer(g: EdgeGeo, cat: Int, hot: Int) {
    val d = LocalDensity.current
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, spring(dampingRatio = 0.75f, stiffness = 700f)) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val p = appear.value
                alpha = p.coerceIn(0f, 1f)
                val s = 0.88f + 0.12f * p
                scaleX = s
                scaleY = s
                transformOrigin = TransformOrigin(if (g.left) 0f else 1f, (g.anchorY / max(1f, g.h)).coerceIn(0f, 1f))
            }
    ) {
        for (i in 0 until g.col1Count) {
            val label: String
            val hint: String
            val state: Int
            if (g.twoLevel) {
                label = g.groups[i].label
                hint = "›"
                state = if (i == cat) 1 else 0
            } else {
                val entry = g.groups[0].items[i]
                label = entry.label
                hint = entry.hint
                state = if (i == hot) 2 else 0
            }
            EdgePill(
                x = g.xOf(g.inset, g.col1Width),
                y = g.col1Top + i * g.pitch + (g.pitch - g.rowH) / 2f,
                wDp = with(d) { g.col1Width.toDp() }, hDp = with(d) { g.rowH.toDp() },
                label = label, hint = hint, state = state,
            )
        }
        if (g.twoLevel && cat in g.groups.indices) {
            val items = g.groups[cat].items
            val top = g.col2Top(cat)
            items.forEachIndexed { j, entry ->
                EdgePill(
                    x = g.xOf(g.inset + g.catW + g.gap, g.itemW),
                    y = top + j * g.pitch + (g.pitch - g.rowH) / 2f,
                    wDp = with(d) { g.itemW.toDp() }, hDp = with(d) { g.rowH.toDp() },
                    label = entry.label, hint = entry.hint, state = if (j == hot) 2 else 0,
                )
            }
        }
    }
}

/** state: 0 = plain, 1 = the group that is currently open, 2 = the entry under the finger. */
@Composable
private fun EdgePill(x: Float, y: Float, wDp: androidx.compose.ui.unit.Dp, hDp: androidx.compose.ui.unit.Dp, label: String, hint: String, state: Int) {
    val cs = MaterialTheme.colorScheme
    val bg by animateColorAsState(
        when (state) {
            2 -> cs.primaryContainer
            1 -> cs.secondaryContainer
            else -> cs.surfaceContainerHigh.copy(alpha = 0.94f)
        }
    )
    val fg by animateColorAsState(
        when (state) {
            2 -> cs.onPrimaryContainer
            1 -> cs.onSecondaryContainer
            else -> cs.onSurface
        }
    )
    val scale by animateFloatAsState(if (state == 2) 1.06f else 1f)
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .size(wDp, hDp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(if (state == 2) 8.dp else 2.dp, shape)
            .background(bg, shape)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (hint.isNotEmpty()) {
            Text(
                hint,
                style = MaterialTheme.typography.labelMedium,
                color = fg.copy(alpha = 0.65f),
                maxLines = 1,
            )
        }
    }
}
