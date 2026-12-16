package com.sameerasw.airsync.presentation.ui.screens

import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.sameerasw.airsync.cast.CastManager
import com.sameerasw.airsync.cast.CastPrefs
import com.sameerasw.airsync.presentation.ui.components.CastWheel
import com.sameerasw.airsync.presentation.ui.components.CastTouchConfig
import com.sameerasw.airsync.presentation.ui.components.CastViewport
import com.sameerasw.airsync.presentation.ui.components.KeyboardInputSheet
import com.sameerasw.airsync.presentation.ui.components.KeyboardModifiers
import com.sameerasw.airsync.presentation.ui.components.KeyboardSheetState
import com.sameerasw.airsync.presentation.ui.components.ModifierStatus
import com.sameerasw.airsync.presentation.ui.components.castTouch
import com.sameerasw.airsync.presentation.ui.components.sendGesture
import com.sameerasw.airsync.presentation.ui.components.sheets.CastSettingsSheet
import com.sameerasw.airsync.presentation.ui.components.sheets.CastViewSettings
import com.sameerasw.airsync.utils.HapticUtil
import java.util.Locale

/**
 * Full-screen viewer for the Mac screen or the extended display. Everything here is AirSync's own Material 3 look:
 * AirSyncTheme (set by the activity), the floating toolbar, bottom sheets and the same keyboard sheet as Remote Control.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CastViewerScreen(extend: Boolean, prefs: CastPrefs, onClose: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val cs by CastManager.state.collectAsState()
    val stats by CastManager.stats.collectAsState()

    val vp = remember { CastViewport() }
    val settings = remember { CastViewSettings(prefs) }
    var trackpad by remember { mutableStateOf(prefs.trackpad(extend)) }
    var barVisible by remember { mutableStateOf(!extend) }       // an extended display starts clean
    var showSettings by remember { mutableStateOf(false) }
    var showKeyboard by remember { mutableStateOf(false) }
    var activeMods by remember { mutableStateOf(setOf<String>()) }

    val controlNow by rememberUpdatedState(cs.control)
    val trackpadNow by rememberUpdatedState(trackpad)
    val settingsNow by rememberUpdatedState(settings)
    val whyNow by rememberUpdatedState(cs.controlWhy)
    val lastHint = remember { LongArray(1) }

    val touchCfg = remember(vp) {
        CastTouchConfig(
            control = { controlNow },
            trackpad = { trackpadNow },
            cursorSpeed = { settingsNow.cursorSpeed },
            reverseScroll = { settingsNow.reverseScroll },
            onViewOnlyTouch = {
                val t = SystemClock.uptimeMillis()
                if (t - lastHint[0] > 4000) {
                    lastHint[0] = t
                    Toast.makeText(
                        context,
                        if (whyNow == "accessibility") "The Mac needs Accessibility permission for AirSync before it can be controlled."
                        else "View only. Turn on Control in the Mac's Casting window. You can still pinch to zoom.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
        )
    }

    // lift the picture above the keyboard sheet (the sheet reports how much of the screen it covers)
    val coveredPx = if (showKeyboard && !extend) KeyboardSheetState.coveredPx.intValue else 0
    LaunchedEffect(coveredPx) { vp.setCovered(coveredPx.toFloat()) }

    // a new picture shape (display switched, window resized on the Mac): start unzoomed
    LaunchedEffect(cs.videoW, cs.videoH) { vp.reset() }

    BackHandler {
        when {
            showSettings || showKeyboard -> { showSettings = false; showKeyboard = false }
            !barVisible && cs.live -> barVisible = true
            else -> { CastManager.stop("phone"); onClose() }
        }
    }

    if (!cs.live) {
        WaitingScreen(extend = extend, onCancel = { CastManager.stop("phone"); onClose() })
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { vp.rootW = it.width.toFloat(); vp.rootH = it.height.toFloat(); vp.clamp() },
        contentAlignment = Alignment.Center
    ) {
        // the picture: letterboxed to the video's aspect ratio so a touch maps to a plain fraction
        if (cs.videoW > 0 && cs.videoH > 0) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(h: SurfaceHolder) { CastManager.decoder.setSurface(h.surface) }
                            override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {}
                            override fun surfaceDestroyed(h: SurfaceHolder) { CastManager.decoder.setSurface(null) }
                        })
                    }
                },
                modifier = Modifier
                    .fitAspect(cs.videoW, cs.videoH)
                    .onSizeChanged { vp.contentW = it.width.toFloat(); vp.contentH = it.height.toFloat(); vp.clamp() }
                    .graphicsLayer { scaleX = vp.zoom; scaleY = vp.zoom; translationX = vp.tx; translationY = vp.ty + vp.shiftY }
            )
        }

        // touch layer, above the picture and below the controls
        Box(
            modifier = Modifier
                .fillMaxSize()
                .castTouch(vp, touchCfg, haptics)
        )

        // status chip + toolbar handle
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .safeDrawingPadding()
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AnimatedVisibility(visible = barVisible, enter = fadeIn(), exit = fadeOut()) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Text(statusText(extend, cs.control, cs.controlWhy, cs.codec, cs.sharp), style = MaterialTheme.typography.labelLarge)
                        if (settings.showStats) {
                            Text(
                                "${stats.fps} fps · ${String.format(Locale.US, "%.1f", stats.kbps / 1000.0)} Mbps · ${cs.videoW}×${cs.videoH}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            FilledTonalIconButton(
                onClick = { HapticUtil.performLightTick(haptics); barVisible = !barVisible },
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = if (barVisible) 0.92f else 0.55f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) { Icon(Icons.Rounded.MoreVert, contentDescription = if (barVisible) "Hide controls" else "Show controls") }
        }

        // the Mac is on its lock screen: say so instead of showing a mystery
        AnimatedVisibility(
            visible = cs.locked,
            modifier = Modifier.align(Alignment.Center),
            enter = fadeIn(), exit = fadeOut()
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(24.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Lock, contentDescription = null)
                    Text("Your Mac is locked. Unlock it on the Mac, then this picture comes back.", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        // floating toolbar, the same component AirSync uses for its tabs
        AnimatedVisibility(
            visible = barVisible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            HorizontalFloatingToolbar(
                expanded = true,
                modifier = Modifier.navigationBarsPadding().padding(bottom = 16.dp),
                colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
                floatingActionButton = {
                    FloatingToolbarDefaults.StandardFloatingActionButton(
                        onClick = { HapticUtil.performClick(haptics); CastManager.stop("phone"); onClose() }
                    ) { Icon(Icons.Rounded.Close, contentDescription = "Stop casting") }
                },
                content = {
                    ToolbarToggle(
                        selected = trackpad,
                        onClick = {
                            trackpad = !trackpad
                            prefs.setTrackpad(extend, trackpad)
                            if (trackpad) HapticUtil.performToggleOn(haptics) else HapticUtil.performToggleOff(haptics)
                            Toast.makeText(
                                context,
                                if (trackpad) "Trackpad: drag moves the cursor, tap clicks, two-finger tap right-clicks, double-tap and hold drags"
                                else "Touch: the finger is the mouse",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    ) { Icon(if (trackpad) Icons.Rounded.Mouse else Icons.Rounded.TouchApp, contentDescription = if (trackpad) "Trackpad mode" else "Touch mode") }

                    if (!extend) {
                        ToolbarButton(onClick = { HapticUtil.performLightTick(haptics); showKeyboard = true }) {
                            Icon(Icons.Rounded.Keyboard, contentDescription = "Keyboard")
                        }
                    }
                    ToolbarButton(onClick = { HapticUtil.performLightTick(haptics); vp.reset() }) {
                        Icon(Icons.Rounded.FitScreen, contentDescription = "Fit to screen")
                    }
                    if (cs.audioSupported) {
                        ToolbarToggle(
                            selected = cs.audioOn,
                            onClick = {
                                val on = !cs.audioOn
                                prefs.audio = on
                                CastManager.setAudio(on)
                                if (on) HapticUtil.performToggleOn(haptics) else HapticUtil.performToggleOff(haptics)
                            }
                        ) {
                            Icon(
                                if (cs.audioOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                                contentDescription = if (cs.audioOn) "Mute Mac sound" else "Play Mac sound"
                            )
                        }
                    }
                    ToolbarButton(onClick = { HapticUtil.performLightTick(haptics); showSettings = true }) {
                        Icon(Icons.Rounded.Tune, contentDescription = "Cast settings")
                    }
                }
            )
        }

        // press-and-hold shortcuts wheel: only its small dot takes touches, everything else still reaches the Mac.
        // An extended display takes no typed keys, so there the wheel only offers the gestures.
        CastWheel(
            enabled = cs.control && !cs.locked,
            gesturesOnly = extend,
            onKey = { code, m -> CastManager.sendKeyCode(code, m) },
            onGesture = { a, d -> sendGesture(a, d) },
            modifier = Modifier.fillMaxSize(),
        )
    }

    if (showSettings) {
        CastSettingsSheet(
            state = cs,
            extend = extend,
            prefs = prefs,
            settings = settings,
            onDismiss = { showSettings = false },
            onStop = { showSettings = false; CastManager.stop("phone"); onClose() },
        )
    }

    if (showKeyboard && !extend) {
        val mods = KeyboardModifiers(
            shift = ModifierStatus("shift" in activeMods),
            ctrl = ModifierStatus("ctrl" in activeMods),
            option = ModifierStatus("option" in activeMods),
            command = ModifierStatus("command" in activeMods),
            fn = ModifierStatus("fn" in activeMods),
        )
        KeyboardInputSheet(
            onDismiss = { showKeyboard = false },
            onType = { text, _, m -> CastManager.sendType(text, m) },
            onKeyPress = { code, _, m -> CastManager.sendKeyCode(code, m) },
            onClearModifiers = { activeMods = emptySet() },
            modifiers = mods,
            onToggleModifier = { m -> activeMods = if (m in activeMods) activeMods - m else activeMods + m },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WaitingScreen(extend: Boolean, onCancel: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center
    ) {
        IconButton(onClick = onCancel, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Cancel")
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(32.dp)
        ) {
            LoadingIndicator()
            Text(
                if (extend) "Waiting for your Mac to add the display" else "Waiting for your Mac",
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                "Allow it in the prompt on the Mac. It asks every time.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ToolbarButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    IconButton(onClick = onClick, content = content)
}

/** A toolbar button that shows an on / off state the way AirSync's tab bar shows the selected tab. */
@Composable
private fun ToolbarToggle(selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    IconButton(
        onClick = onClick,
        colors = if (selected) {
            IconButtonDefaults.filledIconButtonColors(
                contentColor = MaterialTheme.colorScheme.primary,
                containerColor = MaterialTheme.colorScheme.background,
            )
        } else {
            IconButtonDefaults.iconButtonColors()
        },
        content = content
    )
}

private fun statusText(extend: Boolean, control: Boolean, why: String?, codec: String, sharp: Boolean): String {
    val what = if (extend) "Extended display" else "Mac screen"
    val ctl = when {
        control -> if (extend) "touch control" else "control on"
        why == "accessibility" -> "view only (Mac needs Accessibility)"
        else -> "view only"
    }
    val c = codec.replace("h", "H.")
    return buildString {
        append(what).append(" · ").append(ctl).append(" · ").append(c)
        if (sharp) append(" · sharp")
    }
}

/** Fits a child of the given video shape inside the incoming constraints (letterbox), centred by the parent. */
private fun Modifier.fitAspect(w: Int, h: Int): Modifier = this.layout { measurable, constraints ->
    val k = minOf(constraints.maxWidth.toFloat() / w, constraints.maxHeight.toFloat() / h)
    val tw = (w * k).toInt().coerceAtLeast(1)
    val th = (h * k).toInt().coerceAtLeast(1)
    val p = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(tw, th))
    layout(tw, th) { p.place(0, 0) }
}
