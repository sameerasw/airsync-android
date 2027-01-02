package com.sameerasw.airsync.utils

import FileBrowserUtil
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import com.sameerasw.airsync.BuildConfig
import com.sameerasw.airsync.data.local.DataStoreManager
import com.sameerasw.airsync.data.repository.AirSyncRepositoryImpl
import com.sameerasw.airsync.service.MediaNotificationListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Central handler for all incoming WebSocket messages from the Mac server.
 * Dispatches messages to specific handler methods based on the 'type' field.
 */
object WebSocketMessageHandler {
    private const val TAG = "WebSocketMessageHandler"

    // Track if we're currently receiving playing media from Mac to prevent feedback loop
    private var isReceivingPlayingMedia = false

    // Callback for clipboard entry history tracking
    private var onClipboardEntryReceived: ((text: String) -> Unit)? = null

    fun setOnClipboardEntryCallback(callback: ((text: String) -> Unit)?) {
        onClipboardEntryReceived = callback
        Log.d(
            TAG,
            "Clipboard entry callback ${if (callback != null) "registered" else "unregistered"}"
        )
    }

    // Callback for volume updates (0-100)
    private var onMacVolumeReceived: ((Int) -> Unit)? = null

    fun setOnMacVolumeCallback(callback: ((Int) -> Unit)?) {
        onMacVolumeReceived = callback
    }

    // Callback for modifier status updates
    private var onModifierStatusReceived: ((JSONObject) -> Unit)? = null

    fun setOnModifierStatusCallback(callback: ((JSONObject) -> Unit)?) {
        onModifierStatusReceived = callback
    }

    /**
     * Handle incoming WebSocket messages from Mac.
     * Parses the JSON payload and routes to the appropriate private handler method.
     *
     * @param context Application context for performing actions.
     * @param message Raw JSON message string.
     */
    fun handleIncomingMessage(context: Context, json: String) {
        try {
            val jsonObject = JSONObject(json)
            val type = jsonObject.optString("type")
            val data = jsonObject.optJSONObject("data") ?: JSONObject()
            if (data.optBoolean("sensitive", false)) {
                Log.d(TAG, "Received sensitive WebSocket message, type: $type")
            } else {
                Log.d(TAG, "Received WebSocket message: $json")
            }
            Log.d(TAG, "Processing message type: $type")

            if (type != "ping") {
                Log.d(TAG, "Handling message type: $type")
            }

            when (type) {
                "clipboardUpdate" -> handleClipboardUpdate(context, data)
                "volumeControl" -> handleVolumeControl(context, data)
                "mediaControl" -> handleMediaControl(context, data)
                "dismissNotification" -> handleNotificationDismissal(data)
                "notificationAction" -> handleNotificationAction(data)
                "disconnectRequest" -> handleDisconnectRequest(context)
                "toggleAppNotif" -> handleToggleAppNotification(context, data)
                "toggleNowPlaying" -> handleToggleNowPlaying(context, data)
                "macVolume" -> handleMacVolume(data)
                "modifierStatus" -> handleModifierStatus(data)
                "ping" -> handlePing(data)
                "status" -> handleMacDeviceStatus(context, data)
                "lockStatus" -> MacDeviceStatusManager.setMacLocked(data.optBoolean("isLocked"))
                "macInfo" -> handleMacInfo(context, data)
                "refreshAdbPorts" -> handleRefreshAdbPorts(context)
                "browseLs" -> handleBrowseLs(context, data)
                "startQuickShare" -> handleStartQuickShare(context)
                "callControl" -> handleCallControl(context, data)
                else -> {
                    Log.w(TAG, "Unknown message type: $type")
                }
            }
        } catch (e: Exception) {
            // Parse errors quote the payload, which may be a sensitive clip
            val detail = if (json.contains("\"sensitive\"")) e.javaClass.simpleName else e.message
            Log.e(TAG, "Error handling incoming message: $detail")
        }
    }

    // MARK: - Clipboard & Control Handlers

    /**
     * Updates the system clipboard with text from the Mac.
     * Uses `ClipboardSyncManager` to avoid feedback loops by tracking origin.
     */
    private fun handleClipboardUpdate(context: Context, data: JSONObject?) {
        try {
            if (data == null) {
                Log.e(TAG, "Clipboard update data is null")
                return
            }

            val text = data.optString("text")
            if (!text.isNullOrEmpty()) {
                val sensitive = data.optBoolean("sensitive", false)
                if (!sensitive) {
                    Log.d(TAG, "Clipboard update received from desktop: ${text.take(50)}...")
                }

                // Notify ViewModel/UI to add entry to clipboard history (never for sensitive text)
                if (!sensitive) onClipboardEntryReceived?.invoke(text)

                // Update system clipboard
                ClipboardSyncManager.handleClipboardUpdate(context, text, sensitive)
                if (!sensitive) {
                    Log.d(TAG, "Clipboard updated from desktop: ${text.take(50)}...")
                }
            } else {
                Log.w(TAG, "Clipboard update received but text is empty")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling clipboard update: ${e.message}")
        }
    }

    /**
     * Handles volume control commands (set, increase, decrease, mute).
     * Sends a response back to the Mac indicating success or failure.
     */
    private fun handleVolumeControl(context: Context, data: JSONObject?) {
        try {
            if (data == null) {
                Log.e(TAG, "Volume control data is null")
                sendVolumeControlResponse("setVolume", false, "No data provided")
                return
            }

            when (val action = data.optString("action")) {
                "setVolume" -> {
                    val volume = data.optInt("volume", -1)
                    if (volume in 0..100) {
                        val success = VolumeControlUtil.setVolume(context, volume)
                        sendVolumeControlResponse(
                            action,
                            success,
                            if (success) "Volume set to $volume%" else "Failed to set volume"
                        )

                        // Send updated device status after volume change
                        if (success) {
                            SyncManager.onVolumeChanged(context)
                        }
                    } else {
                        sendVolumeControlResponse(action, false, "Invalid volume value: $volume")
                    }
                }

                "increaseVolume" -> {
                    val increment = data.optInt("increment", 10)
                    val success = VolumeControlUtil.increaseVolume(context, increment)
                    sendVolumeControlResponse(
                        action,
                        success,
                        if (success) "Volume increased by $increment%" else "Failed to increase volume"
                    )

                    if (success) {
                        SyncManager.onVolumeChanged(context)
                    }
                }

                "decreaseVolume" -> {
                    val decrement = data.optInt("decrement", 10)
                    val success = VolumeControlUtil.decreaseVolume(context, decrement)
                    sendVolumeControlResponse(
                        action,
                        success,
                        if (success) "Volume decreased by $decrement%" else "Failed to decrease volume"
                    )

                    if (success) {
                        SyncManager.onVolumeChanged(context)
                    }
                }

                "toggleMute" -> {
                    val success = VolumeControlUtil.toggleMute(context)
                    sendVolumeControlResponse(
                        action,
                        success,
                        if (success) "Mute toggled" else "Failed to toggle mute"
                    )

                    if (success) {
                        SyncManager.onVolumeChanged(context)
                    }
                }

                else -> {
                    Log.w(TAG, "Unknown volume control action: $action")
                    sendVolumeControlResponse(action, false, "Unknown action")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling volume control: ${e.message}")
            sendVolumeControlResponse("unknown", false, "Error: ${e.message}")
        }
    }

    /**
     * Handles media control commands (play/pause, seek, next, previous, like).
     * Sends a response back to Mac and updates local media state after a short delay.
     */
    private fun handleMediaControl(context: Context, data: JSONObject?) {
        try {
            if (data == null) {
                Log.e(TAG, "Media control data is null")
                sendMediaControlResponse("unknown", false, "No data provided")
                return
            }

            val action = data.optString("action")
            var success = false
            var message: String

            when (action) {
                "playPause" -> {
                    success = MediaControlUtil.playPause(context)
                    message = if (success) "Play/pause toggled" else "Failed to toggle play/pause"
                }

                "play" -> {
                    // Explicit play/pause: a toggle turned the Mac's automatic pause (e.g. AirPods
                    // put back in their case) into "start the music"
                    success = MediaControlUtil.play(context)
                    message = if (success) "Playback started" else "Failed to start playback"
                }

                "pause" -> {
                    success = MediaControlUtil.pause(context)
                    message = if (success) "Playback paused" else "Failed to pause playback"
                }

                "seekTo" -> {
                    val positionMs = data.optLong("positionMs", -1L)
                    success = positionMs >= 0L && MediaControlUtil.seekTo(context, positionMs)
                    message =
                        if (success) "Seeked to ${positionMs}ms" else "Failed to seek playback"
                }

                "next" -> {
                    // Suppress automatic media updates before executing skip command
                    SyncManager.suppressMediaUpdatesForSkip()
                    success = MediaControlUtil.skipNext(context)
                    message =
                        if (success) "Skipped to next track" else "Failed to skip to next track"
                }

                "previous" -> {
                    // Suppress automatic media updates before executing skip command
                    SyncManager.suppressMediaUpdatesForSkip()
                    success = MediaControlUtil.skipPrevious(context)
                    message =
                        if (success) "Skipped to previous track" else "Failed to skip to previous track"
                }

                "stop" -> {
                    success = MediaControlUtil.stop(context)
                    message = if (success) "Playback stopped" else "Failed to stop playback"
                }
                // New: toggle like controls
                "toggleLike" -> {
                    success = MediaControlUtil.toggleLike(context)
                    message = if (success) "Like toggled" else "Failed to toggle like"
                }

                "like" -> {
                    success = MediaControlUtil.like(context)
                    message = if (success) "Liked" else "Failed to like"
                }

                "unlike" -> {
                    success = MediaControlUtil.unlike(context)
                    message = if (success) "Unliked" else "Failed to unlike"
                }

                else -> {
                    Log.w(TAG, "Unknown media control action: $action")
                    message = "Unknown action: $action"
                }
            }

            sendMediaControlResponse(action, success, message)

            // Send updated media state after successful control
            if (success) {
                // For track skip actions (next/previous), add a delay to allow media player to update
                CoroutineScope(Dispatchers.IO).launch {
                    val delayMs = when (action) {
                        "seekTo" -> 650L
                        "next", "previous" -> 1200L
                        else -> 400L // smaller delay for like/others
                    }
                    delay(delayMs)
                    SyncManager.onMediaStateChanged(context)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling media control: ${e.message}")
            sendMediaControlResponse("unknown", false, "Error: ${e.message}")
        }
    }

    /**
     * Handles call control actions (accept, end, decline) from the Mac.
     */
    private fun handleCallControl(context: Context, data: JSONObject?) {
        try {
            if (data == null) {
                Log.e(TAG, "Call control data is null")
                return
            }

            val action = data.optString("action")
            Log.d(TAG, "Handling call control action: $action")
            when (action) {
                "accept" -> CallControlUtil.acceptCall(context)
                "end", "decline" -> CallControlUtil.endCall(context)
                else -> Log.w(TAG, "Unknown call control action: $action")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling call control command: ${e.message}")
        }
    }

    /**
     * Attempts to dismiss a notification on the Android device by ID.
     */
    private fun handleNotificationDismissal(data: JSONObject?) {
        try {
            if (data == null) {
                Log.e(TAG, "Notification dismissal data is null")
                sendNotificationDismissalResponse("unknown", false, "No data provided")
                return
            }

            val notificationId = data.optString("id")
            if (notificationId.isEmpty()) {
                sendNotificationDismissalResponse(
                    notificationId,
                    false,
                    "No notification ID provided"
                )
                return
            }

            val success = NotificationDismissalUtil.dismissNotification(notificationId)
            val message =
                if (success) "Notification dismissed" else "Failed to dismiss notification or not found"

            sendNotificationDismissalResponse(notificationId, success, message)
        } catch (e: Exception) {
            Log.e(TAG, "Error handling notification dismissal: ${e.message}")
            sendNotificationDismissalResponse("unknown", false, "Error: ${e.message}")
        }
    }

    /**
     * Executes an action on a notification (e.g., Reply, Archive).
     * Supports both action buttons and direct replies.
     */
    private fun handleNotificationAction(data: JSONObject?) {
        try {
            if (data == null) {
                Log.e(TAG, "Notification action data is null")
                sendNotificationActionResponse("unknown", "", false, "No data provided")
                return
            }

            val notificationId = data.optString("id")
            if (notificationId.isEmpty()) {
                sendNotificationActionResponse(
                    notificationId,
                    "",
                    false,
                    "No notification ID provided"
                )
                return
            }

            // We accept either "name" or legacy "action" for action name
            val actionName = data.optString("name", data.optString("action", "")).ifEmpty { "" }
            // Absent "text" must stay null: an empty string would be taken as an
            // inline reply and plain action buttons would never be invoked.
            val replyText = data.optString("text").takeIf { it.isNotEmpty() }

            if (actionName.isEmpty()) {
                sendNotificationActionResponse(
                    notificationId,
                    actionName,
                    false,
                    "No action name provided"
                )
                return
            }

            val success = NotificationDismissalUtil.performNotificationAction(
                notificationId,
                actionName,
                replyText
            )
            val message = if (success) {
                if (!replyText.isNullOrEmpty()) "Reply sent" else "Action invoked"
            } else {
                "Failed to perform action or notification not found"
            }

            sendNotificationActionResponse(notificationId, actionName, success, message)
        } catch (e: Exception) {
            Log.e(TAG, "Error handling notification action: ${e.message}")
            sendNotificationActionResponse("unknown", "", false, "Error: ${e.message}")
        }
    }

    private fun handlePing(data: JSONObject) {
        try {
            val receivedAt = System.currentTimeMillis()
            // Reply immediately with lightweight pong message to keep session active
            val pongJson = if (data.has("t1")) {
                JSONObject().put("type", "pong").put(
                    "data",
                    JSONObject().put("t1", data.optLong("t1")).put("t2", receivedAt).put("t3", System.currentTimeMillis())
                ).toString()
            } else {
                "{\"type\":\"pong\",\"data\":{}}"
            }
            WebSocketUtil.sendMessage(pongJson)
        } catch (e: Exception) {
            Log.e(TAG, "Error handling ping: ${e.message}")
        }
    }

    private fun handleDisconnectRequest(context: Context) {
        try {
            WebSocketUtil.disconnect(context, manual = true)
            Log.d(TAG, "WebSocket disconnected as per request")
        } catch (e: Exception) {
            Log.e(TAG, "Error handling disconnect request: ${e.message}")
        }
    }

    /**
     * Processes status updates received from the Mac (battery, music, etc.).
     * Updates local storage and triggers widget refresh if needed.
     */
    private fun handleMacDeviceStatus(context: Context, data: JSONObject?) {
        try {
            if (data == null) {
                Log.e(TAG, "Mac device status data is null")
                return
            }

            Log.d(TAG, "Received Mac device status: $data")

            // Parse battery information
            val battery = data.optJSONObject("battery")
            val batteryLevel = battery?.optInt("level", 0) ?: 0
            val isCharging = battery?.optBoolean("isCharging", false) ?: false

            // Parse music information
            val music = data.optJSONObject("music")
            val isPlaying = music?.optBoolean("isPlaying", false) ?: false
            val title = music?.optString("title", "") ?: ""
            val artist = music?.optString("artist", "") ?: ""
            val volume = music?.optInt("volume", 50) ?: 50
            val isMuted = music?.optBoolean("isMuted", false) ?: false

            val albumArt =
                if (music?.has("albumArt") == true) music.optString("albumArt", "") else null

            val likeStatus = music?.optString("likeStatus", "none") ?: "none"
            val elapsedTime = ((music?.optDouble("elapsedTime", 0.0) ?: 0.0) * 1000).toLong()
            val duration = ((music?.optDouble("duration", 0.0) ?: 0.0) * 1000).toLong()
            val timestamp = music?.optString("timestamp")
            val playbackRate = music?.optDouble("playbackRate", 1.0) ?: 1.0

            val isPaired = data.optBoolean("isPaired", true)

            // Pause/resume media listener based on Mac media playback status
            val hasActiveMedia = isPlaying && (title.isNotEmpty() || artist.isNotEmpty())
            if (hasActiveMedia) {
                MediaNotificationListener.pauseMediaListener()
            } else {
                MediaNotificationListener.resumeMediaListener()
            }

            // Update the Mac device status manager with all media info
            MacDeviceStatusManager.updateStatus(
                context = context,
                name = data.optString(
                    "name",
                    MacDeviceStatusManager.macDeviceStatus.value?.name ?: "Unknown"
                ),
                batteryLevel = batteryLevel,
                isCharging = isCharging,
                isPaired = isPaired,
                isPlaying = isPlaying,
                title = title,
                artist = artist,
                volume = volume,
                isMuted = isMuted,
                albumArt = albumArt,
                likeStatus = likeStatus,
                elapsedTime = elapsedTime,
                duration = duration,
                timestamp = timestamp,
                playbackRate = playbackRate
            )

            // Persist a lightweight snapshot for widget consumption and throttle widget refresh
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val ds = DataStoreManager(context)
                    ds.saveMacStatusForWidget(batteryLevel, isCharging, title, artist)

                    // Throttle widget updates to once per minute to reduce battery usage
                    val lastRefresh = ds.getMacWidgetRefreshedAt().first() ?: 0L
                    val now = System.currentTimeMillis()
                    if (now - lastRefresh >= 30_000L) {
                        com.sameerasw.airsync.widget.AirSyncWidgetProvider.updateAllWidgets(context)
                        ds.setMacWidgetRefreshedAt(now)
                    }
                } catch (_: Exception) {
                }
            }

            Log.d(TAG, "Mac device status updated successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Error handling Mac device status: ${e.message}")
        }
    }

    /**
     * Handles the 'macInfo' handshake/update message containing Mac specs and installed apps.
     * Updates device info in the database and synchronizes app icons if needed.
     */
    private fun handleMacInfo(context: Context, data: JSONObject?) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (data == null) {
                    Log.e(TAG, "macInfo data is null")
                    return@launch
                }

                if (data.has("isLocked")) {
                    MacDeviceStatusManager.setMacLocked(data.optBoolean("isLocked"))
                }

                val macName = data.optString("name", "")
                val isPlus = data.optBoolean("isPlusSubscription", false)
                val macVersion = data.optString("version", "3.0.0")

                Log.d(
                    TAG,
                    "Processing macInfo - name: '$macName', isPlus: $isPlus, version: '$macVersion'"
                )

                // Version compatibility check
                val minVersion = BuildConfig.MIN_MAC_APP_VERSION
                if (isVersionOutdated(macVersion, minVersion)) {
                    if (com.sameerasw.airsync.AirSyncApp.isAppForeground()) {
                        launch(Dispatchers.Main) {
                            Toast.makeText(
                                context,
                                "Mac app is outdated ($macVersion < $minVersion). Please update the mac app and reconnect.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }

                val savedAppPackagesJson = data.optJSONArray("savedAppPackages")
                val savedPackages = mutableSetOf<String>()
                if (savedAppPackagesJson != null) {
                    for (i in 0 until savedAppPackagesJson.length()) {
                        val pkg = savedAppPackagesJson.optString(i)
                        if (!pkg.isNullOrBlank()) savedPackages.add(pkg)
                    }
                }

                // Update last connected device info with Mac name and Plus flag
                try {
                    val ds = DataStoreManager(context)
                    val last = ds.getLastConnectedDevice().first()
                    if (last != null) {
                        // Extract model and device type from macInfo
                        val model = data.optString("model", "").ifBlank { null }
                        val deviceType = when {
                            data.has("type") -> data.optString("type", "").ifBlank { null }
                            data.has("deviceType") -> data.optString("deviceType", "")
                                .ifBlank { null }

                            else -> null
                        }

                        Log.d(
                            TAG,
                            "Updating device: name='${if (macName.isNotBlank()) macName else last.name}', isPlus=$isPlus, model='$model', type='$deviceType'"
                        )

                        ds.saveLastConnectedDevice(
                            last.copy(
                                name = if (macName.isNotBlank()) macName else last.name,
                                isPlus = isPlus,
                                lastConnected = System.currentTimeMillis(),
                                model = model,
                                deviceType = deviceType
                            )
                        )

                        Log.d(TAG, "Device info updated successfully in storage")

                        // Also update the network-aware device storage if possible
                        try {
                            val ourIp = DeviceInfoUtil.getWifiIpAddress(context) ?: ""
                            val clientIp = last.ipAddress
                            val port = last.port
                            val symmetricKey = last.symmetricKey

                            if (clientIp.isNotBlank() && ourIp.isNotBlank()) {
                                ds.saveNetworkDeviceConnection(
                                    deviceName = if (macName.isNotBlank()) macName else last.name,
                                    ourIp = ourIp,
                                    clientIp = clientIp,
                                    port = port,
                                    isPlus = isPlus,
                                    symmetricKey = symmetricKey,
                                    model = model,
                                    deviceType = deviceType
                                )
                                Log.d(TAG, "Network device info also updated successfully")
                            }
                        } catch (e: Exception) {
                            Log.w(
                                TAG,
                                "Unable to update network device info from macInfo: ${e.message}"
                            )
                        }

                        // Force update the last connected timestamp for network device as well
                        try {
                            if (macName.isNotBlank()) {
                                ds.updateNetworkDeviceLastConnected(
                                    macName,
                                    System.currentTimeMillis()
                                )
                                Log.d(TAG, "Network device timestamp updated")
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Unable to update network device timestamp: ${e.message}")
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to update connected device info from macInfo: ${e.message}")
                }

                // Build Android launcher package list (lightweight)
                val androidPackages = try {
                    AppUtil.getLauncherPackageNames(context)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to get launcher package names: ${e.message}")
                    emptyList()
                }

                // Decide how to sync icons based on differences between Android and Mac package lists
                val androidSet = androidPackages.toSet()
                val savedSet = savedPackages.toSet()

                if (savedSet.isEmpty()) {
                    // Mac has none; send full current Android list
                    Log.d(
                        TAG,
                        "macInfo: Mac has no saved packages; syncing full list of ${androidPackages.size} apps"
                    )
                    SyncManager.sendOptimizedAppIcons(context, androidPackages)
                    return@launch
                }

                val newOnAndroid = androidSet - savedSet // apps present on Android but not on Mac
                val missingOnAndroid =
                    savedSet - androidSet // apps present on Mac but uninstalled on Android

                if (newOnAndroid.isNotEmpty() || missingOnAndroid.isNotEmpty()) {
                    Log.d(
                        TAG,
                        "macInfo: App list changed (new=${newOnAndroid.size}, missing=${missingOnAndroid.size}); syncing full list of ${androidPackages.size} apps"
                    )
                    // Send the full current Android list so desktop can add new and remove missing
                    SyncManager.sendOptimizedAppIcons(context, androidPackages, fetchIcons = true)
                } else {
                    Log.d(
                        TAG,
                        "macInfo: No app list changes; skipping icon extraction but syncing metadata"
                    )
                    // Sync metadata (enabled/disabled states) without re-sending heavy icon data
                    SyncManager.sendOptimizedAppIcons(context, androidPackages, fetchIcons = false)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling macInfo: ${e.message}")
            }
        }
    }

    // Helper method to check if we should send media controls to prevent feedback loop
    fun shouldSendMediaControl(): Boolean {
        return !isReceivingPlayingMedia
    }

    private fun sendVolumeControlResponse(action: String, success: Boolean, message: String) {
        CoroutineScope(Dispatchers.IO).launch {
            val response = JsonUtil.createVolumeControlResponse(action, success, message)
            WebSocketUtil.sendMessage(response)
        }
    }

    private fun sendMediaControlResponse(action: String, success: Boolean, message: String) {
        CoroutineScope(Dispatchers.IO).launch {
            val response = JsonUtil.createMediaControlResponse(action, success, message)
            WebSocketUtil.sendMessage(response)
        }
    }

    private fun sendNotificationDismissalResponse(id: String, success: Boolean, message: String) {
        CoroutineScope(Dispatchers.IO).launch {
            val response = JsonUtil.createNotificationDismissalResponse(id, success, message)
            WebSocketUtil.sendMessage(response)
        }
    }

    private fun sendNotificationActionResponse(
        id: String,
        actionName: String,
        success: Boolean,
        message: String
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            val response =
                JsonUtil.createNotificationActionResponse(id, actionName, success, message)
            WebSocketUtil.sendMessage(response)
        }
    }

    private fun handleToggleAppNotification(context: Context, data: JSONObject?) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (data == null) {
                    Log.e(TAG, "Toggle app notification data is null")
                    return@launch
                }

                val packageName = data.optString("package")
                val stateString = data.optString("state")

                if (packageName.isEmpty()) {
                    Log.e(TAG, "Package name is empty in toggle app notification")
                    return@launch
                }

                val newState = stateString.toBoolean()

                Log.d(TAG, "Toggling notification for package: $packageName to state: $newState")

                // Get the repository
                val dataStoreManager = DataStoreManager(context)
                val repository = AirSyncRepositoryImpl(dataStoreManager)

                // Get current apps
                val currentApps = repository.getNotificationApps().first().toMutableList()

                // Find and update the app
                val appIndex = currentApps.indexOfFirst { it.packageName == packageName }

                if (appIndex != -1) {
                    // Update existing app
                    val updatedApp = currentApps[appIndex].copy(isEnabled = newState)
                    currentApps[appIndex] = updatedApp

                    // Save updated apps
                    repository.saveNotificationApps(currentApps)

                    Log.d(
                        TAG,
                        "Successfully updated notification state for $packageName to $newState"
                    )

                    // Send confirmation response back
                    val responseMessage = JsonUtil.createToggleAppNotificationResponse(
                        packageName = packageName,
                        success = true,
                        newState = newState,
                        message = "App notification state updated successfully"
                    )
                    WebSocketUtil.sendMessage(responseMessage)
                } else {
                    Log.w(TAG, "App with package name $packageName not found in notification apps")

                    // Send error response
                    val responseMessage = JsonUtil.createToggleAppNotificationResponse(
                        packageName = packageName,
                        success = false,
                        newState = newState,
                        message = "App not found"
                    )
                    WebSocketUtil.sendMessage(responseMessage)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling toggle app notification: ${e.message}")
                val packageName = data?.optString("package") ?: ""
                val newState = data?.optString("state")?.toBoolean() ?: false
                val responseMessage = JsonUtil.createToggleAppNotificationResponse(
                    packageName = packageName,
                    success = false,
                    newState = newState,
                    message = "Error: ${e.message}"
                )
                WebSocketUtil.sendMessage(responseMessage)
            }
        }
    }

    private fun handleToggleNowPlaying(context: Context, data: JSONObject?) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (data == null) {
                    Log.e(TAG, "toggleNowPlaying data is null")
                    val resp =
                        JsonUtil.createToggleNowPlayingResponse(false, null, "No data provided")
                    WebSocketUtil.sendMessage(resp)
                    return@launch
                }
                // Accept either boolean or string "true"/"false"
                val hasBoolean = data.has("state") && (data.opt("state") is Boolean)
                val newState = if (hasBoolean) data.optBoolean("state") else data.optString("state")
                    .toBoolean()

                val ds = DataStoreManager(context)
                ds.setSendNowPlayingEnabled(newState)
                MediaNotificationListener.setNowPlayingEnabled(context, newState)

                val resp = JsonUtil.createToggleNowPlayingResponse(
                    true,
                    newState,
                    "Now playing set to $newState"
                )
                WebSocketUtil.sendMessage(resp)
            } catch (e: Exception) {
                Log.e(TAG, "Error handling toggleNowPlaying: ${e.message}")
                val resp =
                    JsonUtil.createToggleNowPlayingResponse(false, null, "Error: ${e.message}")
                WebSocketUtil.sendMessage(resp)
            }
        }
    }

    private fun handleMacVolume(data: JSONObject?) {
        try {
            if (data == null) return
            val volume = data.optInt("volume", -1)
            if (volume >= 0) {
                Log.d(TAG, "Received Mac volume update: $volume")
                onMacVolumeReceived?.invoke(volume)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling macVolume: ${e.message}")
        }
    }

    private fun handleModifierStatus(data: JSONObject?) {
        try {
            if (data == null) return
            Log.d(TAG, "Received modifier status update: $data")
            onModifierStatusReceived?.invoke(data)
        } catch (e: Exception) {
            Log.e(TAG, "Error handling modifierStatus: ${e.message}")
        }
    }

    private fun handleBrowseLs(context: Context, data: JSONObject?) {
        try {
            val path = data?.optString("path")
            val showHidden = data?.optBoolean("showHidden", false) ?: false
            Log.d(TAG, "Browse request for path: $path, showHidden: $showHidden")
            val response = FileBrowserUtil.listDirectory(path, showHidden)
            WebSocketUtil.sendMessage(response)
        } catch (e: Exception) {
            Log.e(TAG, "Error handling browseLs: ${e.message}")
        }
    }

    private fun handleRefreshAdbPorts(context: Context) {
        Log.d(TAG, "Request to refresh ADB ports received. Restarting discovery...")
        com.sameerasw.airsync.AdbDiscoveryHolder.restartDiscovery(context)

        CoroutineScope(Dispatchers.IO).launch {
            delay(2500)
            Log.d(TAG, "Sending refreshed device info with ADB ports after delay")
            SyncManager.sendDeviceInfoNow(context)
            delay(500)
            if (!com.sameerasw.airsync.AirSyncApp.isAppForeground()) {
                com.sameerasw.airsync.AdbDiscoveryHolder.stop()
            }
        }
    }

    private fun isVersionOutdated(current: String, min: String): Boolean {
        return try {
            val currentParts = current.split(".").map { it.toInt() }
            val minParts = min.split(".").map { it.toInt() }

            val maxLen = maxOf(currentParts.size, minParts.size)
            for (i in 0 until maxLen) {
                val currentPart = if (i < currentParts.size) currentParts[i] else 0
                val minPart = if (i < minParts.size) minParts[i] else 0

                if (currentPart < minPart) return true
                if (currentPart > minPart) return false
            }
            false
        } catch (e: Exception) {
            false
        }
    }

    private fun handleStartQuickShare(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val ds = DataStoreManager.getInstance(context)
                val enabled = ds.isQuickShareEnabled().first()
                if (!enabled) {
                    return@launch
                }

                Log.d(TAG, "Triggering Quick Share receiving mode via WebSocket")
                val intent = Intent(
                    context,
                    com.sameerasw.airsync.quickshare.QuickShareService::class.java
                ).apply {
                    action =
                        com.sameerasw.airsync.quickshare.QuickShareService.ACTION_START_DISCOVERY
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error starting Quick Share service: ${e.message}")
            }
        }
    }
}
