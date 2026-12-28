package com.sameerasw.airsync.presentation.ui.components

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sameerasw.airsync.R
import com.sameerasw.airsync.domain.model.DeviceInfo
import com.sameerasw.airsync.domain.model.UiState
import com.sameerasw.airsync.presentation.ui.components.buttons.ListExpandToggleButton
import com.sameerasw.airsync.presentation.ui.components.cards.ClipboardFeaturesCard
import com.sameerasw.airsync.presentation.ui.components.cards.DefaultTabCard
import com.sameerasw.airsync.presentation.ui.components.cards.DeveloperModeCard
import com.sameerasw.airsync.presentation.ui.components.cards.DeviceInfoCard
import com.sameerasw.airsync.presentation.ui.components.cards.ExpandNetworkingCard
import com.sameerasw.airsync.presentation.ui.components.cards.IconToggleItem
import com.sameerasw.airsync.presentation.ui.components.cards.ManualConnectionCard
import com.sameerasw.airsync.presentation.ui.components.cards.MediaSyncCard
import com.sameerasw.airsync.presentation.ui.components.cards.NotificationSyncCard
import com.sameerasw.airsync.presentation.ui.components.cards.PermissionsCard
import com.sameerasw.airsync.presentation.ui.components.cards.QuickSettingsTilesCard
import com.sameerasw.airsync.presentation.ui.components.cards.ExternalControlCard
import com.sameerasw.airsync.presentation.ui.components.cards.SmartspacerCard
import com.sameerasw.airsync.presentation.ui.components.sheets.AppSelectionSheet
import com.sameerasw.airsync.presentation.viewmodel.AirSyncViewModel
import com.sameerasw.airsync.utils.HapticUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import android.content.Intent
import androidx.core.content.FileProvider
import com.sameerasw.airsync.utils.TimingLog
import com.sameerasw.airsync.data.ble.BleGattServer
import com.sameerasw.airsync.utils.TestSender
import com.sameerasw.airsync.utils.WebSocketUtil

/**
 * SettingsView component that displays all settings cards in a scrollable column.
 * Can be used both when disconnected and when connected.
 *
 * @param modifier Modifier to apply to the settings view
 * @param context Android context for utilities
 * @param innerPaddingBottom Bottom padding for safe areas
 * @param uiState The current UI state containing all settings data
 * @param deviceInfo Device information data
 * @param versionName Application version name
 * @param viewModel ViewModel for handling state updates
 * @param scrollState Scroll state for the column
 * @param scope Coroutine scope for async operations
 * @param onSendMessage Callback to send messages
 * @param onExport Callback for export action
 * @param onImport Callback for import action
 */
@Composable
fun SettingsView(
    modifier: Modifier = Modifier,
    context: Context,
    innerPaddingBottom: androidx.compose.ui.unit.Dp,
    uiState: UiState,
    deviceInfo: DeviceInfo,
    versionName: String?,
    viewModel: AirSyncViewModel,
    activeCategory: String? = null,
    onCategoryChange: (String?) -> Unit = {},
    scrollState: androidx.compose.foundation.ScrollState = rememberScrollState(),
    scope: CoroutineScope = androidx.compose.runtime.rememberCoroutineScope(),
    onSendMessage: (String) -> Unit = {},
    onExport: (String) -> Unit = {},
    onImport: () -> Unit = {},
    onResetOnboarding: () -> Unit = {},
    onShowHelp: () -> Unit = {},
    onToggleDeveloperMode: () -> Unit = {},
    onAvatarLongClickWithPosition: ((Offset) -> Unit)? = null,
    onRippleToggleEnabledWithPosition: ((Offset) -> Unit)? = null
) {
    val timingLogsEnabled by TimingLog.enabledState.collectAsState()
    val testProgress by TestSender.progress.collectAsState()
    val haptics = LocalHapticFeedback.current
    var showAppSelectionSheet by remember { mutableStateOf(false) }
    var showMediaAppSelectionSheet by remember { mutableStateOf(false) }
    var showManualConnection by remember { mutableStateOf(false) }

    val density = androidx.compose.ui.platform.LocalDensity.current
    val minHeaderHeight = 200.dp
    val maxHeaderHeight = 500.dp
    var headerHeight by remember { mutableStateOf(minHeaderHeight) }

    LaunchedEffect(activeCategory) {
        headerHeight = minHeaderHeight
    }

    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                val delta = available.y
                if (delta < 0 && headerHeight > minHeaderHeight) {
                    val oldHeight = headerHeight
                    headerHeight = with(density) {
                        (oldHeight.toPx() + delta).toDp()
                    }.coerceAtLeast(minHeaderHeight)
                    val consumed = oldHeight - headerHeight
                    return Offset(0f, with(density) { -consumed.toPx() })
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                val delta = available.y
                if (delta > 0) {
                    val oldHeight = headerHeight
                    headerHeight = with(density) {
                        (oldHeight.toPx() + delta).toDp()
                    }.coerceAtMost(maxHeaderHeight)

                    if (headerHeight == maxHeaderHeight && oldHeight < maxHeaderHeight) {
                        HapticUtil.performClick(haptics)
                    }

                    val produced = headerHeight - oldHeight
                    return Offset(0f, with(density) { produced.toPx() })
                }
                return Offset.Zero
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(bottom = innerPaddingBottom)
            .nestedScroll(nestedScrollConnection)
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {

        val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val topSpacing = (statusBarHeight - 24.dp).coerceAtLeast(0.dp)

        Spacer(
            modifier = Modifier
                .height(topSpacing)
                .fillMaxWidth()
        )

        if (activeCategory == null) {
            // Top 
            RoundedCardContainer {
                PermissionsCard(missingPermissionsCount = uiState.missingPermissions.size)

                // Help and guides card
                com.sameerasw.airsync.presentation.ui.components.cards.IconToggleItem(
                    iconRes = com.sameerasw.airsync.R.drawable.rounded_info_24,
                    title = androidx.compose.ui.res.stringResource(com.sameerasw.airsync.R.string.label_help_guides),
                    description = androidx.compose.ui.res.stringResource(com.sameerasw.airsync.R.string.subtitle_help_guides),
                    showToggle = false,
                    onClick = {
                        HapticUtil.performClick(haptics)
                        onShowHelp()
                    }
                )

                QuickSettingsTilesCard(
                    isConnectionTileAdded = com.sameerasw.airsync.utils.QuickSettingsUtil.isQSTileAdded(
                        context,
                        com.sameerasw.airsync.service.AirSyncTileService::class.java
                    ),
                    isClipboardTileAdded = com.sameerasw.airsync.utils.QuickSettingsUtil.isQSTileAdded(
                        context,
                        com.sameerasw.airsync.service.ClipboardTileService::class.java
                    )
                )
            }

            // Connection Section
            SettingsCategory(title = "Connection") {
                DeviceInfoCard(
                    deviceName = uiState.deviceNameInput,
                    localIp = deviceInfo.localIp,
                    onDeviceNameChange = { viewModel.updateDeviceName(it) }
                )

                ExpandNetworkingCard(context)
            }

            AnimatedVisibility(
                visible = !uiState.isConnected && !uiState.isAppPaused,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ListExpandToggleButton(
                        isExpanded = showManualConnection,
                        onToggle = { showManualConnection = !showManualConnection },
                        title = R.string.action_manual_connection,
                    )

                    AnimatedVisibility(
                        visible = showManualConnection,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        RoundedCardContainer {
                            ManualConnectionCard(
                                isConnected = uiState.isConnected,
                                lastConnected = uiState.lastConnectedDevice != null,
                                uiState = uiState,
                                onIpChange = { viewModel.updateIpAddress(it) },
                                onPortChange = { viewModel.updatePort(it) },
                                onPcNameChange = { viewModel.updateManualPcName(it) },
                                onIsPlusChange = { viewModel.updateManualIsPlus(it) },
                                onSymmetricKeyChange = {
                                    viewModel.updateSymmetricKey(it)
                                },
                                onConnect = { viewModel.prepareForManualConnection() }
                            )
                        }
                    }
                }
            }

            // Settings Categories Section
            SettingsCategory(title = "Settings") {
                IconToggleItem(
                    title = "App",
                    description = "Tab defaults, theme, and more",
                    iconRes = R.drawable.rounded_devices_24,
                    showToggle = false,
                    onClick = {
                        HapticUtil.performClick(haptics)
                        onCategoryChange("App")
                    }
                )

                IconToggleItem(
                    title = "Live updates",
                    description = "Status notification at a glance",
                    iconRes = R.drawable.rounded_tips_and_updates_24,
                    showToggle = false,
                    onClick = {
                        HapticUtil.performClick(haptics)
                        onCategoryChange("Live updates")
                    }
                )

                IconToggleItem(
                    title = "Notifications",
                    description = "Notifications and per-app settings",
                    iconRes = R.drawable.rounded_notifications_active_24,
                    showToggle = false,
                    onClick = {
                        HapticUtil.performClick(haptics)
                        onCategoryChange("Notifications")
                    }
                )

                IconToggleItem(
                    title = "Clipboard",
                    description = "Clipboard and link settings",
                    iconRes = R.drawable.ic_clipboard_24,
                    showToggle = false,
                    onClick = {
                        HapticUtil.performClick(haptics)
                        onCategoryChange("Clipboard")
                    }
                )

                IconToggleItem(
                    title = "Media and Files",
                    description = "Media controls, Quick Share, and more",
                    iconRes = R.drawable.rounded_folder_managed_24,
                    showToggle = false,
                    onClick = {
                        HapticUtil.performClick(haptics)
                        onCategoryChange("Media and Files")
                    }
                )

                IconToggleItem(
                    title = "Integrations",
                    description = "Connect with external apps",
                    iconRes = R.drawable.rounded_extension_24,
                    showToggle = false,
                    onClick = {
                        HapticUtil.performClick(haptics)
                        onCategoryChange("Integrations")
                    }
                )

                IconToggleItem(
                    title = "Widget",
                    description = "Home screen widget customization",
                    iconRes = R.drawable.rounded_web_24,
                    showToggle = false,
                    onClick = {
                        HapticUtil.performClick(haptics)
                        onCategoryChange("Widget")
                    }
                )
            }

            AboutSection(
                onAvatarLongClick = onToggleDeveloperMode,
                onAvatarLongClickWithPosition = onAvatarLongClickWithPosition
            )

            // Advanced / Developer Section
            AnimatedVisibility(
                visible = uiState.isDeveloperModeVisible,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                SettingsCategory(title = "Advanced") {
                    DeveloperModeCard(
                        isDeveloperMode = uiState.isDeveloperMode,
                        onToggleDeveloperMode = { viewModel.setDeveloperMode(it) },
                        isLoading = uiState.isLoading,
                        onSendDeviceInfo = {
                            val adbPorts = try {
                                val discoveredServices =
                                    com.sameerasw.airsync.AdbDiscoveryHolder.getDiscoveredServices()
                                discoveredServices.map { it.port.toString() }
                            } catch (_: Exception) {
                                emptyList()
                            }
                            val deviceId =
                                com.sameerasw.airsync.utils.DeviceInfoUtil.getDeviceId(context)
                            val message = com.sameerasw.airsync.utils.JsonUtil.createDeviceInfoJson(
                                deviceId,
                                deviceInfo.name,
                                deviceInfo.localIp,
                                uiState.port.toIntOrNull() ?: 6996,
                                versionName ?: "3.0.0",
                                adbPorts,
                                isLocked = com.sameerasw.airsync.utils.LockStateMonitor.stateForSync(context)
                            )
                            onSendMessage(message)
                        },
                        onSendNotification = {
                            val testNotification =
                                com.sameerasw.airsync.utils.TestNotificationUtil.generateRandomNotification()

                            // Store ID for mock dismissal support
                            com.sameerasw.airsync.utils.NotificationDismissalUtil.storeTestNotificationId(
                                testNotification.id
                            )

                            val message =
                                com.sameerasw.airsync.utils.JsonUtil.createNotificationJson(
                                    testNotification.id,
                                    testNotification.title,
                                    testNotification.body,
                                    testNotification.appName,
                                    testNotification.packageName,
                                    testNotification.priority,
                                    testNotification.actions
                                )
                            onSendMessage(message)
                        },
                        onSendDeviceStatus = {
                            val message =
                                com.sameerasw.airsync.utils.DeviceInfoUtil.generateDeviceStatusJson(
                                    context
                                )
                            onSendMessage(message)
                        },
                        onExportData = {
                            viewModel.setLoading(true)
                            scope.launch(Dispatchers.IO) {
                                val json = viewModel.exportAllDataToJson(context)
                                if (json == null) {
                                    scope.launch(Dispatchers.Main) {
                                        Toast.makeText(
                                            context,
                                            "Export failed",
                                            Toast.LENGTH_LONG
                                        ).show()
                                        viewModel.setLoading(false)
                                    }
                                } else {
                                    scope.launch(Dispatchers.Main) {
                                        onExport(json)
                                    }
                                }
                            }
                        },
                        onImportData = {
                            onImport()
                        },
                        onResetOnboarding = {
                            onResetOnboarding()
                        },
                        isIconSyncLoading = uiState.isIconSyncLoading,
                        iconSyncMessage = uiState.iconSyncMessage,
                        onManualSyncIcons = {
                            viewModel.manualSyncAppIcons(context)
                        },
                        onClearIconSyncMessage = {
                            viewModel.clearIconSyncMessage()
                        },
                        isConnected = uiState.isConnected,
                        onRestartBleServer = {
                            com.sameerasw.airsync.AirSyncApp.getBleConnectionManager()?.restartServer()
                            Toast.makeText(context, "BLE GATT Server restarted", Toast.LENGTH_SHORT).show()
                        },
                        timingLogsEnabled = timingLogsEnabled,
                        onToggleTimingLogs = { enabled ->
                            if (enabled) {
                                TimingLog.start(context)
                            } else {
                                TestSender.stop()
                                TimingLog.stop()
                            }
                        },
                        testProgress = testProgress,
                        transportLabel = stringResource(
                            when {
                                WebSocketUtil.isWifiConnected() -> R.string.timing_test_transport_wifi
                                BleGattServer.isAnyAuthenticated() -> R.string.timing_test_transport_ble
                                else -> R.string.timing_test_transport_none
                            }
                        ),
                        onStartTest = { plan ->
                            if (!TestSender.start(context, plan)) {
                                Toast.makeText(context, context.getString(R.string.timing_test_failed), Toast.LENGTH_SHORT).show()
                            }
                        },
                        onStopTest = { TestSender.stop() },
                        onShareTimingLogs = { shareTimingLogs(context) },
                        onClearTimingLogs = {
                            TimingLog.clear(context)
                            Toast.makeText(context, context.getString(R.string.timing_logs_cleared), Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
        } else {
            // Sub-Settings category view
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // Category header animation
                Box(
                    modifier = Modifier.fillMaxWidth().height(headerHeight),
                    contentAlignment = Alignment.Center
                ) {
                    when (activeCategory) {
                        "Notifications" -> NotifyAnimation(
                            isPlus = uiState.isConnected && (uiState.lastConnectedDevice?.isPlus == true),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(headerHeight)
                        )
                        "Clipboard" -> ClipAnimation(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(headerHeight)
                        )
                        "Media and Files" -> FileAnimation(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(headerHeight)
                        )
                        else -> AirSyncLoadingAnimation(
                            isPlus = uiState.isConnected && (uiState.lastConnectedDevice?.isPlus == true),
                            modifier = Modifier.size(headerHeight)
                        )
                    }
                }

                Text(
                    text = activeCategory,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )

                RoundedCardContainer {
                    when (activeCategory) {
                        "App" -> {
                            DefaultTabCard(
                                currentDefaultTab = uiState.defaultTab,
                                onDefaultTabChange = { tab -> viewModel.setDefaultTab(tab) }
                            )

                            IconToggleItem(
                                title = stringResource(R.string.label_use_blur),
                                description = when {
                                    com.sameerasw.airsync.utils.DeviceInfoUtil.isBlurProblematicDevice() ->
                                        stringResource(R.string.subtitle_blur_disabled_samsung)

                                    uiState.isPowerSaveMode && uiState.isBlurSettingEnabled ->
                                        stringResource(R.string.subtitle_blur_disabled_power_save)

                                    else -> stringResource(R.string.subtitle_use_blur)
                                },
                                iconRes = R.drawable.rounded_blur_on_24,
                                isChecked = uiState.isBlurSettingEnabled,
                                onCheckedChange = { enabled: Boolean ->
                                    viewModel.setUseBlurEnabled(enabled, context)
                                },
                                enabled = !com.sameerasw.airsync.utils.DeviceInfoUtil.isBlurProblematicDevice()
                            )

                            IconToggleItem(
                                title = stringResource(R.string.label_ripple_animation),
                                iconRes = R.drawable.rounded_blur_linear_24,
                                isChecked = uiState.isRippleSettingEnabled,
                                onCheckedChange = { enabled: Boolean ->
                                    viewModel.setUseRippleEnabled(enabled)
                                },
                                onCheckedChangeWithPosition = { isChecked, pos ->
                                    if (isChecked) {
                                        onRippleToggleEnabledWithPosition?.invoke(pos)
                                    }
                                }
                            )

                            IconToggleItem(
                                title = stringResource(R.string.label_pitch_black_theme),
                                iconRes = R.drawable.rounded_dark_mode_24,
                                isChecked = uiState.isPitchBlackThemeEnabled,
                                onCheckedChange = { enabled: Boolean ->
                                    viewModel.setPitchBlackThemeEnabled(enabled)
                                }
                            )

                            IconToggleItem(
                                title = stringResource(R.string.label_notify_on_crash),
                                description = stringResource(R.string.subtitle_notify_on_crash),
                                iconRes = R.drawable.rounded_bug_report_24,
                                isChecked = uiState.isNotifyOnCrashEnabled,
                                onCheckedChange = { enabled: Boolean ->
                                    viewModel.setNotifyOnCrashEnabled(enabled)
                                }
                            )

                            IconToggleItem(
                                title = stringResource(R.string.label_hide_notification_when_disconnected),
                                description = stringResource(R.string.subtitle_hide_notification_when_disconnected),
                                iconRes = R.drawable.rounded_notifications_active_24,
                                descriptionColor = MaterialTheme.colorScheme.error,
                                isChecked = uiState.isHideNotificationWhenDisconnectedEnabled,
                                onCheckedChange = { enabled: Boolean ->
                                    viewModel.setHideNotificationWhenDisconnected(enabled)
                                }
                            )
                        }
                        "Live updates" -> {
                            IconToggleItem(
                                title = stringResource(R.string.label_live_updates),
                                description = stringResource(R.string.subtitle_live_updates),
                                iconRes = R.drawable.rounded_tips_and_updates_24,
                                isChecked = uiState.isLiveUpdatesEnabled,
                                onCheckedChange = { enabled: Boolean ->
                                    viewModel.setLiveUpdatesEnabled(enabled)
                                }
                            )

                            IconToggleItem(
                                title = stringResource(R.string.label_live_updates_show_text),
                                iconRes = R.drawable.outline_battery_full_24,
                                isChecked = uiState.isLiveUpdatesShowTextEnabled,
                                onCheckedChange = { enabled: Boolean ->
                                    viewModel.setLiveUpdatesShowText(enabled)
                                },
                                enabled = uiState.isLiveUpdatesEnabled
                            )
                        }
                        "Notifications" -> {
                            NotificationSyncCard(
                                isNotificationEnabled = uiState.isNotificationEnabled,
                                isNotificationSyncEnabled = uiState.isNotificationSyncEnabled,
                                onToggleSync = { enabled ->
                                    viewModel.setNotificationSyncEnabled(enabled)
                                },
                                onGrantPermissions = { viewModel.setPermissionDialogVisible(true) }
                            )

                            if (uiState.isNotificationSyncEnabled && uiState.isNotificationEnabled) {
                                IconToggleItem(
                                    title = stringResource(R.string.action_select_apps),
                                    description = stringResource(R.string.subtitle_to_be_notified),
                                    iconRes = R.drawable.rounded_notification_settings_24,
                                    showToggle = false,
                                    onClick = {
                                        HapticUtil.performClick(haptics)
                                        viewModel.loadNotificationApps(context)
                                        showAppSelectionSheet = true
                                    }
                                )

                                IconToggleItem(
                                    title = stringResource(R.string.label_sync_existing_notifications),
                                    iconRes = R.drawable.rounded_sync_desktop_24,
                                    isChecked = uiState.isSyncExistingNotificationsEnabled,
                                    onCheckedChange = { enabled: Boolean ->
                                        viewModel.setSyncExistingNotifications(enabled)
                                    }
                                )
                            }
                        }
                        "Clipboard" -> {
                            ClipboardFeaturesCard(
                                isClipboardSyncEnabled = uiState.isClipboardSyncEnabled,
                                onToggleClipboardSync = { enabled: Boolean ->
                                    viewModel.setClipboardSyncEnabled(enabled)
                                },
                                isContinueBrowsingEnabled = uiState.isContinueBrowsingEnabled,
                                onToggleContinueBrowsing = { enabled: Boolean ->
                                    viewModel.setContinueBrowsingEnabled(enabled)
                                },
                                isContinueBrowsingToggleEnabled = true,
                                continueBrowsingSubtitle = "Prompt to open shared links in browser",
                                isKeepPreviousLinkEnabled = uiState.isKeepPreviousLinkEnabled,
                                onToggleKeepPreviousLink = { enabled: Boolean ->
                                    viewModel.setKeepPreviousLinkEnabled(enabled)
                                }
                            )
                        }
                        "Media and Files" -> {
                            MediaSyncCard(
                                isSendNowPlayingEnabled = uiState.isSendNowPlayingEnabled,
                                onToggleSendNowPlaying = { enabled ->
                                    viewModel.setSendNowPlayingEnabled(enabled)
                                },
                                isMacMediaControlsEnabled = uiState.isMacMediaControlsEnabled,
                                onToggleMacMediaControls = { enabled ->
                                    viewModel.setMacMediaControlsEnabled(enabled)
                                },
                                onOpenExcludedApps = {
                                    HapticUtil.performClick(haptics)
                                    viewModel.loadMediaApps(context)
                                    showMediaAppSelectionSheet = true
                                }
                            )

                            IconToggleItem(
                                title = "Quick Share",
                                description = "Allow receiving files from nearby devices",
                                iconRes = R.drawable.quick_share,
                                isChecked = uiState.isQuickShareEnabled,
                                onCheckedChange = { enabled: Boolean ->
                                    viewModel.setQuickShareEnabled(context, enabled)
                                }
                            )

                            IconToggleItem(
                                title = stringResource(R.string.label_file_access),
                                description = stringResource(R.string.subtitle_file_access),
                                iconRes = R.drawable.rounded_folder_managed_24,
                                isChecked = uiState.isFileAccessEnabled,
                                onCheckedChange = { enabled: Boolean ->
                                    viewModel.setFileAccessEnabled(context, enabled)
                                }
                            )
                        }
                        "Integrations" -> {
                            SmartspacerCard(
                                isSmartspacerShowWhenDisconnected = uiState.isSmartspacerShowWhenDisconnected,
                                onToggleSmartspacerShowWhenDisconnected = { enabled: Boolean ->
                                    viewModel.setSmartspacerShowWhenDisconnected(enabled)
                                }
                            )

                            ExternalControlCard()

                            val isEssentialsInstalled = try {
                                context.packageManager.getPackageInfo("com.sameerasw.essentials", 0)
                                true
                            } catch (e: Exception) {
                                false
                            }

                            if (isEssentialsInstalled) {
                                IconToggleItem(
                                    title = stringResource(R.string.connect_to_essentials),
                                    description = stringResource(R.string.connect_to_essentials_summary),
                                    iconRes = R.drawable.essentials_icon,
                                    isChecked = uiState.isEssentialsConnectionEnabled,
                                    onCheckedChange = { enabled: Boolean ->
                                        viewModel.setEssentialsConnectionEnabled(enabled)
                                    }
                                )
                            } else {
                                ListItem(
                                    colors = ListItemDefaults.colors(
                                        containerColor = androidx.compose.ui.graphics.Color.Transparent
                                    ),
                                    headlineContent = { Text(stringResource(R.string.download_essentials)) },
                                    supportingContent = {
                                        Text(stringResource(R.string.download_essentials_summary))
                                    },
                                    trailingContent = {
                                        Button(
                                            onClick = {
                                                HapticUtil.performClick(haptics)
                                                val intent = android.content.Intent(
                                                    android.content.Intent.ACTION_VIEW,
                                                    android.net.Uri.parse("https://github.com/sameerasw/essentials/releases/latest")
                                                )
                                                intent.flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                                context.startActivity(intent)
                                            }
                                        ) {
                                            Text("Download")
                                        }
                                    }
                                )
                            }
                        }
                        "Widget" -> {
                            com.sameerasw.airsync.presentation.ui.components.sliders.ConfigSliderItem(
                                title = "Widget Transparency",
                                value = uiState.widgetTransparency,
                                onValueChange = { viewModel.setWidgetTransparency(it) }
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(220.dp))
    }

    if (showAppSelectionSheet) {
        val apps by viewModel.notificationApps.collectAsState()
        AppSelectionSheet(
            onDismissRequest = { showAppSelectionSheet = false },
            apps = apps,
            onAppToggle = { pkg, enabled ->
                viewModel.toggleNotificationApp(context, pkg, enabled)
            },
            onSaveAll = { updatedList ->
                viewModel.saveAllNotificationApps(context, updatedList)
            },
            isLoading = apps.isEmpty()
        )
    }

    if (showMediaAppSelectionSheet) {
        val mediaApps by viewModel.mediaApps.collectAsState()
        AppSelectionSheet(
            onDismissRequest = { showMediaAppSelectionSheet = false },
            apps = mediaApps,
            onAppToggle = { pkg, isExcluded ->
                viewModel.toggleExcludedMediaPackage(pkg, isExcluded)
            },
            onSaveAll = { updatedList ->
                viewModel.saveAllMediaApps(updatedList)
            },
            isLoading = mediaApps.isEmpty()
        )
    }
}

@Composable
fun SettingsCategoryTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 8.dp)
    )
}

@Composable
fun SettingsCategory(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsCategoryTitle(title)
        RoundedCardContainer {
            content()
        }
    }
}

private fun shareTimingLogs(context: Context) {
    val files = TimingLog.files(context)
    if (files.isEmpty()) {
        Toast.makeText(context, context.getString(R.string.timing_logs_none), Toast.LENGTH_SHORT).show()
        return
    }
    val uris = ArrayList(files.map { FileProvider.getUriForFile(context, "${context.packageName}.clipfiles", it) })
    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = "text/csv"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.timing_logs_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
