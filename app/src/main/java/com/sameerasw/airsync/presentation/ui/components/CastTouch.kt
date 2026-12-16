package com.sameerasw.airsync.presentation.ui.components

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import com.sameerasw.airsync.cast.CastManager
import com.sameerasw.airsync.utils.HapticUtil
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Zoom / pan of the video plus the sizes needed to turn a screen point into a point on the Mac display.
 * The video box is centred in the root, scaled around its centre (graphicsLayer default), then translated.
 */
@Stable
class CastViewport {
    var zoom by mutableFloatStateOf(1f)
    var tx by mutableFloatStateOf(0f)
    var ty by mutableFloatStateOf(0f)

    // set from onSizeChanged (plain fields: only gesture code and clamp() read them)
    var rootW = 0f
    var rootH = 0f

    /** Pixels at the bottom covered by the keyboard sheet; the picture is centred in what is left above it. */
    var inset by mutableFloatStateOf(0f)
    private val viewH: Float get() = max(1f, rootH - inset)
    val shiftY: Float get() = -inset / 2f

    fun setCovered(px: Float) {
        if (px == inset) return
        inset = px
        followCursor()   // keep the cursor / last tapped point above the sheet
        clamp()
    }
    var contentW = 0f
    var contentH = 0f

    // trackpad cursor, as fractions of the Mac display
    var curX = 0.5
    var curY = 0.5

    // double-tap-and-hold drag bookkeeping
    var lastTapUp = 0L
    var lastTapX = 0f
    var lastTapY = 0f
    var lastSend = 0L

    fun reset() { zoom = 1f; tx = 0f; ty = 0f }

    fun clamp() {
        val mx = max(0f, (contentW * zoom - rootW) / 2f)
        val my = max(0f, (contentH * zoom - viewH) / 2f)
        tx = tx.coerceIn(-mx, mx)
        ty = ty.coerceIn(-my, my)
    }

    /** True when a screen point is in the black bars around the picture (never while zoomed in). */
    fun inBars(x: Float, y: Float): Boolean {
        if (contentW <= 0f || contentH <= 0f) return false
        val hw = contentW * zoom / 2f
        val hh = contentH * zoom / 2f
        val cx = rootW / 2f + tx
        val cy = rootH / 2f + shiftY + ty
        val m = 8f   // ignore the hairline next to the picture
        return x < cx - hw - m || x > cx + hw + m || y < cy - hh - m || y > cy + hh + m
    }

    /** Screen point -> fraction (0..1) of the Mac display, undoing centring, zoom and pan. */
    fun frac(x: Float, y: Float): Pair<Double, Double>? {
        if (contentW <= 0f || contentH <= 0f) return null
        val lx = (x - rootW / 2f - tx) / zoom + contentW / 2f
        val ly = (y - rootH / 2f - shiftY - ty) / zoom + contentH / 2f
        val fx = (lx / contentW).coerceIn(0f, 1f).toDouble()
        val fy = (ly / contentH).coerceIn(0f, 1f).toDouble()
        curX = fx; curY = fy          // touch mode: remember the last point so the picture can follow it
        return Pair(fx, fy)
    }

    /** While zoomed in, pan so the trackpad cursor never leaves the visible part. */
    fun followCursor(margin: Float = 80f) {
        if (contentW <= 0f) return
        val sx = rootW / 2f + tx + (curX.toFloat() * contentW - contentW / 2f) * zoom
        val sy = rootH / 2f + shiftY + ty + (curY.toFloat() * contentH - contentH / 2f) * zoom
        if (sx < margin) tx += margin - sx else if (sx > rootW - margin) tx -= sx - (rootW - margin)
        if (sy < margin) ty += margin - sy else if (sy > viewH - margin) ty -= sy - (viewH - margin)
        clamp()
    }
}

/** What the gesture layer needs to know right now; read on every gesture so changes apply immediately. */
class CastTouchConfig(
    val control: () -> Boolean,
    val trackpad: () -> Boolean,
    val cursorSpeed: () -> Float,
    val reverseScroll: () -> Boolean,
    val onViewOnlyTouch: () -> Unit,
)

private enum class G { PENDING, CURSOR, DRAG, TWO, MULTI, DONE }

private const val SCROLL_GAIN = 1.5f

private fun mouse(a: String, b: String, p: Pair<Double, Double>) {
    CastManager.sendInput(JSONObject().put("k", "m").put("a", a).put("b", b).put("x", p.first).put("y", p.second))
}

private fun click(b: String, p: Pair<Double, Double>) {
    mouse("move", b, p); mouse("down", b, p); mouse("up", b, p)
}

/** 3/4-finger gestures. The Mac maps them to its own shortcuts (Mission Control, Spaces, Show Desktop...). */
fun sendGesture(a: String, d: String? = null) {
    val o = JSONObject().put("k", "g").put("a", a)
    if (d != null) o.put("d", d)
    CastManager.sendInput(o)
}

private fun wheel(p: Pair<Double, Double>, dx: Float, dy: Float) {
    CastManager.sendInput(
        JSONObject().put("k", "m").put("a", "wheel").put("x", p.first).put("y", p.second).put("dx", dx.toDouble()).put("dy", dy.toDouble())
    )
}

/**
 * Touch -> Mac mouse.
 *  Touch mode : the finger is the mouse. Tap = left click, drag = left drag, long press = right click.
 *  Trackpad   : one finger moves the cursor (with a little acceleration), tap clicks, two-finger tap = right click,
 *               double-tap and hold = drag, long press = right click.
 *  Both       : two-finger drag scrolls, pinch zooms (1x..4x, the cursor is followed while zoomed).
 *               The two-finger gesture is decided once, from how far the fingers' centre moved versus how much
 *               the distance between them changed, and then stays locked, so a scroll never zooms and a pinch never scrolls.
 *               3 or 4 fingers: swipe up/down/left/right and (4 fingers) pinch / spread.
 */
fun Modifier.castTouch(vp: CastViewport, cfg: CastTouchConfig, haptics: HapticFeedback): Modifier =
    pointerInput(vp) {
        val slop = viewConfiguration.touchSlop
        // a slow tap must stay a left click: right click needs a deliberate hold of at least 0.7 s
        val longPressMs = maxOf(viewConfiguration.longPressTimeoutMillis, 700L)

        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val ctl = cfg.control()
            val pad = cfg.trackpad()
            val speed = cfg.cursorSpeed()
            val sign = if (cfg.reverseScroll()) -1f else 1f

            // A touch that starts in the black bars is a gesture strip: one finger swipes up/down/left/right
            // (Mission Control, App windows, Spaces). Phones often swallow 3-finger swipes for their own use; this never is.
            if (vp.inBars(down.position.x, down.position.y)) {
                if (!ctl) cfg.onViewOnlyTouch()
                val x0 = down.position.x
                val y0 = down.position.y
                var fired = false
                while (true) {
                    val bev = awaitPointerEvent()
                    val live = bev.changes.filter { it.pressed }
                    if (live.isEmpty()) break
                    val ch = live.firstOrNull { it.id == down.id } ?: live[0]
                    if (!fired && ctl) {
                        val dx = ch.position.x - x0
                        val dy = ch.position.y - y0
                        val ax = abs(dx); val ay = abs(dy)
                        var dir: String? = null
                        if (max(ax, ay) > slop * 5f) {
                            if (ax > ay * 1.6f) dir = if (dx < 0) "left" else "right"
                            else if (ay > ax * 1.6f) dir = if (dy < 0) "up" else "down"
                        }
                        if (dir != null) {
                            Log.d("CastGesture", "bar swipe $dir dx=$dx dy=$dy")
                            sendGesture("swipe", dir)
                            HapticUtil.performClick(haptics)
                            fired = true
                        }
                    }
                    bev.changes.forEach { it.consume() }
                }
                return@awaitEachGesture
            }

            var g = G.PENDING
            val sx = down.position.x
            val sy = down.position.y
            var lastX = sx
            var lastY = sy
            val t0 = down.uptimeMillis
            var lastT = t0
            val armed = pad && ctl && t0 - vp.lastTapUp < 300 && abs(sx - vp.lastTapX) < slop * 3 && abs(sy - vp.lastTapY) < slop * 3

            fun target(x: Float, y: Float): Pair<Double, Double>? = if (pad) Pair(vp.curX, vp.curY) else vp.frac(x, y)

            fun sendMove(p: Pair<Double, Double>) {
                val now = SystemClock.uptimeMillis()
                if (now - vp.lastSend >= 8) { vp.lastSend = now; mouse("move", "l", p) }
            }

            if (!ctl) cfg.onViewOnlyTouch()
            if (armed) {
                val p = Pair(vp.curX, vp.curY)
                mouse("move", "l", p); mouse("down", "l", p)
                g = G.DRAG
            }

            var prev = 1
            var twoDecided = 0      // 0 undecided, 1 scroll, 2 zoom
            var twoMoved = false
            var twoAt = 0L
            var span0 = 0f
            var prevSpan = 0f
            var lastAx = 0f
            var lastAy = 0f
            var startAx = 0f
            var startAy = 0f
            val multiStart = HashMap<PointerId, Offset>()   // where each finger was when the 3/4-finger gesture (re)started
            var multiN = 0
            var multiSince = 0L
            var multiSpan0 = 1f
            var multiFired = false

            while (true) {
                val ev: PointerEvent? = if (g == G.PENDING) {
                    val remain = longPressMs - (SystemClock.uptimeMillis() - t0)
                    if (remain <= 0) null else withTimeoutOrNull(remain) { awaitPointerEvent() }
                } else {
                    awaitPointerEvent()
                }

                if (ev == null) {                        // held still long enough: right click
                    if (ctl && g == G.PENDING) {
                        Log.d("CastGesture", "right click: long press")
                        target(sx, sy)?.let { click("r", it); HapticUtil.performClick(haptics) }
                    }
                    g = G.DONE
                    continue
                }

                val pressed = ev.changes.filter { it.pressed }
                val n = pressed.size
                val now = SystemClock.uptimeMillis()

                if (n == 0) {                            // everything is up
                    val up = ev.changes.firstOrNull()?.position ?: Offset(lastX, lastY)
                    if (prev >= 2 && g == G.TWO) {
                        if (twoDecided == 0 && !twoMoved && now - twoAt < 250 && ctl) {
                            Log.d("CastGesture", "right click: two-finger tap")
                            target(lastAx, lastAy)?.let { click("r", it); HapticUtil.performClick(haptics) }
                        }
                    } else if (ctl) {
                        when (g) {
                            G.PENDING -> {
                                target(up.x, up.y)?.let { click("l", it) }
                                HapticUtil.performLightTick(haptics)
                                vp.lastTapUp = now; vp.lastTapX = up.x; vp.lastTapY = up.y
                            }
                            G.DRAG -> {
                                val p = if (pad) Pair(vp.curX, vp.curY) else vp.frac(up.x, up.y)
                                p?.let { mouse("move", "l", it); mouse("up", "l", it) }
                            }
                            else -> {}
                        }
                    }
                    break
                }

                if (n >= 3) {      // three or more fingers: a gesture, not a mouse
                    val now3 = SystemClock.uptimeMillis()
                    val cx = pressed.map { it.position.x }.average().toFloat()
                    val cy = pressed.map { it.position.y }.average().toFloat()
                    val spn = pressed.map { hypot(it.position.x - cx, it.position.y - cy) }.average().toFloat()
                    if (g != G.MULTI) {
                        if (g == G.DRAG && ctl) {
                            val p = if (pad) Pair(vp.curX, vp.curY) else vp.frac(lastX, lastY)
                            p?.let { mouse("up", "l", it) }
                        }
                        g = G.MULTI
                        multiN = -1; multiFired = false
                    }
                    if (n != multiN) {
                        // a finger landed or lifted: measure from here, so the jump of the average position is never read as a swipe
                        multiN = n; multiSince = now3
                        multiStart.clear()
                        multiSpan0 = max(1f, spn)
                    }
                    pressed.forEach { multiStart.getOrPut(it.id) { it.position } }
                    if (!multiFired && ctl && now3 - multiSince >= 50) {
                        // average movement of every finger from its own start: adding or lifting a finger cannot fake a swipe
                        val dx = pressed.map { it.position.x - multiStart.getValue(it.id).x }.average().toFloat()
                        val dy = pressed.map { it.position.y - multiStart.getValue(it.id).y }.average().toFloat()
                        val ratio = spn / multiSpan0
                        val swipeAt = slop * 6f
                        var gest: String? = null
                        var dir: String? = null
                        val ax = abs(dx); val ay = abs(dy)
                        if (max(ax, ay) > swipeAt) {
                            // only commit when one axis clearly wins; a diagonal waits until it does
                            if (ax > ay * 1.6f) { gest = "swipe"; dir = if (dx < 0) "left" else "right" }
                            else if (ay > ax * 1.6f) { gest = "swipe"; dir = if (dy < 0) "up" else "down" }
                        } else if (n >= 4 && ratio < 0.7f) gest = "pinch"
                        else if (n >= 4 && ratio > 1.4f) gest = "spread"
                        if (gest != null) {
                            Log.d("CastGesture", "fire $gest $dir n=$n dx=$dx dy=$dy ratio=$ratio")
                            sendGesture(gest, dir)
                            HapticUtil.performClick(haptics)
                            multiFired = true
                        }
                    }
                    prev = n
                    ev.changes.forEach { it.consume() }
                    continue
                }

                if (n >= 2 && prev < 2) {                // a second finger touched down
                    if (g == G.DRAG && ctl) {
                        val p = if (pad) Pair(vp.curX, vp.curY) else vp.frac(lastX, lastY)
                        p?.let { mouse("up", "l", it) }
                    }
                    g = G.TWO
                    twoDecided = 0; twoMoved = false; twoAt = now
                    val a = pressed[0].position; val b = pressed[1].position
                    span0 = hypot(a.x - b.x, a.y - b.y); prevSpan = span0
                    lastAx = (a.x + b.x) / 2f; lastAy = (a.y + b.y) / 2f
                    startAx = lastAx; startAy = lastAy
                } else if (n < prev && prev >= 2 && g == G.TWO) {    // one of two fingers lifted
                    if (twoDecided == 0 && !twoMoved && now - twoAt < 250 && ctl) {
                        Log.d("CastGesture", "right click: two-finger tap (one finger lifted)")
                        target(lastAx, lastAy)?.let { click("r", it); HapticUtil.performClick(haptics) }   // two-finger tap
                    }
                    g = G.DONE
                }
                prev = n

                if (g == G.TWO && n >= 2) {
                    val a = pressed[0].position; val b = pressed[1].position
                    val ax = (a.x + b.x) / 2f; val ay = (a.y + b.y) / 2f
                    val sp = hypot(a.x - b.x, a.y - b.y)
                    if (twoDecided == 0) {
                        // total movement since the second finger landed: centre travel = scroll, distance change = zoom
                        val dPan = hypot(ax - startAx, ay - startAy)
                        val dSpan = abs(sp - span0)
                        if (max(dPan, dSpan) > slop * 1.5f) twoDecided = if (dSpan > dPan) 2 else 1
                    }
                    if (twoDecided != 0) twoMoved = true
                    if (twoDecided == 2) {
                        vp.zoom = (vp.zoom * sp / max(1f, prevSpan)).coerceIn(1f, 4f)
                        vp.tx += ax - lastAx; vp.ty += ay - lastAy
                        vp.clamp()
                    } else if (twoDecided == 1 && ctl) {
                        target(ax, ay)?.let { wheel(it, (ax - lastAx) * SCROLL_GAIN * sign, (ay - lastAy) * SCROLL_GAIN * sign) }
                    }
                    prevSpan = sp; lastAx = ax; lastAy = ay
                } else if (n == 1 && g != G.TWO && g != G.MULTI && g != G.DONE) {
                    val pos = pressed[0].position
                    val moved = abs(pos.x - sx) > slop || abs(pos.y - sy) > slop
                    if (g == G.PENDING && moved) {
                        if (!ctl) g = G.DONE
                        else if (pad) g = G.CURSOR
                        else {
                            vp.frac(sx, sy)?.let { mouse("move", "l", it); mouse("down", "l", it) }
                            g = G.DRAG
                        }
                    }
                    if (ctl) {
                        if (pad && (g == G.CURSOR || (g == G.DRAG && armed))) {
                            val dx = pos.x - lastX; val dy = pos.y - lastY
                            val v = hypot(dx, dy) / max(1L, now - lastT)               // px per ms
                            val acc = (1f + v * 0.5f).coerceAtMost(3f)
                            val sw = max(1f, vp.contentW * vp.zoom); val sh = max(1f, vp.contentH * vp.zoom)
                            vp.curX = (vp.curX + (dx / sw * speed * acc).toDouble()).coerceIn(0.0, 1.0)
                            vp.curY = (vp.curY + (dy / sh * speed * acc).toDouble()).coerceIn(0.0, 1.0)
                            sendMove(Pair(vp.curX, vp.curY))
                            vp.followCursor()
                        } else if (g == G.DRAG) {
                            vp.frac(pos.x, pos.y)?.let { sendMove(it) }
                        }
                    }
                    lastX = pos.x; lastY = pos.y; lastT = now
                }
                ev.changes.forEach { it.consume() }
            }
        }
    }
