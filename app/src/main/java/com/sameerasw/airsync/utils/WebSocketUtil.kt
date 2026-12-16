package com.sameerasw.airsync.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import com.sameerasw.airsync.data.ble.BleConstants
import com.sameerasw.airsync.data.ble.BleTransportBridge
import com.sameerasw.airsync.domain.model.AudioInfo
import com.sameerasw.airsync.widget.AirSyncWidgetProvider
import com.sameerasw.airsync.utils.discovery.DiscoveryOrchestrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Singleton utility for managing the WebSocket connection to the AirSync Mac server.
 * Handles connection lifecycle, handshake, auto-reconnection, and message transport.
 */
object WebSocketUtil {
    private const val TAG = "WebSocketUtil"
    private const val HANDSHAKE_TIMEOUT_MS = 10_000L

    // --- Wired (USB) transport -------------------------------------------------------------
    // The Mac sets up `adb reverse tcp:6996 tcp:6996` automatically when a cable is present, so the
    // Mac server is reachable on the phone's own 127.0.0.1:6996 through the cable.
    // Preference order: wired (127.0.0.1) > Wi-Fi > BLE. Loopback is tried first with a short head
    // start for the Wi-Fi addresses, and Wi-Fi is the automatic fallback.
    const val WIRED_ADDRESS = "127.0.0.1"
    private const val WIRED_HEAD_START_MS = 600L
    @Volatile private var usbAttached = false
    private var wiredReceiverRegistered = false
    private var wiredUpgradeJob: Job? = null
    private var webSocket: WebSocket? = null
    private var client: OkHttpClient? = null
    var currentIpAddress: String? = null
    private var currentPort: Int? = null
    private var currentSymmetricKey: javax.crypto.SecretKey? = null
    private val isConnected = AtomicBoolean(false)
    private val isConnecting = AtomicBoolean(false)

    private fun updateConnectedStatus(status: Boolean) {
        isConnected.set(status)
        _connectionStateFlow.value = status
        notifyConnectionStatusListeners(status)
        if (status) {
            appContext?.let { acquireWifiLock(it) }
        } else {
            if (!autoReconnectActive.get()) {
                releaseWifiLock()
            }
        }
    }

    // Transport state: true after OkHttp onOpen, false after closing/failure/disconnect
    private val isSocketOpen = AtomicBoolean(false)
    private val handshakeCompleted = AtomicBoolean(false)
    private val connectionStarted = AtomicBoolean(false)
    private val failedAttempts = java.util.concurrent.atomic.AtomicInteger(0)

    private var handshakeTimeoutJob: Job? = null
    private var connectionAttemptJob: Job? = null

    // Auto-reconnect machinery
    private var autoReconnectJob: Job? = null
    private var autoReconnectActive = AtomicBoolean(false)
    private var autoReconnectStartTime: Long = 0L
    private var autoReconnectAttempts: Int = 0

    // Callback for connection status changes
    private var onConnectionStatusChanged: ((Boolean) -> Unit)? = null
    private var onMessageReceived: ((String) -> Unit)? = null

    // Application context for side-effects (notifications/services) when explicit context isn't provided
    private var appContext: Context? = null

    // Global connection status listeners for UI updates
    private val connectionStatusListeners = mutableSetOf<(Boolean) -> Unit>()

    private val _connectionStateFlow = MutableStateFlow(false)
    val connectionState = _connectionStateFlow.asStateFlow()

    /** True while the live connection is going through the USB tunnel. */
    fun isWired(): Boolean = isSocketOpen.get() && currentIpAddress == WIRED_ADDRESS

    private fun readUsbAttached(context: Context): Boolean {
        return try {
            val sticky = context.registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE"))
            sticky?.getBooleanExtra("connected", false) == true
        } catch (_: Exception) {
            false
        }
    }

    /** Puts loopback first in the address list when a USB cable is attached. */
    private fun withWiredFirst(context: Context, ips: String): String {
        if (!usbAttached && !readUsbAttached(context)) return ips
        val list = ips.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (list.contains(WIRED_ADDRESS)) return ips
        return (listOf(WIRED_ADDRESS) + list).joinToString(",")
    }

    private val usbStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val connected = intent.getBooleanExtra("connected", false)
            val was = usbAttached
            usbAttached = connected
            if (connected == was) return
            Log.d(TAG, "USB state changed: connected=$connected")
            val app = ctx.applicationContext
            if (connected) scheduleWiredUpgrade(app) else failoverFromWired(app)
        }
    }

    private fun ensureWiredWatcher(context: Context) {
        if (wiredReceiverRegistered) return
        try {
            val filter = IntentFilter("android.hardware.usb.action.USB_STATE")
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(usbStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(usbStateReceiver, filter)
            }
            wiredReceiverRegistered = true
            usbAttached = readUsbAttached(context)
        } catch (e: Exception) {
            Log.w(TAG, "Could not register USB watcher: ${e.message}")
        }
    }

    /** Checks that the Mac's adb reverse tunnel is live: the connection must stay open, not be closed at once. */
    private fun probeWiredTunnel(port: Int): Boolean {
        return try {
            java.net.Socket().use { s ->
                s.connect(java.net.InetSocketAddress(WIRED_ADDRESS, port), 300)
                s.soTimeout = 250
                try {
                    s.getInputStream().read() != -1
                } catch (_: java.net.SocketTimeoutException) {
                    true
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Closes the current socket without the side effects of a full disconnect (no BLE teardown, no
     * manual-disconnect flag). Detaches it first so its close callbacks are ignored.
     */
    private fun dropSocketForTransportSwitch(reason: String) {
        val old = webSocket
        webSocket = null
        isConnected.set(false)
        isSocketOpen.set(false)
        isConnecting.set(false)
        handshakeCompleted.set(false)
        handshakeTimeoutJob?.cancel()
        currentIpAddress = null
        try {
            old?.close(1000, reason)
        } catch (_: Exception) {
        }
    }

    /** Cable pulled while on the wired link: drop it and reconnect over Wi-Fi straight away. */
    private fun failoverFromWired(context: Context) {
        if (!isWired()) return
        Log.w(TAG, "USB unplugged while wired, failing over to Wi-Fi")
        dropSocketForTransportSwitch("USB unplugged")
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val ds = com.sameerasw.airsync.data.local.DataStoreManager.getInstance(context)
                if (ds.getUserManuallyDisconnected().first()) return@launch
            } catch (_: Exception) {
            }
            tryStartAutoReconnect(context)
        }
    }

    /** Cable plugged in while on Wi-Fi: once the Mac's tunnel is up, move the session onto USB. */
    private fun scheduleWiredUpgrade(context: Context) {
        if (wiredUpgradeJob?.isActive == true) return
        wiredUpgradeJob = CoroutineScope(Dispatchers.IO).launch {
            val port = currentPort ?: 6996
            repeat(12) {
                delay(1000)
                if (!usbAttached) return@launch
                if (!isConnected.get() || currentIpAddress == WIRED_ADDRESS) return@launch
                if (probeWiredTunnel(port)) {
                    Log.i(TAG, "USB tunnel is up, moving the session from Wi-Fi to wired")
                    dropSocketForTransportSwitch("Switching to wired")
                    tryStartAutoReconnect(context)
                    return@launch
                }
            }
        }
    }

    private fun createClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS) // Keep connection alive
            // No OkHttp-level pings: the Mac answers each one with a pong written from its own thread, which can land in the middle of a
            // cast video frame and corrupt the stream ("Server-sent frames must not be masked" / "Unexpected rsv3 flag"). AirSync has its own
            // app-level ping/pong, so liveness is still checked.
            .pingInterval(0, TimeUnit.SECONDS)
            .build()
    }

    // Manual connect listeners are invoked when a user-initiated connection starts (not auto reconnect)
    private val manualConnectListeners = mutableSetOf<() -> Unit>()

    fun registerManualConnectListener(listener: () -> Unit) {
        manualConnectListeners.add(listener)
    }

    fun unregisterManualConnectListener(listener: () -> Unit) {
        manualConnectListeners.remove(listener)
    }

    /**
     * Initiates a WebSocket connection to the specified IP and port.
     *
     * @param context Context for widget updates and service management.
     * @param ipAddress Target IP address(es), comma-separated if multiple.
     * @param port Target port.
     * @param symmetricKey Encryption key for secure communication.
     * @param onConnectionStatus Callback for connection success/failure.
     * @param onMessage Callback for received messages.
     * @param manualAttempt True if triggered by user interaction, false if auto-reconnect.
     * @param onHandshakeTimeout Callback invoked if handshake fails (e.g., auth error).
     */
    fun connect(
        context: Context,
        ipAddress: String,
        port: Int,
        symmetricKey: String?,
        onConnectionStatus: ((Boolean) -> Unit)? = null,
        onMessage: ((String) -> Unit)? = null,
        manualAttempt: Boolean = true,
        onHandshakeTimeout: (() -> Unit)? = null
    ) {
        // Cache application context for future cleanup even if callers don't pass context on disconnect
        appContext = context.applicationContext
        ensureWiredWatcher(context.applicationContext)

        if (isConnecting.get() || isConnected.get()) {
            Log.d(TAG, "Already connected or connecting")
            return
        }

        // If user initiates a manual attempt, stop any auto-reconnect loop
        if (manualAttempt) {
            cancelAutoReconnect()
        }

        // Validate local network IP
        CoroutineScope(Dispatchers.IO).launch {
            // Handle multiple IPs if provided (comma-separated)
            val ipList =
                withWiredFirst(context, ipAddress).split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            // With a cable attached, loopback gets a head start so the wired link wins the race
            val wiredHeadStart = ipList.size > 1 && ipList.first() == WIRED_ADDRESS

            if (ipList.isEmpty()) {
                Log.e(TAG, "No valid IP addresses provided")
                onConnectionStatus?.invoke(false)
                return@launch
            }

            // Validate at least one local network IP
            val anyLocal = ipList.any { isLocalNetwork(context, it) }
            if (!anyLocal) {
                Log.e(TAG, "None of the provided IP addresses are in the local network: $ipAddress")
                onConnectionStatus?.invoke(false)
                return@launch
            }

            isConnecting.set(true)
            handshakeCompleted.set(false)
            notifyConnectionStatusListeners(false)

            // Reset manual disconnect flag on manual attempt
            if (manualAttempt) {
                try {
                    val ds = com.sameerasw.airsync.data.local.DataStoreManager.getInstance(context)
                    ds.setUserManuallyDisconnected(false)
                } catch (_: Exception) {
                }
            }

            // Update widgets to show "Connecting…" immediately
            try {
                AirSyncWidgetProvider.updateAllWidgets(context)
            } catch (_: Exception) {
            }

            // Notify listeners that a manual connection attempt has begun
            if (manualAttempt) {
                manualConnectListeners.forEach { listener ->
                    try {
                        listener()
                    } catch (e: Exception) {
                        Log.w(TAG, "ManualConnectListener error: ${e.message}")
                    }
                }
            }
            currentIpAddress = ipAddress
            currentPort = port
            currentSymmetricKey = symmetricKey?.let { CryptoUtil.decodeKey(it) }
            onConnectionStatusChanged = onConnectionStatus
            onMessageReceived = onMessage

            try {
                if (client == null) {
                    client = createClient()
                }

                connectionAttemptJob?.cancel()
                connectionStarted.set(false)
                failedAttempts.set(0)

                // Overall timeout for all parallel connection attempts
                connectionAttemptJob = CoroutineScope(Dispatchers.IO).launch {
                    delay(15000) // 15 seconds global timeout
                    if (isConnecting.get() && !isSocketOpen.get()) {
                        Log.w(TAG, "All connection attempts timed out")
                        isConnecting.set(false)
                        onConnectionStatusChanged?.invoke(false)
                        notifyConnectionStatusListeners(false)
                        try {
                            AirSyncWidgetProvider.updateAllWidgets(context)
                        } catch (_: Exception) {
                        }
                    }
                }

                // Try each IP in parallel
                ipList.forEach { ip ->
                    // Handle IPv6 addresses, wrapping them in brackets for URI parsing.
                    // Also handle link-local scope zones (e.g. fe80::18cd:e714:19a7:2c21%wlan0 -> [fe80::18cd:e714:19a7:2c21])
                    val formattedIp = if (ip.contains(":")) {
                        var cleanIp = ip
                        if (cleanIp.contains("%")) {
                            cleanIp = cleanIp.substringBefore("%")
                        }
                        if (!cleanIp.startsWith("[")) {
                            "[$cleanIp]"
                        } else {
                            cleanIp
                        }
                    } else {
                        ip
                    }
                    val url = "ws://$formattedIp:$port/socket"
                    Log.d(TAG, "Attempting connection to $url")

                    CoroutineScope(Dispatchers.IO).launch {
                        if (wiredHeadStart && ip != WIRED_ADDRESS) delay(WIRED_HEAD_START_MS)
                        if (isConnected.get() || connectionStarted.get()) return@launch

                        val request = Request.Builder()
                            .url(url)
                            .build()

                        val perAttemptClient = client!!.newBuilder()
                            .connectTimeout(5, TimeUnit.SECONDS)
                            .readTimeout(
                                0,
                                TimeUnit.MILLISECONDS
                            ) // websockets should have no read timeout
                            .build()

                        val listener = object : WebSocketListener() {
                            override fun onOpen(webSocket: WebSocket, response: Response) {
                                if (isConnected.get() || !connectionStarted.compareAndSet(
                                        false,
                                        true
                                    )
                                ) {
                                    webSocket.close(1000, "Already connected elsewhere")
                                    return
                                }
                                Log.d(TAG, "WebSocket connected to $url")

                                connectionAttemptJob?.cancel()
                                WebSocketUtil.webSocket = webSocket
                                currentIpAddress = ip // Store the successful IP
                                isSocketOpen.set(true)
                                updateConnectedStatus(false)
                                isConnecting.set(true)

                                try {
                                    SyncManager.performInitialSync(context)
                                } catch (_: Exception) {
                                }

                                handshakeTimeoutJob?.cancel()
                                handshakeTimeoutJob = CoroutineScope(Dispatchers.IO).launch {
                                    try {
                                        delay(HANDSHAKE_TIMEOUT_MS)
                                        if (!handshakeCompleted.get()) {
                                            Log.w(TAG, "Handshake timed out")
                                            updateConnectedStatus(false)
                                            isConnecting.set(false)
                                            try {
                                                webSocket.close(4001, "Handshake timeout")
                                            } catch (_: Exception) {
                                            }
                                            if (manualAttempt) {
                                                try {
                                                    val ds =
                                                        com.sameerasw.airsync.data.local.DataStoreManager(
                                                            context
                                                        )
                                                    ds.setUserManuallyDisconnected(true)
                                                } catch (_: Exception) {
                                                }
                                            }
                                            onConnectionStatusChanged?.invoke(false)
                                            notifyConnectionStatusListeners(false)
                                            onHandshakeTimeout?.invoke()
                                            try {
                                                AirSyncWidgetProvider.updateAllWidgets(context)
                                            } catch (_: Exception) {
                                            }
                                        }
                                    } catch (_: Exception) {
                                    }
                                }
                            }

                            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                                // binary = Mac screen cast frames only
                                val raw = bytes.toByteArray()
                                val plain = currentSymmetricKey?.let { CryptoUtil.decryptBytes(raw, it) } ?: if (currentSymmetricKey == null) raw else null
                                if (plain != null) com.sameerasw.airsync.cast.CastManager.onBinaryFrame(plain)
                            }

                            override fun onMessage(webSocket: WebSocket, text: String) {
                                Log.d(TAG, "RAW WebSocket message received: ${text.take(120)}...")
                                val decryptedMessage = currentSymmetricKey?.let { key ->
                                    val decrypted = CryptoUtil.decryptMessage(text, key)
                                    if (decrypted == null) Log.e(
                                        TAG,
                                        "FAILED TO DECRYPT WebSocket message!"
                                    )
                                    decrypted
                                } ?: text

                                // Mac screen cast frames: straight to the decoder, no logging, no sync-time write, no listeners
                                if (decryptedMessage.contains("\"type\":\"castFrame\"")) {
                                    try {
                                        com.sameerasw.airsync.cast.CastManager.onFrame(
                                            org.json.JSONObject(decryptedMessage).getJSONObject("data")
                                        )
                                    } catch (_: Exception) {
                                    }
                                    return
                                }

                                if (!handshakeCompleted.get()) {
                                    val handshakeOk = try {
                                        val json = org.json.JSONObject(decryptedMessage)
                                        json.optString("type") == "macInfo"
                                    } catch (_: Exception) {
                                        false
                                    }
                                    if (handshakeOk) {
                                        handshakeCompleted.set(true)
                                        try {
                                            AirSyncWidgetProvider.updateAllWidgets(context)
                                        } catch (_: Exception) {
                                        }
                                        updateConnectedStatus(true)
                                        isConnecting.set(false)
                                        handshakeTimeoutJob?.cancel()
                                        CoroutineScope(Dispatchers.IO).launch {
                                             try {
                                                 val ds =
                                                     com.sameerasw.airsync.data.local.DataStoreManager.getInstance(
                                                         context
                                                     )
                                                 ds.setUserManuallyDisconnected(false)
                                                 val lastDevice = ds.getLastConnectedDevice().first()
                                                 com.sameerasw.airsync.service.AirSyncService.start(
                                                     context,
                                                     lastDevice?.name
                                                 )
                                             } catch (e: Exception) {
                                                 Log.e(
                                                     TAG,
                                                     "Error starting AirSyncService: ${e.message}"
                                                 )
                                             }
                                         }
                                        try {
                                            SyncManager.startPeriodicSync(context)
                                        } catch (_: Exception) {
                                        }

                                        onConnectionStatusChanged?.invoke(true)
                                        notifyConnectionStatusListeners(true)
                                        cancelAutoReconnect()
                                        try {
                                            AirSyncWidgetProvider.updateAllWidgets(context)
                                        } catch (_: Exception) {
                                        }
                                    }
                                }

                                WebSocketMessageHandler.handleIncomingMessage(
                                    context,
                                    decryptedMessage
                                )
                                updateLastSyncTime(context)
                                onMessageReceived?.invoke(decryptedMessage)
                            }

                            override fun onClosing(
                                webSocket: WebSocket,
                                code: Int,
                                reason: String
                            ) {
                                if (webSocket == WebSocketUtil.webSocket) {
                                    if (code != 1000 || reason != "Manual disconnection") {
                                        if (com.sameerasw.airsync.AirSyncApp.isAppForeground()) {
                                            CoroutineScope(Dispatchers.Main).launch {
                                                val msg =
                                                    reason.ifEmpty { "Unknown Server Disconnect" }
                                                android.widget.Toast.makeText(
                                                    context,
                                                    "Disconnected: $msg",
                                                    android.widget.Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    }
                                    updateConnectedStatus(false)
                                    isSocketOpen.set(false)
                                    isConnecting.set(false)
                                    handshakeCompleted.set(false)
                                    handshakeTimeoutJob?.cancel()
                                    currentIpAddress = null
                                    try {
                                        ServiceManager.updateServiceState(context)
                                    } catch (_: Exception) {
                                    }
                                    try {
                                        com.sameerasw.airsync.service.MacMediaPlayerService.stopMacMedia(
                                            context
                                        )
                                        com.sameerasw.airsync.utils.MacDeviceStatusManager.cleanup(
                                            context
                                        )
                                    } catch (_: Exception) {
                                    }
                                    onConnectionStatusChanged?.invoke(false)
                                    notifyConnectionStatusListeners(false)

                                    // Only auto-reconnect if it wasn't a manual close
                                    if (code != 1000 || reason != "Manual disconnection") {
                                        tryStartAutoReconnect(context)
                                    }

                                    try {
                                        AirSyncWidgetProvider.updateAllWidgets(context)
                                    } catch (_: Exception) {
                                    }
                                }
                            }

                            override fun onFailure(
                                webSocket: WebSocket,
                                t: Throwable,
                                response: Response?
                            ) {
                                val totalToTry = ipList.size
                                val failedCount = failedAttempts.incrementAndGet()
                                val wasActive = webSocket == WebSocketUtil.webSocket
                                val isFinalManualAttempt =
                                    manualAttempt && !connectionStarted.get() && failedCount >= totalToTry

                                if (wasActive || isFinalManualAttempt) {
                                    if (manualAttempt || isSocketOpen.get()) {
                                        if (com.sameerasw.airsync.AirSyncApp.isAppForeground()) {
                                            CoroutineScope(Dispatchers.Main).launch {
                                                val msg = when (t) {
                                                    is java.net.ConnectException -> "Connection Refused (Is AirSync Mac running?)"
                                                    is java.net.SocketTimeoutException -> "Could not discover your mac"
                                                    is java.net.UnknownHostException -> "Could not reach your mac"
                                                    is java.io.EOFException, is java.net.SocketException -> "Lost connection to your mac"
                                                    else -> t.message ?: "Unknown connection error"
                                                }
                                                android.widget.Toast.makeText(
                                                    context,
                                                    "AirSync: $msg",
                                                    android.widget.Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    }
                                    updateConnectedStatus(false)
                                    isConnecting.set(false)
                                    isSocketOpen.set(false)
                                    handshakeCompleted.set(false)
                                    handshakeTimeoutJob?.cancel()
                                    connectionAttemptJob?.cancel()
                                    currentIpAddress = null
                                    try {
                                        ServiceManager.updateServiceState(context)
                                    } catch (_: Exception) {
                                    }
                                    try {
                                        com.sameerasw.airsync.service.MacMediaPlayerService.stopMacMedia(
                                            context
                                        )
                                        com.sameerasw.airsync.utils.MacDeviceStatusManager.cleanup(
                                            context
                                        )
                                    } catch (_: Exception) {
                                    }
                                    onConnectionStatusChanged?.invoke(false)
                                    notifyConnectionStatusListeners(false)

                                    // Check manual disconnect flag before auto-reconnecting on failure
                                    CoroutineScope(Dispatchers.IO).launch {
                                        try {
                                            val ds =
                                                com.sameerasw.airsync.data.local.DataStoreManager.getInstance(
                                                    context
                                                )
                                            val manual = ds.getUserManuallyDisconnected().first()
                                            if (!manual) {
                                                tryStartAutoReconnect(context)
                                            }
                                        } catch (_: Exception) {
                                            tryStartAutoReconnect(context)
                                        }
                                    }

                                    try {
                                        AirSyncWidgetProvider.updateAllWidgets(context)
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                        }
                        perAttemptClient.newWebSocket(request, listener)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create WebSocket: ${e.message}")
                isConnecting.set(false)
                handshakeCompleted.set(false)
                onConnectionStatusChanged?.invoke(false)
            }
        }
    }

    private suspend fun isLocalNetwork(context: Context, ipAddress: String): Boolean {
        // Check if expand networking is enabled - if so, allow all IPs
        val ds = com.sameerasw.airsync.data.local.DataStoreManager(context)
        val expandNetworkingEnabled = ds.getExpandNetworkingEnabled().first()
        if (expandNetworkingEnabled) {
            return true
        }

        // Handle IPv6 address checks
        if (ipAddress.contains(":")) {
            // Check for IPv6 localhost (::1) or Link-local (fe80::)
            val cleanIp = ipAddress.lowercase().trim().removeSurrounding("[", "]").substringBefore("%")
            if (cleanIp == "::1" || cleanIp.startsWith("fe80:")) {
                return true
            }
            // Other common local/unique-local IPv6 prefixes (fc00::/7)
            if (cleanIp.startsWith("fc") || cleanIp.startsWith("fd")) {
                return true
            }
            return false
        }

        // Check standard private IP ranges (RFC 1918) and Carrier-Grade NAT (Tailscale/VPNs)
        if (ipAddress.startsWith("192.168.") || ipAddress.startsWith("10.") || ipAddress.startsWith(
                "100."
            )
        ) {
            return true
        }
        // Check 172.16.0.0 to 172.31.255.255 range
        if (ipAddress.startsWith("172.")) {
            val parts = ipAddress.split(".")
            if (parts.size >= 2) {
                val secondOctet = parts[1].toIntOrNull()
                if (secondOctet != null && secondOctet in 16..31) {
                    return true
                }
            }
        }
        // Check localhost
        if (ipAddress == "127.0.0.1" || ipAddress == "localhost") {
            return true
        }
        return false
    }

    /**
     * Sends a text message over the WebSocket connection.
     * Encrypts the message if a symmetric key is active.
     *
     * @param message The raw JSON message string to send.
     * @return True if the message was enqueued, false if not connected.
     */
    fun sendMessage(message: String): Boolean {
        // Allow sending as soon as the socket is open (even before handshake completes)
        if (isSocketOpen.get() && webSocket != null) {
            Log.d(TAG, "Sending message via WebSocket: ${message.take(300)}")
            val messageToSend = currentSymmetricKey?.let { key ->
                CryptoUtil.encryptMessage(message, key)
            } ?: message

            return webSocket!!.send(messageToSend)
        } else {
            // Fallback to BLE if authenticated
            val ble = com.sameerasw.airsync.AirSyncApp.getBleConnectionManager()
            if (ble != null && ble.isAuthenticated) {
                Log.d(TAG, "WebSocket not connected, falling back to BLE: $message")
                return sendOverBLE(message)
            }

            Log.w(TAG, "Neither WebSocket nor BLE connected, cannot send message")
            return false
        }
    }

    private fun sendOverBLE(message: String): Boolean {
        val ble = com.sameerasw.airsync.AirSyncApp.getBleConnectionManager() ?: return false
        try {
            val json = JSONObject(message)
            val type = json.optString("type")
            val data = json.optJSONObject("data") ?: JSONObject()

            when (type) {
                "notificationAction" -> {
                    val pkg = data.optString("package")
                    val actionId = data.optString("actionId")
                    val payload = "$pkg|$actionId"
                    ble.sendChunkedNotification(BleConstants.CHAR_NOTIFICATION_ACTION, payload)
                    return true
                }

                "mediaControl" -> {
                    val action = data.optString("action")
                    // Protocol: type|action
                    val payload = "media|$action"
                    ble.sendChunkedNotification(BleConstants.CHAR_MAC_CONTROL, payload)
                    return true
                }

                "volumeControl" -> {
                    val action = data.optString("action")
                    // Protocol: type|action
                    val payload = "volume|$action"
                    ble.sendChunkedNotification(BleConstants.CHAR_MAC_CONTROL, payload)
                    return true
                }

                "clipboard", "clipboardUpdate" -> {
                    val content = data.optString("text", data.optString("content"))
                    ble.sendChunkedNotification(BleConstants.CHAR_CLIPBOARD_DATA_NOTIFY, content)
                    return true
                }

                "dismissNotification" -> {
                    val id = data.optString("id")
                    ble.sendChunkedNotification(BleConstants.CHAR_NOTIFICATION_DISMISS_NOTIFY, id)
                    return true
                }

                "remoteControl" -> {
                    val action = data.optString("action")
                    // Filter out high-frequency cursor controls over BLE
                    if (action == "mouse_move" || action == "mouse_click" || action == "mouse_scroll") {
                        return false
                    }
                    // Include value if present (e.g. vol_set needs level)
                    val value = if (data.has("value")) data.opt("value")?.toString() else null
                    val payload = if (value != null) "remote|$action|$value" else "remote|$action"
                    ble.sendChunkedNotification(BleConstants.CHAR_MAC_CONTROL, payload)
                    return true
                }

                "notification" -> {
                    val pkg = data.optString("package")
                    val appName = data.optString("app")
                    val title = data.optString("title")
                    val body = data.optString("body")
                    BleTransportBridge.sendNotification(pkg, appName, title, body)
                    return true
                }

                "status" -> {
                    val battery = data.optJSONObject("battery")
                    if (battery != null) {
                        val level = battery.optInt("level")
                        ble.sendNotification(
                            BleConstants.CHAR_BATTERY_LEVEL,
                            byteArrayOf(level.toByte())
                        )
                    }
                    val music = data.optJSONObject("music")
                    if (music != null) {
                        val audio = AudioInfo(
                            isPlaying = music.optBoolean("isPlaying"),
                            title = music.optString("title"),
                            artist = music.optString("artist"),
                            volume = music.optInt("volume"),
                            isMuted = music.optBoolean("isMuted"),
                            likeStatus = music.optString("likeStatus"),
                            albumArtLite = music.optString("albumArtLite")
                        )
                        BleTransportBridge.sendMediaState(audio)
                    }
                    return true
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error sending over BLE fallback: ${e.message}")
        }
        return false
    }

    /**
     * Disconnects the WebSocket and cleans up resources.
     * Stops related services (AirSyncService, periodic sync) and updates UI state.
     *
     * @param manual True only for a user-initiated disconnect. Persists the manual-disconnect
     * flag and tells the Mac so neither side auto-reconnects. Internal/automatic disconnects
     * (handshake timeout, network change, socket error) must pass false so auto-reconnect can
     * still resume.
     */
    fun disconnect(context: Context? = null, manual: Boolean = false) {
        Log.d(TAG, "Disconnecting WebSocket (manual=$manual)")

        if (manual) {
            sendMessage("{\"type\":\"userDisconnected\",\"data\":{}}")
        }

        updateConnectedStatus(false)
        isConnecting.set(false)
        isSocketOpen.set(false)
        handshakeCompleted.set(false)
        handshakeTimeoutJob?.cancel()
        currentIpAddress = null

        val ctx = context ?: appContext

        if (manual) {
            ctx?.let { c ->
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val ds = com.sameerasw.airsync.data.local.DataStoreManager.getInstance(c)
                        ds.setUserManuallyDisconnected(true)
                    } catch (_: Exception) {
                    }
                }
            }
        }

        webSocket?.close(1000, if (manual) "Manual disconnection" else "Disconnected")
        webSocket = null

        // Transition back to scanning on disconnect
        ctx?.let { c ->
            try {
                ServiceManager.updateServiceState(c)
            } catch (e: Exception) {
                Log.e(TAG, "Error updating service state on disconnect: ${e.message}")
            }
        }

        onConnectionStatusChanged?.invoke(false)

        // Resolve a context for side-effects (try provided one, fall back to appContext)
        // Clear continue browsing notifications if possible
        ctx?.let { c ->
            try {
                NotificationUtil.clearContinueBrowsingNotifications(c)
            } catch (_: Exception) {
            }
        }

        // Notify listeners about the disconnection
        notifyConnectionStatusListeners(false)
        // Stop any auto-reconnect in progress
        cancelAutoReconnect()
        // Stop media player if running
        ctx?.let { c ->
            try {
                com.sameerasw.airsync.service.MacMediaPlayerService.stopMacMedia(c)
            } catch (_: Exception) {
            }
        }

        // Disconnect any active BLE transport connections
        try {
            val bleManager = com.sameerasw.airsync.AirSyncApp.getBleConnectionManager()
            if (manual && bleManager != null && bleManager.isAuthenticated) {
                BleTransportBridge.sendManualDisconnect()
            }
            bleManager?.disconnectAllConnectedDevices()
        } catch (e: Exception) {
            Log.w(TAG, "Error disconnecting BLE devices: ${e.message}")
        }

        // Update widgets to reflect new state
        ctx?.let { c ->
            try {
                AirSyncWidgetProvider.updateAllWidgets(c)
            } catch (_: Exception) {
            }
        }
    }

    fun cleanup() {
        disconnect()

        // Reset sync manager state
        SyncManager.reset()

        client?.dispatcher?.executorService?.shutdown()
        client = null
        currentIpAddress = null
        currentPort = null
        currentSymmetricKey = null
        onConnectionStatusChanged = null
        onMessageReceived = null
        handshakeCompleted.set(false)
        handshakeTimeoutJob?.cancel()
        appContext = null
    }

    fun isWifiConnected(): Boolean {
        return isConnected.get()
    }

    fun isConnected(): Boolean {
        return isConnected.get() || com.sameerasw.airsync.data.ble.BleGattServer.isAnyAuthenticated()
    }

    fun isConnecting(): Boolean {
        return isConnecting.get()
    }

    private val lastSyncTimeCache = java.util.concurrent.atomic.AtomicLong(0L)

    private fun updateLastSyncTime(context: Context) {
        val now = System.currentTimeMillis()
        // Only update if at least 60 seconds have passed since last write
        if (now - lastSyncTimeCache.get() < 60_000L) {
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                lastSyncTimeCache.set(now)
                val dataStoreManager = com.sameerasw.airsync.data.local.DataStoreManager(context)
                dataStoreManager.updateLastSyncTime(now)
            } catch (e: Exception) {
                Log.e(TAG, "Error updating last sync time: ${e.message}")
            }
        }
    }

    // Register a global connection status listener
    fun registerConnectionStatusListener(listener: (Boolean) -> Unit) {
        connectionStatusListeners.add(listener)
    }

    // Unregister a global connection status listener
    fun unregisterConnectionStatusListener(listener: (Boolean) -> Unit) {
        connectionStatusListeners.remove(listener)
    }

    // Notify listeners about the connection status
    private fun notifyConnectionStatusListeners(isConnected: Boolean) {
        connectionStatusListeners.forEach { listener ->
            listener(isConnected)
        }
    }

    // Public API to cancel auto reconnect (from Stop action)
    fun cancelAutoReconnect() {
        autoReconnectActive.set(false)
        autoReconnectJob?.cancel()
        autoReconnectJob = null
        autoReconnectAttempts = 0
        autoReconnectStartTime = 0L
        if (!isConnected.get()) {
            releaseWifiLock()
        }
        notifyConnectionStatusListeners(false)
    }

    fun isAutoReconnecting(): Boolean = autoReconnectActive.get()

    fun stopAutoReconnect(context: Context) {
        cancelAutoReconnect()
    }

    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    private fun acquireWifiLock(context: Context) {
        try {
            if (wifiLock == null) {
                val wm =
                    context.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                wifiLock = wm.createWifiLock(
                    android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                    "AirSync:WifiLock"
                )
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
                Log.d(TAG, "WifiLock acquired")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire WifiLock: ${e.message}")
        }
    }

    private fun releaseWifiLock() {
        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
                Log.d(TAG, "WifiLock released")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to release WifiLock: ${e.message}")
        }
    }

    /**
     * Internal logic to attempt auto-reconnection to the last known device.
     * Uses a dual strategy: proactive exponential backoff AND discovery-triggered.
     */
    private fun tryStartAutoReconnect(context: Context) {
        if (autoReconnectActive.get()) return // already running
        autoReconnectActive.set(true)
        autoReconnectStartTime = System.currentTimeMillis()
        if (!com.sameerasw.airsync.data.ble.BleGattServer.isAnyAuthenticated()) {
            notifyConnectionStatusListeners(false)
        }
        Log.d(TAG, "Starting Smart Auto-Reconnect strategy")

        autoReconnectJob?.cancel()
        autoReconnectJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                val ds = com.sameerasw.airsync.data.local.DataStoreManager.getInstance(context)

                // 1. Retry Loop (Try last known IPs immediately and periodically)
                launch {
                    var backoffMs = 2000L
                    var failedStreak = 0
                    while (autoReconnectActive.get() && !isConnected()) {
                        val manual = ds.getUserManuallyDisconnected().first()
                        val autoEnabled = ds.getAutoReconnectEnabled().first()

                        if (manual || !autoEnabled) {
                            Log.d(
                                TAG,
                                "Auto-reconnect cancelled: manual=$manual, enabled=$autoEnabled"
                            )
                            cancelAutoReconnect()
                            break
                        }

                        // Check network capabilities before attempting Wi-Fi socket reconnect
                        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                        val activeNetwork = cm?.activeNetwork
                        val caps = cm?.getNetworkCapabilities(activeNetwork)
                        val hasWifiOrVpn = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true ||
                                caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true ||
                                caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) == true

                        val expandNetworking = ds.getExpandNetworkingEnabled().first()
                        val canAttemptWifiSocket = hasWifiOrVpn || expandNetworking

                        if (!isConnecting.get() && canAttemptWifiSocket) {
                            val last = ds.getLastConnectedDevice().first()
                            if (last != null) {
                                val all = ds.getAllNetworkDeviceConnections().first()
                                val targetConnection =
                                    all.firstOrNull { it.deviceName == last.name }

                                if (targetConnection != null) {
                                    val ips = withWiredFirst(
                                        context,
                                        targetConnection.networkConnections.values.joinToString(",")
                                    )
                                    val port = targetConnection.port.toIntOrNull() ?: 6996

                                    acquireWifiLock(context)
                                    Log.d(
                                        TAG,
                                        "Proactive retry to $ips:$port (backoff: ${backoffMs}ms)"
                                    )
                                    connect(
                                        context = context,
                                        ipAddress = ips,
                                        port = port,
                                        symmetricKey = targetConnection.symmetricKey,
                                        manualAttempt = false,
                                        onConnectionStatus = { connected ->
                                            if (connected) {
                                                cancelAutoReconnect()
                                            } else {
                                                releaseWifiLock()
                                            }
                                        }
                                    )
                                }
                            }
                        } else {
                            releaseWifiLock()
                        }

                        delay(backoffMs)
                        failedStreak++
                        // Exponential backoff capped at 30 seconds after extended failures
                        val maxCap = if (failedStreak > 10) 30_000L else 10_000L
                        backoffMs = (backoffMs * 1.5).toLong().coerceAtMost(maxCap)
                    }
                }

                // 2. Discovery Monitoring (Listen for presence packets in case IP changed)
                DiscoveryOrchestrator.discoveredDevices.collect { discoveredList ->
                    if (!autoReconnectActive.get() || isConnected() || isConnecting.get()) return@collect

                    val last = ds.getLastConnectedDevice().first() ?: return@collect

                    // Match by name within the discovery list
                    val discoveryMatch = discoveredList.find { it.name == last.name }
                    if (discoveryMatch != null) {
                        Log.d(TAG, "Discovery-triggered reconnect for: ${discoveryMatch.name}")

                        val all = ds.getAllNetworkDeviceConnections().first()
                        val targetConnection = all.firstOrNull { it.deviceName == last.name }

                        if (targetConnection != null) {
                            val ips = withWiredFirst(context, discoveryMatch.ips.joinToString(","))
                            val port = targetConnection.port.toIntOrNull() ?: 6996

                            connect(
                                context = context,
                                ipAddress = ips,
                                port = port,
                                symmetricKey = targetConnection.symmetricKey,
                                manualAttempt = false,
                                onConnectionStatus = { connected ->
                                    if (connected) {
                                        cancelAutoReconnect()
                                    }
                                }
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in smart auto-reconnect: ${e.message}")
                releaseWifiLock()
            }
        }
    }

    // Public wrapper to request auto-reconnect from app logic (e.g., network changes)
    fun requestAutoReconnect(context: Context) {
        // Only if not already connected or connecting
        if (isConnected() || isConnecting.get()) return
        tryStartAutoReconnect(context)
    }
}
