package com.sameerasw.airsync.presentation.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private const val CMD = "command"
private const val SHIFT = "shift"
private const val OPT = "option"
private const val CTRL = "ctrl"

private class Key(val label: String, val code: Int, val mods: List<String> = emptyList())
private class Act(val label: String, val action: String, val dir: String? = null)

// Mac virtual key codes
private val EDIT = listOf(
    Key("Cut", 7, listOf(CMD)), Key("Copy", 8, listOf(CMD)), Key("Paste", 9, listOf(CMD)),
    Key("Select all", 0, listOf(CMD)), Key("Undo", 6, listOf(CMD)), Key("Redo", 6, listOf(CMD, SHIFT)),
    Key("Find", 3, listOf(CMD)), Key("Save", 1, listOf(CMD)),
)
private val APPS = listOf(
    Key("Switch app", 48, listOf(CMD)), Key("Close window", 13, listOf(CMD)), Key("Quit app", 12, listOf(CMD)),
    Key("New tab", 17, listOf(CMD)), Key("Spotlight", 49, listOf(CMD)), Key("Minimise", 46, listOf(CMD)),
    Key("Hide app", 4, listOf(CMD)), Key("Screenshot", 21, listOf(CMD, SHIFT)),
    Key("Force quit", 53, listOf(CMD, OPT)), Key("Lock Mac", 12, listOf(CTRL, CMD)),
)
private val KEYS = listOf(
    Key("Esc", 53), Key("Tab", 48), Key("Return", 36), Key("Delete", 51),
)
private val GESTURES = listOf(
    Act("Mission Control", "swipe", "up"), Act("App windows", "swipe", "down"),
    Act("Next Space", "swipe", "left"), Act("Previous Space", "swipe", "right"),
    Act("Show Desktop", "spread"), Act("Launchpad", "pinch"),
)

/**
 * A popup of the Mac shortcuts worth having on a phone, plus the multi-finger gestures as plain buttons
 * (handy on the extended display and whenever a 3-finger swipe is awkward).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CastShortcutsSheet(
    onDismiss: () -> Unit,
    onKey: (Int, List<String>) -> Unit,
    onGesture: (String, String?) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Section("Mac gestures") {
                GESTURES.forEach { a ->
                    FilledTonalButton(onClick = { onGesture(a.action, a.dir); onDismiss() }) { Text(a.label) }
                }
            }
            Section("Edit") {
                EDIT.forEach { k -> FilledTonalButton(onClick = { onKey(k.code, k.mods) }) { Text(k.label) } }
            }
            Section("Apps and windows") {
                APPS.forEach { k -> FilledTonalButton(onClick = { onKey(k.code, k.mods) }) { Text(k.label) } }
            }
            Section("Keys") {
                KEYS.forEach { k -> FilledTonalButton(onClick = { onKey(k.code, k.mods) }) { Text(k.label) } }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) { content() }
}
