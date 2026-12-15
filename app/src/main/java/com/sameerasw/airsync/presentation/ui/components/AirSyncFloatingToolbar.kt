package com.sameerasw.airsync.presentation.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.FloatingToolbarScrollBehavior
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sameerasw.airsync.presentation.ui.models.AirSyncTab

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AirSyncFloatingToolbar(
    modifier: Modifier = Modifier,
    currentPage: Int,
    tabs: List<AirSyncTab>,
    onTabSelected: (Int) -> Unit,
    scrollBehavior: FloatingToolbarScrollBehavior? = null,
    floatingActionButton: (@Composable () -> Unit)? = null
) {
    // Persistent visibility
    var expanded by remember { mutableStateOf(true) }
    val configuration = LocalConfiguration.current
    val fontScale = LocalDensity.current.fontScale
    val screenWidth = configuration.screenWidthDp

    // Hide label if font scale is large or screen width is too small
    val isLargeFont = fontScale > 1.25f
    val isCompactScreen = screenWidth < 400

    val shouldHideLabel = isLargeFont || (isCompactScreen && tabs.size > 3)

    val toolbarContent: @Composable RowScope.() -> Unit = {
        ToolbarTabs(
            tabs = tabs,
            currentPage = currentPage,
            expanded = expanded,
            shouldHideLabel = shouldHideLabel,
            onTabSelected = onTabSelected
        )
    }

    if (floatingActionButton != null) {
        HorizontalFloatingToolbar(
            expanded = expanded,
            floatingActionButton = floatingActionButton,
            scrollBehavior = scrollBehavior,
            colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(
                toolbarContentColor = MaterialTheme.colorScheme.onSurface,
                toolbarContainerColor = MaterialTheme.colorScheme.primary,
            ),
            content = toolbarContent
        )
    } else {
        HorizontalFloatingToolbar(
            expanded = expanded,
            scrollBehavior = scrollBehavior,
            colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(
                toolbarContentColor = MaterialTheme.colorScheme.onSurface,
                toolbarContainerColor = MaterialTheme.colorScheme.primary,
            ),
            content = toolbarContent
        )
    }
}

@Composable
private fun RowScope.ToolbarTabs(
    tabs: List<AirSyncTab>,
    currentPage: Int,
    expanded: Boolean,
    shouldHideLabel: Boolean,
    onTabSelected: (Int) -> Unit
) {
        // FIXED ORDER LOOP to prevent shifting
        tabs.forEachIndexed { index, tab ->
            val isSelected = currentPage == index

            // Animate width for spacing
            val itemWidth by animateDpAsState(
                targetValue = if (expanded || isSelected) 48.dp else 0.dp,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow
                ),
                label = "item_width_$index"
            )

            // Animate label width for active tab
            val labelWidth by animateDpAsState(
                targetValue = if (isSelected && !shouldHideLabel) 80.dp else 0.dp,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow
                ),
                label = "label_width_$index"
            )

            // Animate spacer width
            val spacerWidth by animateDpAsState(
                targetValue = if (index < tabs.size - 1) 8.dp else 0.dp,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow
                ),
                label = "spacer_width_$index"
            )

            // Always render the button, but animate its visibility
            if (itemWidth > 0.dp || isSelected) {
                IconButton(
                    onClick = {
                        onTabSelected(index)
                    },
                    modifier = Modifier
                        .width(itemWidth + labelWidth)
                        .height(48.dp),
                    colors = if (isSelected) {
                        IconButtonDefaults.filledIconButtonColors(
                            contentColor = MaterialTheme.colorScheme.primary,
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    } else {
                        IconButtonDefaults.iconButtonColors(
                            contentColor = MaterialTheme.colorScheme.background,
                            containerColor = MaterialTheme.colorScheme.primary
                        )
                    }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    ) {
                        Box {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = stringResource(id = tab.title),
                                tint = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.background
                                },
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        if (isSelected && !shouldHideLabel) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(id = tab.title),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                // Animated spacing between buttons
                if (index < tabs.size - 1) {
                    Spacer(modifier = Modifier.width(spacerWidth))
                }
            }
        }
}
