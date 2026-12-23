package com.sameerasw.airsync.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.app.NotificationCompat
import com.sameerasw.airsync.MainActivity
import com.sameerasw.airsync.R
import com.sameerasw.airsync.data.local.DataStoreManager
import com.sameerasw.airsync.utils.DiscoveryMode
import com.sameerasw.airsync.data.ble.BleGattServer
import com.sameerasw.airsync.utils.MacDeviceStatusManager
import com.sameerasw.airsync.utils.MacModelMapper
import com.sameerasw.airsync.utils.ShortcutUtil
import com.sameerasw.airsync.utils.discovery.DiscoveryOrchestrator
import com.sameerasw.airsync.utils.WebDavServer
import com.sameerasw.airsync.utils.WebSocketUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Foreground service that maintains the airsync connection and handles discovery.
 *
 * Uses connectedDevice foreground service type as per Google Play Store requirements.
 */
class AirSyncService : Service() {

    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private var connectedDeviceName: String? = null
    private var isScanning = false

    private var webDavServer: WebDavServer? = null
    private var webDavJob: Job? = null

    // Network state tracking
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val connectionStatusListener: (Boolean) -> Unit = { _ ->
        scope.launch {
            updateNotification()
        }
    }

    private var cachedLastDevice: com.sameerasw.airsync.domain.model.ConnectedDevice? = null
    private var lastNotificationKey: String? = null
    private var liveUpdatesEnabled = false
    private var liveUpdatesShowText = true
    private var hideWhenDisconnected = false
    private var inForeground = false
    private var foregroundSatisfied = false

    override fun onCreate() {
        super.onCreate()
        serviceInstance = this
        Log.d(TAG, "AirSyncService created")
        createNotificationChannel()
        MacDeviceStatusManager.startMonitoring(this)
        com.sameerasw.airsync.utils.LockStateMonitor.start(this)
        registerNetworkCallback()
        WebSocketUtil.registerConnectionStatusListener(connectionStatusListener)

        val dataStoreManager = DataStoreManager.getInstance(applicationContext)
        scope.launch {
            dataStoreManager.getLastConnectedDevice().collect { device ->
                cachedLastDevice = device
                updateNotification()
            }
        }

        scope.launch {
            dataStoreManager.getLiveUpdatesEnabled().collect { enabled ->
                liveUpdatesEnabled = enabled
                updateNotification()
            }
        }

        scope.launch {
            dataStoreManager.getLiveUpdatesShowText().collect { enabled ->
                liveUpdatesShowText = enabled
                updateNotification()
            }
        }

        scope.launch {
            dataStoreManager.getHideNotificationWhenDisconnected().collect { enabled ->
                hideWhenDisconnected = enabled
                updateNotification()
            }
        }

        scope.launch {
            MacDeviceStatusManager.isMacLocked.collect {
                updateNotification()
            }
        }

        scope.launch {
            com.sameerasw.airsync.AirSyncApp.getBleConnectionManager()?.connectionState?.collect {
                updateNotification()
            }
        }

        // Monitor connection status, auto-reconnect, and battery status to update notification live
        scope.launch {
            MacDeviceStatusManager.macDeviceStatus.collect {
                updateNotification()
            }
        }

        promoteToForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "AirSyncService started with action: ${intent?.action}")

        val action = intent?.action
        when (action) {
            ACTION_START_SCANNING -> startScanning()
            ACTION_START_SYNC -> {
                connectedDeviceName = intent.getStringExtra(EXTRA_DEVICE_NAME) ?: "Mac"
                startSync()
                ShortcutUtil.refreshShortcuts(this, true)
            }

            ACTION_STOP_SYNC -> stopSync()
            ACTION_APP_FOREGROUND -> handleAppForeground()
            ACTION_APP_BACKGROUND -> handleAppBackground()
            else -> {
                if (connectedDeviceName != null) {
                    startSync()
                } else {
                    startScanning()
                }
            }
        }

        return START_STICKY
    }

    private fun startScanning() {
        Log.d(TAG, "Starting AirSync scanning mode")
        isScanning = true
        connectedDeviceName = null
        promoteToForeground()

        scope.launch {
            val dataStoreManager = DataStoreManager.getInstance(applicationContext)
            val isDiscoveryEnabled = dataStoreManager.getDeviceDiscoveryEnabled().first()

            // Default to PASSIVE mode to save battery
            // But do a burst to check for devices immediately
            DiscoveryOrchestrator.start(this@AirSyncService, isDiscoveryEnabled)
            DiscoveryOrchestrator.setDiscoveryMode(this@AirSyncService, DiscoveryMode.PASSIVE)
            DiscoveryOrchestrator.burstBroadcast(this@AirSyncService)

            // Start WakeupService for HTTP wakeups
            WakeupService.startService(this@AirSyncService)

            // Also trigger auto-reconnect logic to check if we already have a candidate
            WebSocketUtil.requestAutoReconnect(this@AirSyncService)
        }
    }

    private fun startWebDavServer() {
        if (webDavServer == null) {
            webDavServer = WebDavServer(this)
        }
        webDavServer?.start()
    }

    private fun stopWebDavServer() {
        webDavServer?.stop()
        webDavServer = null
    }

    private fun monitorWebDavRequirements() {
        webDavJob?.cancel()
        webDavJob = scope.launch {
            val dataStoreManager = DataStoreManager.getInstance(applicationContext)
            combine(
                dataStoreManager.isFileAccessEnabled(),
                dataStoreManager.getLastConnectedDevice()
            ) { isEnabled, device ->
                Log.d(TAG, "WebDAV flow evaluation: isEnabled=$isEnabled, isPlus=${device?.isPlus}")
                isEnabled && device?.isPlus == true
            }.collect { shouldStart ->
                Log.d(TAG, "WebDAV requirement state updated: shouldStart = $shouldStart")
                if (shouldStart) {
                    startWebDavServer()
                } else {
                    stopWebDavServer()
                }
            }
        }
    }

    private fun promoteToForeground() {
        if (isNotificationHidden() && foregroundSatisfied) return
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            inForeground = true
            foregroundSatisfied = true
            if (isNotificationHidden()) dropForegroundNotification()
        } catch (e: Exception) {
            Log.e(TAG, "Error promoting to foreground", e)
        }
    }

    private fun dropForegroundNotification() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        inForeground = false
    }

    private fun handleAppForeground() {
        promoteToForeground()
        WebSocketUtil.syncWifiLock(this)
        if (isScanning) {
            Log.d(TAG, "App in foreground, switching to ACTIVE discovery")
            DiscoveryOrchestrator.setDiscoveryMode(this, DiscoveryMode.ACTIVE)
        }
    }

    private fun handleAppBackground() {
        promoteToForeground()
        WebSocketUtil.syncWifiLock(this)
        if (isScanning) {
            Log.d(TAG, "App in background, switching to PASSIVE discovery")
            DiscoveryOrchestrator.setDiscoveryMode(this, DiscoveryMode.PASSIVE)
        }
    }

    private fun startSync() {
        if (!isScanning && connectedDeviceName != null) {
            Log.d(TAG, "AirSync foreground service already in sync state, ignoring")
            return
        }
        Log.d(TAG, "Starting AirSync foreground service (connected)")
        isScanning = false
        promoteToForeground()

        scope.launch {
            val dataStoreManager = DataStoreManager.getInstance(applicationContext)
            val isDiscoveryEnabled = dataStoreManager.getDeviceDiscoveryEnabled().first()

            // Keep discovery manager running for wake-ups even when connected
            // But stay in Passive mode mostly
            DiscoveryOrchestrator.start(this@AirSyncService, isDiscoveryEnabled)
            DiscoveryOrchestrator.setDiscoveryMode(this@AirSyncService, DiscoveryMode.PASSIVE)

            WakeupService.startService(this@AirSyncService)
            monitorWebDavRequirements()
        }
    }

    private fun stopSync() {
        Log.d(TAG, "Stopping AirSync foreground service")
        webDavJob?.cancel()
        webDavJob = null
        stopWebDavServer()
        ShortcutUtil.refreshShortcuts(this, false)
        DiscoveryOrchestrator.stop(this)
        WakeupService.stopService(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun registerNetworkCallback() {
        try {
            val connectivityManager =
                getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            val builder = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)

            networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    Log.d(
                        TAG,
                        "Network available, triggering burst broadcast and refreshing socket"
                    )
                    // Refresh UDP socket to bind to new network interface
                    DiscoveryOrchestrator.refreshSocket()
                    // When network becomes available, do a burst to announce ourselves
                    if (isScanning && !com.sameerasw.airsync.data.ble.BleGattServer.isAnyAuthenticated()) {
                        DiscoveryOrchestrator.burstBroadcast(applicationContext)
                        WebSocketUtil.requestAutoReconnect(applicationContext)
                    } else if (isScanning) {
                        DiscoveryOrchestrator.burstBroadcast(applicationContext)
                    }
                }
            }

            connectivityManager.registerNetworkCallback(builder.build(), networkCallback!!)
        } catch (e: Exception) {
            Log.e(TAG, "Error registering network callback", e)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "AirSync Status",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Shows AirSync connection and discovery status"
                setShowBadge(false)
            }
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager?.createNotificationChannel(channel)

            val liveChannel = NotificationChannel(
                LIVE_CHANNEL_ID,
                "AirSync Live Updates",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows AirSync status as a live update while connected"
                setShowBadge(false)
            }
            notificationManager?.createNotificationChannel(liveChannel)
        }
    }

    // Everything buildNotification renders. A matching key means the posted notification is current.
    private fun notificationKey(): String {
        val battery = MacDeviceStatusManager.macDeviceStatus.value?.battery
        return listOf(
            WebSocketUtil.isConnected(),
            WebSocketUtil.isAutoReconnecting(),
            WebSocketUtil.isConnecting(),
            BleGattServer.isAnyAuthenticated(),
            cachedLastDevice?.name,
            battery?.level,
            battery?.isCharging,
            isLiveUpdateActive(),
            liveUpdatesShowText,
            isNightMode(),
            macStatusMusicKey(),
            isNotificationHidden(),
            MacDeviceStatusManager.isMacLocked.value
        ).joinToString("|")
    }

    private fun loadDeviceImage(resId: Int): Bitmap? {
        val drawable = ContextCompat.getDrawable(this, resId) ?: return null
        val ratio = drawable.intrinsicHeight.toFloat() / drawable.intrinsicWidth.coerceAtLeast(1)
        val bitmap = drawable.toBitmap(LARGE_ICON_PX, (LARGE_ICON_PX * ratio).toInt().coerceAtLeast(1))
        if (isNightMode()) return bitmap
        val inverted = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(INVERT_RGB) }
        Canvas(inverted).drawBitmap(bitmap, 0f, 0f, paint)
        return inverted
    }

    private fun isNightMode(): Boolean =
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateNotification()
    }

    private fun macStatusMusicKey(): String {
        val music = MacDeviceStatusManager.macDeviceStatus.value?.music
        return "${music?.isPlaying}|${music?.title}|${music?.artist}"
    }

    private fun isConnectedToDevice(): Boolean =
        (WebSocketUtil.isConnected() || BleGattServer.isAnyAuthenticated()) && cachedLastDevice != null

    private fun isNotificationHidden(): Boolean = hideWhenDisconnected && !isConnectedToDevice()

    private fun isLiveUpdateActive(): Boolean =
        liveUpdatesEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            WebSocketUtil.isConnected() && cachedLastDevice != null

    private fun updateNotification() {
        if (notificationKey() == lastNotificationKey) return
        try {
            if (isNotificationHidden()) {
                lastNotificationKey = notificationKey()
                if (inForeground) dropForegroundNotification()
                return
            }
            if (!inForeground && foregroundSatisfied) {
                promoteToForeground()
                return
            }
            val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.notify(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            Log.e(TAG, "Error updating foreground notification", e)
        }
    }

    private fun buildNotification(): Notification {
        lastNotificationKey = notificationKey()
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)

        val disconnectIntent = Intent(this, NotificationActionReceiver::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPendingIntent =
            PendingIntent.getBroadcast(this, 1, disconnectIntent, PendingIntent.FLAG_IMMUTABLE)

        val liveUpdate = isLiveUpdateActive()
        var batteryProgress: Pair<Int, Boolean>? = null
        val builder = NotificationCompat.Builder(
            this,
            when {
                liveUpdate -> LIVE_CHANNEL_ID
                else -> CHANNEL_ID
            }
        )
            .setSmallIcon(R.drawable.ic_laptop_24)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        val isConnected = WebSocketUtil.isConnected()
        val isAuto = WebSocketUtil.isAutoReconnecting()
        val isConnecting = WebSocketUtil.isConnecting()

        val lastDevice = cachedLastDevice
        val macStatus = MacDeviceStatusManager.macDeviceStatus.value

        if (isConnected && lastDevice != null) {
            val name = lastDevice.name
            builder.setContentTitle(name)

            val battery = macStatus?.battery
            val pct = battery?.level?.takeIf { it >= 0 }?.coerceIn(0, 100)
            val batteryText = when {
                pct == null -> getString(R.string.island_connected)
                battery.isCharging -> getString(R.string.island_battery_charging, pct)
                pct < BATTERY_CRITICAL_PCT -> getString(R.string.battery_low_percent, pct)
                else -> getString(R.string.battery_percent, pct)
            }
            val music = macStatus?.music?.takeIf { it.isPlaying && it.title.isNotBlank() }
            if (music != null) {
                val info = if (music.artist.isBlank()) music.title else "${music.title} · ${music.artist}"
                builder.setSubText(getString(R.string.now_playing_line, info))
            }
            batteryProgress = pct?.let { it to (battery?.isCharging == true) }
            builder.setContentText(batteryText)

            if (liveUpdate) {
                val level = macStatus?.battery?.level ?: -1
                builder.setPriority(NotificationCompat.PRIORITY_DEFAULT)
                loadDeviceImage(MacModelMapper.getPreviewRes(lastDevice))?.let {
                    builder.setLargeIcon(it)
                }
                builder.setWhen(System.currentTimeMillis())
                builder.setShowWhen(false)
                builder.addExtras(Bundle().apply {
                    putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
                    if (level >= 0 && liveUpdatesShowText) {
                        putString(EXTRA_SHORT_CRITICAL_TEXT, "${level.coerceIn(0, 100)}%")
                    }
                })
            }
            if (!MacDeviceStatusManager.isMacLocked.value) {
                val lockIntent = Intent(this, NotificationActionReceiver::class.java).apply {
                    action = ACTION_LOCK_MAC
                }
                builder.addAction(
                    R.drawable.rounded_lock_24,
                    getString(R.string.action_lock_screen),
                    PendingIntent.getBroadcast(this, 3, lockIntent, PendingIntent.FLAG_IMMUTABLE)
                )
            }

            val remoteIntent = Intent(this, MainActivity::class.java).apply {
                action = ShortcutUtil.DASH_ACTION_REMOTE
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            builder.addAction(
                R.drawable.rounded_gamepad_circle_up_24,
                getString(R.string.tab_remote),
                PendingIntent.getActivity(this, 4, remoteIntent, PendingIntent.FLAG_IMMUTABLE)
            )

            builder.addAction(
                R.drawable.rounded_link_off_24,
                getString(R.string.disconnect),
                disconnectPendingIntent
            )
        } else if (com.sameerasw.airsync.data.ble.BleGattServer.isAnyAuthenticated() && lastDevice != null) {
            builder.setContentTitle(getString(R.string.app_name))
            builder.setContentText("Connected to ${lastDevice.name} via Bluetooth")
            builder.addAction(
                R.drawable.rounded_link_off_24,
                getString(R.string.disconnect),
                disconnectPendingIntent
            )
        } else if (isAuto) {
            builder.setContentTitle("Reconnecting...")
            builder.setContentText(if (isConnecting) "Trying to connect to Mac..." else "Waiting to retry connection...")
        } else if (isConnecting) {
            builder.setContentTitle("Connecting...")
            builder.setContentText("Connecting to last device...")
        } else {
            builder.setContentTitle(getString(R.string.app_name))
            builder.setContentText(getString(R.string.no_device_connected))
        }

        val notification = builder.build()
        val progress = batteryProgress
        if (liveUpdate && progress != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            return applyBatteryProgress(notification, progress.first, progress.second)
        }
        return notification
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun applyBatteryProgress(notification: Notification, level: Int, charging: Boolean): Notification {
        val segment = Notification.ProgressStyle.Segment(100).apply {
            when {
                level < BATTERY_CRITICAL_PCT -> setColor(BATTERY_RED)
                level < BATTERY_LOW_PCT -> setColor(BATTERY_YELLOW)
            }
        }
        val style = Notification.ProgressStyle()
            .setProgressSegments(listOf(segment))
            .setProgress(level)
        if (charging) {
            style.setProgressTrackerIcon(Icon.createWithResource(this, R.drawable.ic_bolt_24))
        }
        return Notification.Builder.recoverBuilder(this, notification).setStyle(style).build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        com.sameerasw.airsync.utils.LockStateMonitor.stop(this)
        Log.d(TAG, "AirSyncService destroyed")
        serviceInstance = null
        WebSocketUtil.unregisterConnectionStatusListener(connectionStatusListener)

        networkCallback?.let {
            try {
                val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.unregisterNetworkCallback(it)
            } catch (e: Exception) {
                Log.e(TAG, "Error unregistering network callback", e)
            }
        }

        stopWebDavServer()
        MacDeviceStatusManager.stopMonitoring()
        MacDeviceStatusManager.cleanup(this)
        scope.coroutineContext.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AirSyncService"
        private const val CHANNEL_ID = "airsync_connection_channel"
        const val ACTION_LOCK_MAC = "com.sameerasw.airsync.LOCK_MAC_FROM_NOTIFICATION"
        private const val LARGE_ICON_PX = 256
        private val INVERT_RGB = ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        private const val BATTERY_LOW_PCT = 25
        private const val BATTERY_CRITICAL_PCT = 15
        private const val BATTERY_YELLOW = 0xFFFFC107.toInt()
        private const val BATTERY_RED = 0xFFE53935.toInt()
        private const val LIVE_CHANNEL_ID = "airsync_live_update_channel"
        private const val EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText"
        private const val NOTIFICATION_ID = 4001

        const val ACTION_START_SCANNING = "com.sameerasw.airsync.START_SCANNING"
        const val ACTION_START_SYNC = "com.sameerasw.airsync.START_SYNC"
        const val ACTION_STOP_SYNC = "com.sameerasw.airsync.STOP_SYNC"
        const val ACTION_DISCONNECT = "com.sameerasw.airsync.DISCONNECT_FROM_NOTIFICATION"
        const val ACTION_APP_FOREGROUND = "com.sameerasw.airsync.APP_FOREGROUND"
        const val ACTION_APP_BACKGROUND = "com.sameerasw.airsync.APP_BACKGROUND"

        const val EXTRA_DEVICE_NAME = "device_name"

        private var serviceInstance: AirSyncService? = null

        fun isRunning(): Boolean = serviceInstance != null

        fun startScanning(context: Context) {
            runBlocking {
                val dataStoreManager = DataStoreManager.getInstance(context)
                if (dataStoreManager.isAppPaused().first()) {
                    Log.d(TAG, "App is paused, ignoring startScanning")
                    return@runBlocking
                }
                val intent = Intent(context, AirSyncService::class.java).apply {
                    action = ACTION_START_SCANNING
                }
                startAction(context, intent)
            }
        }

        fun start(context: Context, deviceName: String?) {
            runBlocking {
                val dataStoreManager = DataStoreManager.getInstance(context)
                if (dataStoreManager.isAppPaused().first()) {
                    Log.d(TAG, "App is paused, ignoring start")
                    return@runBlocking
                }
                val intent = Intent(context, AirSyncService::class.java).apply {
                    action = ACTION_START_SYNC
                    putExtra(EXTRA_DEVICE_NAME, deviceName)
                }
                startAction(context, intent)
            }
        }

        fun notifyAppForeground(context: Context) {
            if (!isRunning()) return
            val intent = Intent(context, AirSyncService::class.java).apply {
                action = ACTION_APP_FOREGROUND
            }
            startAction(context, intent)
        }

        fun notifyAppBackground(context: Context) {
            if (!isRunning()) return
            val intent = Intent(context, AirSyncService::class.java).apply {
                action = ACTION_APP_BACKGROUND
            }
            startAction(context, intent)
        }

        private fun startAction(context: Context, intent: Intent) {
            try {
                if (isRunning()) {
                    context.startService(intent)
                } else {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error starting foreground service", e)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, AirSyncService::class.java).apply {
                action = ACTION_STOP_SYNC
            }
            context.startService(intent)
        }
    }
}
