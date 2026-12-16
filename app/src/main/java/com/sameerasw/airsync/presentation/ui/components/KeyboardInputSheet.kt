@file:Suppress("DEPRECATION")
package com.sameerasw.airsync.presentation.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sameerasw.airsync.R
import kotlinx.coroutines.delay

enum class ShiftState {
    OFF,
    ON,
    LOCKED
}

data class ModifierStatus(
    val active: Boolean = false
)

data class KeyboardModifiers(
    val shift: ModifierStatus = ModifierStatus(),
    val ctrl: ModifierStatus = ModifierStatus(),
    val option: ModifierStatus = ModifierStatus(),
    val command: ModifierStatus = ModifierStatus(),
    val fn: ModifierStatus = ModifierStatus()
)

object MacKeycodes {
    private val keycodeMap = mapOf(
        'a' to 0,
        's' to 1,
        'd' to 2,
        'f' to 3,
        'h' to 4,
        'g' to 5,
        'z' to 6,
        'x' to 7,
        'c' to 8,
        'v' to 9,
        'b' to 11,
        'q' to 12,
        'w' to 13,
        'e' to 14,
        'r' to 15,
        'y' to 16,
        't' to 17,
        '1' to 18,
        '2' to 19,
        '3' to 20,
        '4' to 21,
        '6' to 22,
        '5' to 23,
        '=' to 24,
        '9' to 25,
        '7' to 26,
        '-' to 27,
        '8' to 28,
        '0' to 29,
        ']' to 30,
        'o' to 31,
        'u' to 32,
        '[' to 33,
        'i' to 34,
        'p' to 35,
        'l' to 37,
        'j' to 38,
        '\'' to 39,
        'k' to 40,
        ';' to 41,
        '\\' to 42,
        ',' to 43,
        '/' to 44,
        'n' to 45,
        'm' to 46,
        '.' to 47,
        ' ' to 49,
        '`' to 50,
        '!' to 18,
        '@' to 19,
        '#' to 20,
        '$' to 21,
        '%' to 23,
        '^' to 22,
        '&' to 26,
        '*' to 28,
        '(' to 25,
        ')' to 29,
        '_' to 27,
        '+' to 24,
        '{' to 33,
        '}' to 30,
        '|' to 42,
        ':' to 41,
        '\"' to 39,
        '<' to 43,
        '>' to 47,
        '?' to 44
    )

    fun getKeyCode(char: Char): Int? = keycodeMap[char.lowercaseChar()]

    const val ENTER = 36
    const val BACKSPACE = 51
    const val ESCAPE = 53
    const val SPACE = 49
    const val FN = 63
    const val LEFT = 123
    const val RIGHT = 124
    const val DOWN = 125
    const val UP = 126
}

/**
 * How many pixels the keyboard sheet currently covers from the bottom of the screen (0 when it is closed).
 * The Mac-screen viewer reads this to lift the picture so it is never hidden behind the sheet.
 */
object KeyboardSheetState {
    val coveredPx = mutableIntStateOf(0)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun KeyboardInputSheet(
    onDismiss: () -> Unit,
    onType: (String, Boolean, List<String>) -> Unit, // Boolean: isSystemKeyboard, List: modifiers
    onKeyPress: (Int, Boolean, List<String>) -> Unit, // Boolean: isSystemKeyboard, List: modifiers
    onClearModifiers: () -> Unit = {},
    modifiers: KeyboardModifiers = KeyboardModifiers(),
    onToggleModifier: (String) -> Unit = {}
) {
    fun getActiveModifiers(extras: List<String> = emptyList()): List<String> {
        val list = mutableListOf<String>()
        if (modifiers.shift.active) list.add("shift")
        if (modifiers.ctrl.active) list.add("ctrl")
        if (modifiers.option.active) list.add("option")
        if (modifiers.command.active) list.add("command")
        if (modifiers.fn.active) list.add("fn")
        list.addAll(extras)
        return list.distinct()
    }
    val screenView = LocalView.current
    DisposableEffect(Unit) {
        onDispose { KeyboardSheetState.coveredPx.intValue = 0 }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        dragHandle = {
            // The top of the drag handle is the top of the sheet, so everything below it is covered.
            Box(
                modifier = Modifier.onGloballyPositioned { c ->
                    val covered = screenView.rootView.height - c.boundsInWindow().top.toInt()
                    KeyboardSheetState.coveredPx.intValue = covered.coerceAtLeast(0)
                }
            ) { BottomSheetDefaults.DragHandle() }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainer
    ) {
        var isSystemKeyboard by remember { mutableStateOf(false) }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp)
                .navigationBarsPadding()
                .imePadding()
        ) {
            // Shared rows visible in both modes
            NavigationRow(
                onKeyPress = { onKeyPress(it, isSystemKeyboard, getActiveModifiers()) },
                onClearModifiers = { if (!isSystemKeyboard) onClearModifiers() },
                onToggleKeyboard = { isSystemKeyboard = !isSystemKeyboard }
            )
            Spacer(modifier = Modifier.height(4.dp))
            ModifierRow(
                modifiers = modifiers,
                onToggleModifier = onToggleModifier,
                onKeyPress = {
                    onKeyPress(it, isSystemKeyboard, getActiveModifiers())
                    if (!isSystemKeyboard) onClearModifiers()
                }
            )
            Spacer(modifier = Modifier.height(8.dp))

            if (isSystemKeyboard) {
                // System Keyboard mode
                SystemInputArea(
                    onType = { text, isSystem -> onType(text, isSystem, getActiveModifiers()) },
                    onKeyPress = { code, isSystem ->
                        onKeyPress(
                            code,
                            isSystem,
                            getActiveModifiers()
                        )
                    }
                )
            } else {
                // Custom/AirSync Keyboard
                CustomKeyboard(
                    onType = { text -> onType(text, false, getActiveModifiers()) },
                    onKeyPress = { code, isShifted ->
                        val extras = if (isShifted) listOf("shift") else emptyList()
                        onKeyPress(code, false, getActiveModifiers(extras))
                    },
                    onClearModifiers = onClearModifiers,
                    onSwitchToSystem = { isSystemKeyboard = true },
                )
            }
        }
    }
}

@Composable
private fun SystemInputArea(
    onType: (String, Boolean) -> Unit,
    onKeyPress: (Int, Boolean) -> Unit
) {
    // Sentinel strategy for System Keyboard
    val sentinel = "\u200B"
    var text by remember { mutableStateOf(sentinel) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Box(modifier = Modifier.padding(0.dp)) {
        // Invisible but focused text field
        OutlinedTextField(
            value = text,
            onValueChange = { newText ->
                if (newText.length < text.length) {
                    onKeyPress(MacKeycodes.BACKSPACE, true)
                } else if (newText.length > text.length) {
                    val added = newText.drop(text.length)
                    if (added == "\n") {
                        onKeyPress(MacKeycodes.ENTER, true)
                    } else if (added.isNotEmpty()) {
                        onType(added, true)
                    }
                }
                text = sentinel
            },
            modifier = Modifier
                .fillMaxWidth()
                .alpha(0f)
                .height(0.dp)
                .focusRequester(focusRequester),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CustomKeyboard(
    onType: (String) -> Unit,
    onKeyPress: (Int, Boolean) -> Unit,
    onClearModifiers: () -> Unit,
    onSwitchToSystem: () -> Unit
) {
    val view = LocalView.current
    fun performLightHaptic() {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun performHeavyHaptic() {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    var isSymbols by remember { mutableStateOf(false) }
    var shiftState by remember { mutableStateOf(ShiftState.OFF) }

    // Layers
    val numberRow = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")

    val row1Letters = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
    val row2Letters = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l")
    val row3Letters = listOf("z", "x", "c", "v", "b", "n", "m")

    val row1Symbols = listOf("!", "@", "#", "$", "%", "^", "&", "*", "(", ")")
    val row2Symbols = listOf("-", "_", "+", "=", "[", "]", "{", "}", "\\", "|")
    // Adjusted row 3 symbols (8 items to roughly match letter row width when no shift)
    val row3Symbols = listOf(";", ":", "'", "\"", ",", ".", "<", ">")

    val currentRow1 = if (isSymbols) row1Symbols else row1Letters
    val currentRow2 = if (isSymbols) row2Symbols else row2Letters
    val currentRow3 = if (isSymbols) row3Symbols else row3Letters

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .pointerInput(Unit) {
                detectDragGestures { _, _ ->
                    // Consume drag gestures on the keyboard to prevent accidental sheet dismissal
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Shared rows (Arrows and Modifiers) are now managed in KeyboardInputSheet

        // Dedicated Number Row
        ButtonGroup(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = {
                numberRow.forEach { char ->
                    val numInteraction = remember { MutableInteractionSource() }
                    FilledTonalIconButton(
                        onClick = {
                            performLightHaptic()
                            val keycode = MacKeycodes.getKeyCode(char.first())
                            if (keycode != null) {
                                onKeyPress(keycode, false)
                            } else {
                                onType(char)
                            }
                            onClearModifiers()
                        },
                        interactionSource = numInteraction,
                        colors = IconButtonDefaults.iconButtonVibrantColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .animateWidth(numInteraction),
                    ) {
                        Text(
                            text = char,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        )

        // Row 1
        ButtonGroup(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = {
                currentRow1.forEach { char ->
                    val displayLabel =
                        if (shiftState != ShiftState.OFF && !isSymbols) char.uppercase() else char
                    val row1Interaction = remember { MutableInteractionSource() }
                    FilledTonalIconButton(
                        onClick = {
                            performLightHaptic()
                            val keycode = MacKeycodes.getKeyCode(displayLabel.first())
                            if (keycode != null) {
                                val isShifted =
                                    shiftState == ShiftState.ON || shiftState == ShiftState.LOCKED
                                onKeyPress(keycode, isShifted)
                            } else {
                                onType(displayLabel)
                            }
                            onClearModifiers()
                            if (shiftState == ShiftState.ON) shiftState = ShiftState.OFF
                        },
                        interactionSource = row1Interaction,
                        colors = IconButtonDefaults.iconButtonVibrantColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .animateWidth(row1Interaction),
                    ) {
                        Text(
                            text = displayLabel,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        )

        // Row 2
        ButtonGroup(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = {
                if (!isSymbols) Spacer(modifier = Modifier.weight(0.5f)) // Indent for letters
                currentRow2.forEach { char ->
                    val displayLabel =
                        if (shiftState != ShiftState.OFF && !isSymbols) char.uppercase() else char
                    val row2Interaction = remember { MutableInteractionSource() }
                    FilledTonalIconButton(
                        onClick = {
                            performLightHaptic()
                            val keycode = MacKeycodes.getKeyCode(displayLabel.first())
                            if (keycode != null) {
                                val isShifted =
                                    shiftState == ShiftState.ON || shiftState == ShiftState.LOCKED
                                onKeyPress(keycode, isShifted)
                            } else {
                                onType(displayLabel)
                            }
                            onClearModifiers()
                            if (shiftState == ShiftState.ON) shiftState = ShiftState.OFF
                        },
                        interactionSource = row2Interaction,
                        colors = IconButtonDefaults.iconButtonVibrantColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .animateWidth(row2Interaction),
                    ) {
                        Text(
                            text = displayLabel,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                if (!isSymbols) Spacer(modifier = Modifier.weight(0.5f))
            }
        )

        // Row 3 (with Shift/Backspace logic)
        ButtonGroup(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = {
                // Shift Key - Only show if not in symbols mode
                if (!isSymbols) {
                    val shiftInteraction = remember { MutableInteractionSource() }

                    Box(
                        modifier = Modifier
                            .weight(1.5f)
                            .fillMaxHeight()
                            .animateWidth(shiftInteraction)
                            .combinedClickable(
                                onClick = {
                                    performLightHaptic()
                                    shiftState =
                                        if (shiftState == ShiftState.OFF) ShiftState.ON else ShiftState.OFF
                                },
                                onLongClick = {
                                    performHeavyHaptic()
                                    shiftState = ShiftState.LOCKED
                                },
                                interactionSource = shiftInteraction,
                                indication = null
                            )
                            .clip(RoundedCornerShape(24.dp))
                            .background(
                                if (shiftState != ShiftState.OFF) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceTint
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.key_shift),
                            contentDescription = "Shift",
                            modifier = Modifier.size(24.dp),
                            tint = if (shiftState != ShiftState.OFF) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                } else {
                    // Spacing balance for symbols mode
                    Spacer(modifier = Modifier.weight(0.5f))
                }

                currentRow3.forEach { char ->
                    val displayLabel =
                        if (shiftState != ShiftState.OFF && !isSymbols) char.uppercase() else char
                    val row3Interaction = remember { MutableInteractionSource() }
                    FilledTonalIconButton(
                        onClick = {
                            performLightHaptic()
                            val keycode = MacKeycodes.getKeyCode(displayLabel.first())
                            if (keycode != null) {
                                val isShifted =
                                    shiftState == ShiftState.ON || shiftState == ShiftState.LOCKED
                                onKeyPress(keycode, isShifted)
                            } else {
                                onType(displayLabel)
                            }
                            onClearModifiers()
                            if (shiftState == ShiftState.ON) shiftState = ShiftState.OFF
                        },
                        interactionSource = row3Interaction,
                        colors = IconButtonDefaults.iconButtonVibrantColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .animateWidth(row3Interaction),
                    ) {
                        Text(
                            text = displayLabel,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                // Backspace Key
                val backspaceInteraction = remember { MutableInteractionSource() }
                var delAccumulatedDx by remember { mutableStateOf(0f) }
                val delSweepThreshold = 25f

                Box(
                    modifier = Modifier
                        .weight(1.5f)
                        .fillMaxHeight()
                        .animateWidth(backspaceInteraction)
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragStart = { delAccumulatedDx = 0f },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    delAccumulatedDx += dragAmount
                                    // Moving left (negative dx) for delete
                                    if (delAccumulatedDx <= -delSweepThreshold) {
                                        val steps =
                                            (kotlin.math.abs(delAccumulatedDx) / delSweepThreshold).toInt()
                                        repeat(steps) {
                                            performLightHaptic()
                                            performLightHaptic()
                                            onKeyPress(MacKeycodes.BACKSPACE, false)
                                        }
                                        delAccumulatedDx %= delSweepThreshold
                                    }
                                },
                                onDragEnd = { onClearModifiers() }
                            )
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = {
                                    performLightHaptic()
                                    onKeyPress(MacKeycodes.BACKSPACE, false)
                                }
                            )
                        }
                        .clip(RoundedCornerShape(24.dp))
                        .background(MaterialTheme.colorScheme.surfaceTint),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.Backspace,
                        contentDescription = "Backspace",
                        modifier = Modifier.size(24.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        )

        // Row 4 (Sym, Space, Return)
        ButtonGroup(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = {
                // Symbols Toggle
                val symInteraction = remember { MutableInteractionSource() }
                FilledIconButton(
                    onClick = {
                        performLightHaptic()
                        isSymbols = !isSymbols
                    },
                    interactionSource = symInteraction,
                    modifier = Modifier
                        .weight(1.2f)
                        .fillMaxHeight()
                        .animateWidth(symInteraction),
                ) {
                    Text(
                        text = if (isSymbols) "ABC" else "?#/",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }

                // Comma Key
                val commaInteraction = remember { MutableInteractionSource() }
                FilledIconButton(
                    onClick = {
                        performLightHaptic()
                        onType(",")
                        onClearModifiers()
                    },
                    interactionSource = commaInteraction,
                    modifier = Modifier
                        .weight(0.7f)
                        .fillMaxHeight()
                        .animateWidth(commaInteraction),
                ) {
                    Text(
                        text = ",",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }

                // Space
                val spaceInteraction = remember { MutableInteractionSource() }
                var accumulatedDx by remember { mutableStateOf(0f) }
                val sweepThreshold = 25f // pixels per cursor move

                Box(
                    modifier = Modifier
                        .weight(3f)
                        .fillMaxHeight()
                        .animateWidth(spaceInteraction)
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragStart = { accumulatedDx = 0f },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    accumulatedDx += dragAmount
                                    val absDx = kotlin.math.abs(accumulatedDx)
                                    if (absDx >= sweepThreshold) {
                                        val steps = (absDx / sweepThreshold).toInt()
                                        val keycode =
                                            if (accumulatedDx > 0) MacKeycodes.RIGHT else MacKeycodes.LEFT
                                        repeat(steps) {
                                            performLightHaptic()
                                            performLightHaptic()
                                            onKeyPress(keycode, false)
                                        }
                                        accumulatedDx %= sweepThreshold
                                    }
                                },
                                onDragEnd = { onClearModifiers() }
                            )
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = {
                                    performLightHaptic()
                                    performLightHaptic()
                                    onKeyPress(MacKeycodes.SPACE, false)
                                    onClearModifiers()
                                }
                            )
                        }
                        .clip(RoundedCornerShape(24.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center
                ) {
//                    Icon(
//                        Icons.Rounded.Keyboard,
//                        contentDescription = "Keyboard",
//                        modifier = Modifier
//                            .size(24.dp)
//                            .alpha(0.4f),
//                        tint = MaterialTheme.colorScheme.onSurface
//                    )
                }

                // Dot Key
                val dotInteraction = remember { MutableInteractionSource() }
                FilledIconButton(
                    onClick = {
                        performLightHaptic()
                        onType(".")
                        onClearModifiers()
                    },
                    interactionSource = dotInteraction,
                    modifier = Modifier
                        .weight(0.7f)
                        .fillMaxHeight()
                        .animateWidth(dotInteraction),
                ) {
                    Text(
                        text = ".",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }

                // Return
                val returnInteraction = remember { MutableInteractionSource() }
                FilledIconButton(
                    onClick = {
                        performLightHaptic()
                        performLightHaptic()
                        onKeyPress(MacKeycodes.ENTER, false)
                        onClearModifiers()
                    },
                    interactionSource = returnInteraction,
                    modifier = Modifier
                        .weight(1.5f)
                        .fillMaxHeight()
                        .animateWidth(returnInteraction),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardReturn,
                        contentDescription = "Return",
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        )
    }
}


@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NavigationRow(
    onKeyPress: (Int) -> Unit,
    onClearModifiers: () -> Unit = {},
    onToggleKeyboard: () -> Unit
) {
    val view = LocalView.current
    fun performLightHaptic() {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    ButtonGroup(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        content = {
            val navKeys = listOf(
                Triple("LEFT", Icons.AutoMirrored.Filled.KeyboardArrowLeft, MacKeycodes.LEFT),
                Triple("DOWN", Icons.Default.KeyboardArrowDown, MacKeycodes.DOWN),
                Triple("UP", Icons.Default.KeyboardArrowUp, MacKeycodes.UP),
                Triple("RIGHT", Icons.AutoMirrored.Filled.KeyboardArrowRight, MacKeycodes.RIGHT)
            )

            // Keyboard Toggle Button
            val kbInteraction = remember { MutableInteractionSource() }
            FilledTonalIconButton(
                onClick = {
                    performLightHaptic()
                    onToggleKeyboard()
                },
                interactionSource = kbInteraction,
                colors = IconButtonDefaults.iconButtonVibrantColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ),
                modifier = Modifier
                    .weight(0.5f)
                    .fillMaxHeight()
                    .animateWidth(kbInteraction),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Keyboard,
                    contentDescription = "Switch Keyboard",
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }

            navKeys.forEach { (name, icon, keycode) ->
                val interaction = remember { MutableInteractionSource() }
                val isPressed by interaction.collectIsPressedAsState()

                LaunchedEffect(isPressed) {
                    if (isPressed) {
                        performLightHaptic()
                        onKeyPress(keycode)
                        delay(500)
                        while (isPressed) {
                            performLightHaptic()
                            onKeyPress(keycode)
                            delay(100)
                        }
                        onClearModifiers()
                    }
                }

                FilledTonalIconButton(
                    onClick = { /* Handled by LaunchedEffect */ },
                    interactionSource = interaction,
                    colors = IconButtonDefaults.iconButtonVibrantColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .animateWidth(interaction),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = name,
                        modifier = Modifier.size(28.dp),
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

        }
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ModifierRow(
    modifiers: KeyboardModifiers,
    onToggleModifier: (String) -> Unit,
    onKeyPress: (Int) -> Unit
) {
    val view = LocalView.current
    fun performLightHaptic() {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    ButtonGroup(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        content = {
            // Esc key
            val escInteraction = remember { MutableInteractionSource() }
            FilledTonalIconButton(
                onClick = {
                    performLightHaptic()
                    onKeyPress(MacKeycodes.ESCAPE)
                },
                interactionSource = escInteraction,
                colors = IconButtonDefaults.iconButtonVibrantColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ),
                modifier = Modifier
                    .weight(1.2f)
                    .fillMaxHeight()
                    .animateWidth(escInteraction),
            ) {
                Text(
                    "esc",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            val modifierList = listOf(
                Triple("fn", "fn", modifiers.fn),
                Triple("shift", R.drawable.key_shift, modifiers.shift),
                Triple("ctrl", R.drawable.key_control, modifiers.ctrl),
                Triple("option", R.drawable.key_option, modifiers.option),
                Triple("command", R.drawable.key_command, modifiers.command)
            )

            modifierList.forEach { (type, iconOrText, status) ->
                val interaction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .animateWidth(interaction)
                        .clip(RoundedCornerShape(24.dp))
                        .background(
                            if (status.active) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerLow
                        )
                        .combinedClickable(
                            onClick = {
                                performLightHaptic()
                                onToggleModifier(type)
                            },
                            interactionSource = interaction,
                            indication = null
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (iconOrText is Int) {
                            Icon(
                                painter = painterResource(id = iconOrText),
                                contentDescription = type,
                                modifier = Modifier.size(24.dp),
                                tint = if (status.active) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurface
                            )
                        } else {
                            Text(
                                text = iconOrText.toString(),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (status.active) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }
    )
}
