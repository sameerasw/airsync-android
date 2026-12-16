package com.sameerasw.airsync.presentation.ui.components.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.sameerasw.airsync.cast.CastManager
import com.sameerasw.airsync.cast.CastPrefs
import com.sameerasw.airsync.cast.CastState
import com.sameerasw.airsync.presentation.ui.components.RoundedCardContainer
import com.sameerasw.airsync.presentation.ui.components.cards.IconToggleItem
import com.sameerasw.airsync.presentation.ui.components.sliders.ConfigSliderItem
import com.sameerasw.airsync.utils.HapticUtil

/** Viewer-side settings the screen reads live; every change is also saved to [CastPrefs]. */
@Stable
class CastViewSettings(prefs: CastPrefs) {
    var cursorSpeed by mutableFloatStateOf(prefs.cursorSpeed)
    var reverseScroll by mutableStateOf(prefs.reverseScroll)
    var showStats by mutableStateOf(prefs.showStats)
    var sharp by mutableStateOf(prefs.sharpText)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastSettingsSheet(
    state: CastState,
    extend: Boolean,
    prefs: CastPrefs,
    settings: CastViewSettings,
    onDismiss: () -> Unit,
    onStop: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(Unit) { if (!extend) CastManager.requestSources() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Cast settings", style = MaterialTheme.typography.titleLarge)

            SectionLabel("Picture")
            RoundedCardContainer {
                ChoiceCard(
                    title = "Quality",
                    options = listOf("Low" to "low", "Balanced" to "balanced", "High" to "high"),
                    selected = state.quality,
                ) {
                    HapticUtil.performLightTick(haptics)
                    prefs.quality = it
                    CastManager.setQuality(it)
                }
                ChoiceCard(
                    title = "Frame rate",
                    options = listOf("30 fps" to "30", "60 fps" to "60"),
                    selected = state.fps.toString(),
                ) {
                    HapticUtil.performLightTick(haptics)
                    prefs.fps = it.toInt()
                    CastManager.setFps(it.toInt())
                }
                if (extend) {
                    IconToggleItem(
                        title = "Sharp text",
                        description = "Retina-style extended display. Takes effect the next time you start one.",
                        isChecked = settings.sharp,
                        onCheckedChange = { settings.sharp = it; prefs.sharpText = it },
                    )
                }
            }

            SectionLabel("Sound")
            RoundedCardContainer {
                IconToggleItem(
                    title = "Sound from Mac",
                    description = if (state.audioSupported) "Plays what the Mac is playing on this phone." else "This Mac cannot share its sound (needs macOS 13 or newer).",
                    isChecked = state.audioOn,
                    enabled = state.audioSupported,
                    onCheckedChange = { prefs.audio = it; CastManager.setAudio(it) },
                )
            }

            SectionLabel("Pointer")
            RoundedCardContainer {
                ConfigSliderItem(
                    title = "Cursor speed (trackpad)",
                    value = settings.cursorSpeed,
                    onValueChange = { settings.cursorSpeed = it },
                    valueRange = 0.6f..3.2f,
                    onValueChangeFinished = { prefs.cursorSpeed = settings.cursorSpeed },
                )
                IconToggleItem(
                    title = "Reverse scroll direction",
                    description = "Two-finger scroll moves the page the other way.",
                    isChecked = settings.reverseScroll,
                    onCheckedChange = { settings.reverseScroll = it; prefs.reverseScroll = it },
                )
            }

            if (!extend && state.sources.size > 1) {
                SectionLabel("Display")
                RoundedCardContainer {
                    state.sources.forEach { s ->
                        Card(
                            onClick = { HapticUtil.performLightTick(haptics); CastManager.switchDisplay(s.id) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.extraSmall,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(if (s.main) "${s.name} (main)" else s.name, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        "${s.w} × ${s.h}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (s.id == state.display) Icon(Icons.Rounded.Check, contentDescription = "Showing", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }

            SectionLabel("Debug")
            RoundedCardContainer {
                IconToggleItem(
                    title = "Show stats",
                    description = "Frames per second and bitrate on the status chip.",
                    isChecked = settings.showStats,
                    onCheckedChange = { settings.showStats = it; prefs.showStats = it },
                )
            }

            Button(
                onClick = { HapticUtil.performClick(haptics); onStop() },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) { Text("Stop casting") }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceCard(title: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraSmall,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                options.forEachIndexed { i, (label, value) ->
                    SegmentedButton(
                        selected = selected == value,
                        onClick = { onSelect(value) },
                        shape = SegmentedButtonDefaults.itemShape(index = i, count = options.size),
                    ) { Text(label) }
                }
            }
        }
    }
}
