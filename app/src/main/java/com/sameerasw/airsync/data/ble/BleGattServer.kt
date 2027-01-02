package com.sameerasw.airsync.data.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import com.sameerasw.airsync.data.local.DataStoreManager
import com.sameerasw.airsync.utils.ClipboardSyncManager
import com.sameerasw.airsync.utils.MacDeviceStatusManager
import com.sameerasw.airsync.utils.NotificationDismissalUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import com.sameerasw.airsync.utils.TimingLog
import android.bluetooth.BluetoothStatusCodes
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

@SuppressLint("MissingPermission")
class BleGattServer(private val context: Context) {
    companion object {
        private const val TAG = "BleGattServer"
        private const val ENCRYPTED_KEY_PREF = "encryptedKeyFingerprint"
        private const val MAX_NOTIFICATION_BYTES = 500
        private const val SERVICE_REFRESH_DELAY_MS = 500L
        private const val CLOCK_PREFIX = "clock|"
        private const val HEARTBEAT_INTERVAL_MS = 15_000L
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val authenticatedFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        fun isAnyAuthenticated(): Boolean = authenticatedFlag.get()
    }

    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter = bluetoothManager.adapter
    private var gattServer: BluetoothGattServer? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val dataStoreManager = DataStoreManager(context)

    private var isBleSyncEnabled = true

    init {
        scope.launch {
            dataStoreManager.getBleSyncEnabled().collect { enabled ->
                isBleSyncEnabled = enabled
            }
        }
    }

    private val _connectionState = MutableStateFlow(BleConnectionState.DISCONNECTED)
    val connectionState = _connectionState.asStateFlow()

    private val connectedDevices = mutableSetOf<BluetoothDevice>()
    private val characteristicQueues = mutableMapOf<UUID, ConcurrentLinkedQueue<Pair<BluetoothDevice, ByteArray>>>()
    private val sendLock = Any()
    private val securityPrefs = context.getSharedPreferences("ble_security", Context.MODE_PRIVATE)
    @Volatile private var authenticatedDevice: BluetoothDevice? = null
    @Volatile private var cipher: BleCipher? = null
    val isEncrypted: Boolean get() = cipher != null
    private val frameBuffers = ConcurrentHashMap<UUID, BleFrameReassembler>()
    @Volatile private var lastInboundAt = 0L
    @Volatile private var generation = 0
    private var servicesReady = false
    private var refreshingService = false
    private val serviceRefresh = BleServiceRefresh()
    private val isSending = mutableMapOf<UUID, Boolean>()
    // Tracks characteristics a client explicitly unsubscribed from via CCCD.
    // Defaults to enabled so bonded clients reusing cached isNotifying=true still receive heartbeats.
    private val unsubscribedNotifyChars = ConcurrentHashMap<String, MutableSet<UUID>>()

    var isAuthenticated = false
        private set
    private var negotiatedMtu = 23
    private var heartbeatJob: Job? = null
    private var isAdvertisingPaused = false

    enum class BleConnectionState {
        DISCONNECTED, ADVERTISING, CONNECTED, AUTHENTICATED
    }

    private val pendingServices = mutableListOf<BluetoothGattService>()

    /**
     * Start the GATT server and begin advertising
     */
    fun start() {
        if (gattServer != null) {
            Log.d(TAG, "BLE GATT Server already starting or started")
            return
        }

        if (!com.sameerasw.airsync.utils.PermissionUtil.isBluetoothPermissionsGranted(context)) {
            Log.e(TAG, "Missing Bluetooth permissions, cannot start BLE transport")
            return
        }

        if (adapter == null || !adapter.isEnabled) {
            Log.e(TAG, "Bluetooth adapter not available or disabled")
            return
        }

        if (!isBleSyncEnabled) {
            Log.d(TAG, "BLE Sync is disabled in settings, skipping start")
            return
        }



        setupGattServer()
    }

    /**
     * Stop the GATT server and advertising
     */
    fun stop() {
        generation++
        val server = gattServer
        gattServer = null
        isAuthenticated = false
        authenticatedFlag.set(false)
        clearSession()
        connectedDevices.clear()
        servicesReady = false
        refreshingService = false
        serviceRefresh.reset()
        isAdvertisingPaused = false
        publishState()

        stopHeartbeat()
        clearQueues()
        pendingChallenges.clear()
        unsubscribedNotifyChars.clear()
        pendingServices.clear()
        try {
            stopAdvertising()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping advertising: ${e.message}")
        }
        currentAdvertiseCallback = null
        try {
            server?.clearServices()
            server?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing GATT server: ${e.message}")
        }
    }

    /**
     * Permanently stop the server and cancel its coroutine scope.
     * Use [stop] when the server instance may be restarted (e.g., Bluetooth adapter toggle).
     */
    fun destroy() {
        stop()
        scope.cancel()
    }

    private fun publishState() {
        _connectionState.value = BleLink.state(
            serverUp = gattServer != null,
            authenticated = isAuthenticated,
            anyConnected = connectedDevices.isNotEmpty(),
            advertising = currentAdvertiseCallback != null,
            paused = isAdvertisingPaused
        )
    }

    private fun setupGattServer() {
        val serverGeneration = ++generation
        gattServer = bluetoothManager.openGattServer(context, ServerCallback(serverGeneration))
        servicesReady = false
        serviceRefresh.reset()

        pendingServices.clear()
        pendingServices.addAll(buildServices())

        // Add first service with a small delay for stability
        scope.launch(Dispatchers.Main) {
            delay(300)
            if (serverGeneration == generation && pendingServices.isNotEmpty()) {
                val first = pendingServices.removeAt(0)
                gattServer?.addService(first)
            }
        }
    }

    private var currentAdvertiseCallback: AdvertiseCallback? = null

    private fun startAdvertising() {
        if (currentAdvertiseCallback != null) {
            stopAdvertising()
        }

        val advertiser = adapter.bluetoothLeAdvertiser ?: return

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_LOW)
            .build()

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(BleConstants.SERVICE_SYSTEM))
            .build()

        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()

        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                Log.d(TAG, "BLE Advertising started successfully")
                publishState()
            }

            override fun onStartFailure(errorCode: Int) {
                if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) {
                    Log.d(TAG, "BLE Advertising already started, treating as success")
                    publishState()
                } else {
                    Log.e(TAG, "BLE Advertising failed: $errorCode")
                    currentAdvertiseCallback = null
                    publishState()
                }
            }
        }

        currentAdvertiseCallback = callback
        advertiser.startAdvertising(settings, data, scanResponse, callback)
    }

    private fun stopAdvertising() {
        val callback = currentAdvertiseCallback ?: return
        adapter.bluetoothLeAdvertiser?.stopAdvertising(callback)
        currentAdvertiseCallback = null
    }

    /**
     * Stop advertising while keeping the GATT server alive.
     * Existing BLE connections remain active
     */
    fun pauseAdvertising() {
        if (isAdvertisingPaused) return
        Log.d(TAG, "BLE advertising paused (regular connection active)")
        isAdvertisingPaused = true
        stopAdvertising()
        publishState()
    }

    /**
     * Resume advertising after it was paused. No-op if already advertising.
     */
    fun resumeAdvertising() {
        if (!isAdvertisingPaused) return
        if (gattServer == null) return
        if (_connectionState.value == BleConnectionState.DISCONNECTED) return
        Log.d(TAG, "BLE advertising resumed")
        isAdvertisingPaused = false
        startAdvertising()
    }

    private inner class ServerCallback(private val serverGeneration: Int) : BluetoothGattServerCallback() {
        private fun stale(): Boolean = serverGeneration != generation

        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (stale()) return
            Log.d(TAG, "Service added: ${service.uuid}, status: $status")
            if (pendingServices.isNotEmpty()) {
                val next = pendingServices.removeAt(0)
                gattServer?.addService(next)
            } else if (refreshingService) {
                refreshingService = false
                Log.d(TAG, "Services re-added")
            } else {
                Log.d(TAG, "All services added, starting advertising")
                servicesReady = true
                serviceRefresh.servicesRegistered(connectedDevices.map { it.address })
                startAdvertising()
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (stale()) return
            Log.d(
                TAG,
                "onConnectionStateChange: device=${device.address}, status=$status, newState=$newState, bond=${device.bondState}"
            )

            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.d(TAG, "Device connected: ${device.address}")
                connectedDevices.add(device)
                publishState()
                if (serviceRefresh.shouldRefresh(device.address, device.bondState == BluetoothDevice.BOND_BONDED, servicesReady)) {
                    scope.launch(Dispatchers.Main) {
                        delay(SERVICE_REFRESH_DELAY_MS)
                        refreshServices(serverGeneration)
                    }
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Log.d(TAG, "Device disconnected: ${device.address}")
                connectedDevices.remove(device)
                serviceRefresh.disconnected(device.address)
                pendingChallenges.remove(device.address)
                unsubscribedNotifyChars.remove(device.address)
                if (device == authenticatedDevice) {
                    isAuthenticated = false
                    authenticatedFlag.set(false)
                    clearSession()
                    clearQueues()
                    stopHeartbeat()
                }
                publishState()
                if (connectedDevices.isEmpty()) {
                    if (gattServer != null) {
                        if (isBleSyncEnabled) {
                            if (!isAdvertisingPaused) {
                                startAdvertising()
                            }
                        } else {
                            Log.d(TAG, "BLE Sync is disabled, stopping server")
                            stop()
                        }
                    }
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            if (stale()) return
            Log.d(TAG, "MTU changed for ${device.address}: $mtu")
            negotiatedMtu = mtu
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (stale()) return
            if (characteristic.uuid == BleConstants.CHAR_PROTOCOL_VERSION) {
                gattServer?.sendResponse(
                    device,
                    requestId,
                    BluetoothGatt.GATT_SUCCESS,
                    0,
                    byteArrayOf(BleConstants.PROTOCOL_VERSION.toByte())
                )
            } else {
                gattServer?.sendResponse(
                    device,
                    requestId,
                    BluetoothGatt.GATT_READ_NOT_PERMITTED,
                    0,
                    null
                )
            }
        }

        private val chunkBuffers = mutableMapOf<UUID, MutableMap<Int, ByteArray>>()

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            if (stale()) return
            Log.d(TAG, "Write request for ${characteristic.uuid}, length: ${value.size}")

            if (characteristic.uuid != BleConstants.CHAR_AUTH_TOKEN && (!isAuthenticated || device != authenticatedDevice)) {
                Log.w(
                    TAG,
                    "Blocked unauthorized write request to ${characteristic.uuid} from ${device.address}"
                )
                if (responseNeeded) {
                    gattServer?.sendResponse(
                        device,
                        requestId,
                        BluetoothGatt.GATT_WRITE_NOT_PERMITTED,
                        offset,
                        null
                    )
                }
                return
            }

            if (device == authenticatedDevice) lastInboundAt = System.currentTimeMillis()
            val sessionCipher = cipher
            if (sessionCipher != null && characteristic.uuid != BleConstants.CHAR_AUTH_TOKEN) {
                handleSealedWrite(sessionCipher, characteristic.uuid, value)
                if (responseNeeded) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                }
                return
            }

            when (characteristic.uuid) {
                BleConstants.CHAR_AUTH_TOKEN -> handleAuthRequest(device, value)
                BleConstants.CHAR_MAC_BATTERY -> handleMacBattery(value)
                BleConstants.CHAR_NOTIFICATION_ACTION -> handleChunkedWrite(
                    characteristic.uuid,
                    value
                ) { handleNotificationAction(it.toByteArray(Charsets.UTF_8)) }

                BleConstants.CHAR_MEDIA_CONTROL -> handleChunkedWrite(
                    characteristic.uuid,
                    value
                ) { handleMediaControl(it.toByteArray(Charsets.UTF_8)) }

                BleConstants.CHAR_MAC_MEDIA_STATE -> handleChunkedWrite(
                    characteristic.uuid,
                    value
                ) { handleMacMediaState(it) }

                BleConstants.CHAR_CLIPBOARD_DATA_WRITE -> handleChunkedWrite(
                    characteristic.uuid,
                    value
                ) {
                    Log.d(TAG, "Received clipboard from Mac via BLE: ${it.take(50)}")
                    ClipboardSyncManager.handleClipboardUpdate(context, it)
                }

                BleConstants.CHAR_DEVICE_NAME -> handleChunkedWrite(characteristic.uuid, value) {
                    Log.d(TAG, "Received Mac Device Name: $it")
                    // Update Mac name in status manager
                    MacDeviceStatusManager.updateMacStatus(context, name = it)
                }

                BleConstants.CHAR_NOTIFICATION_DISMISS -> handleChunkedWrite(
                    characteristic.uuid,
                    value
                ) { handleNotificationDismiss(it) }

                else -> Log.w(TAG, "Unknown characteristic write: ${characteristic.uuid}")
            }

            if (responseNeeded) {
                gattServer?.sendResponse(
                    device,
                    requestId,
                    BluetoothGatt.GATT_SUCCESS,
                    offset,
                    value
                )
            }
        }

        private fun handleSealedWrite(sessionCipher: BleCipher, uuid: UUID, value: ByteArray) {
            val frame = frameBuffers.getOrPut(uuid) { BleFrameReassembler() }.add(value) ?: return
            val plain = sessionCipher.open(frame, uuid) ?: run {
                Log.w(TAG, "Dropping BLE frame on $uuid: failed to open")
                return
            }
            val receivedAt = System.currentTimeMillis()
            val bleKey = "${sessionCipher.traceLabel}:${BleCipher.seqOf(frame)}"
            if (uuid == BleConstants.CHAR_CLIPBOARD_DATA_WRITE) {
                TimingLog.event("t2", "clipboard", "mac_to_phone", "ble", bleKey = bleKey, size = plain.size)
            }
            val text = String(plain, Charsets.UTF_8)
            when (uuid) {
                BleConstants.CHAR_MAC_BATTERY -> handleMacBattery(plain)
                BleConstants.CHAR_NOTIFICATION_ACTION -> handleNotificationAction(plain)
                BleConstants.CHAR_MEDIA_CONTROL -> if (text.startsWith(CLOCK_PREFIX)) answerClock(text, receivedAt) else handleMediaControl(plain)
                BleConstants.CHAR_MAC_MEDIA_STATE -> handleMacMediaState(text)
                BleConstants.CHAR_CLIPBOARD_DATA_WRITE -> {
                    ClipboardSyncManager.handleClipboardUpdate(context, text)
                    TimingLog.event("t3_written", "clipboard", "mac_to_phone", "ble", bleKey = bleKey, size = plain.size)
                }
                BleConstants.CHAR_DEVICE_NAME -> MacDeviceStatusManager.updateMacStatus(context, name = text)
                BleConstants.CHAR_NOTIFICATION_DISMISS -> handleNotificationDismiss(text)
                else -> Log.w(TAG, "Unknown characteristic write: $uuid")
            }
        }

        private fun handleChunkedWrite(uuid: UUID, value: ByteArray, onComplete: (String) -> Unit) {
            val header = BleChunkUtil.parseHeader(value)
            if (header == null) {
                // Not chunked or invalid header - maybe small payload?
                // For now, assume everything to these characteristics is chunked.
                return
            }
            val (current, total) = header
            val payload = BleChunkUtil.getPayload(value)

            val buffer = chunkBuffers.getOrPut(uuid) { mutableMapOf() }
            buffer[current] = payload

            if (buffer.size == total) {
                val completePayload = BleChunkUtil.reassemble(buffer)
                chunkBuffers.remove(uuid)
                onComplete(completePayload)
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor
        ) {
            if (stale()) return
            Log.d(TAG, "Descriptor read request: ${descriptor.uuid}")
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            if (stale()) return
            Log.d(
                TAG,
                "Descriptor write request: ${descriptor.uuid}, value: ${value.contentToString()}"
            )
            if (descriptor.uuid == CCCD_UUID) {
                val charUuid = descriptor.characteristic?.uuid
                if (charUuid != null) {
                    when {
                        value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) -> {
                            unsubscribedNotifyChars
                                .getOrPut(device.address) { ConcurrentHashMap.newKeySet() }
                                .add(charUuid)
                        }
                        value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ||
                            value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE) -> {
                            unsubscribedNotifyChars[device.address]?.remove(charUuid)
                        }
                    }
                }
            }
            if (responseNeeded) {
                gattServer?.sendResponse(
                    device,
                    requestId,
                    BluetoothGatt.GATT_SUCCESS,
                    offset,
                    value
                )
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            if (stale()) return
            // This is crucial for sequential chunk sending
            processNextInQueues()
        }
    }

    private data class Challenge(val clientNonce: ByteArray, val serverNonce: ByteArray, val version: Int)

    private val pendingChallenges = ConcurrentHashMap<String, Challenge>()

    private fun rejectAuth(device: BluetoothDevice) {
        pendingChallenges.remove(device.address)
        sendNotification(BleConstants.CHAR_AUTH_RESULT, byteArrayOf(BleConstants.AUTH_FAILED), device)
    }

    private fun clearSession() {
        authenticatedDevice = null
        cipher = null
        frameBuffers.clear()
    }

    private fun clearQueues() {
        synchronized(sendLock) {
            characteristicQueues.values.forEach { it.clear() }
            isSending.clear()
        }
    }

    fun onAdapterOff() {
        Log.i(TAG, "Bluetooth turned off, dropping BLE state")
        stop()
    }

    private fun refreshServices(serverGeneration: Int) {
        if (serverGeneration != generation || refreshingService || !servicesReady) return
        val server = gattServer ?: return
        Log.d(TAG, "Re-adding all services so connected devices drop cached handles")
        refreshingService = true
        try {
            server.services.toList().forEach { server.removeService(it) }
            pendingServices.clear()
            pendingServices.addAll(buildServices())
            server.addService(pendingServices.removeAt(0))
        } catch (e: Exception) {
            refreshingService = false
            Log.w(TAG, "Service refresh failed: ${e.message}")
        }
    }

    private fun buildServices(): List<BluetoothGattService> {
        val services = mutableListOf<BluetoothGattService>()

        // System Service
        val systemService = BluetoothGattService(
            BleConstants.SERVICE_SYSTEM,
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        systemService.addCharacteristic(createReadCharacteristic(BleConstants.CHAR_PROTOCOL_VERSION))
        systemService.addCharacteristic(createWriteCharacteristic(BleConstants.CHAR_AUTH_TOKEN))
        systemService.addCharacteristic(createNotifyCharacteristic(BleConstants.CHAR_AUTH_RESULT))
        systemService.addCharacteristic(createNotifyCharacteristic(BleConstants.CHAR_BATTERY_LEVEL))
        systemService.addCharacteristic(createWriteCharacteristic(BleConstants.CHAR_MAC_BATTERY))
        systemService.addCharacteristic(createNotifyCharacteristic(BleConstants.CHAR_SYSTEM_STATE))
        systemService.addCharacteristic(createNotifyCharacteristic(BleConstants.CHAR_MAC_CONTROL))
        systemService.addCharacteristic(createNotifyCharacteristic(BleConstants.CHAR_DEVICE_NAME))
        services.add(systemService)

        // Notifications Service
        val notifService = BluetoothGattService(
            BleConstants.SERVICE_NOTIFICATIONS,
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        notifService.addCharacteristic(createNotifyCharacteristic(BleConstants.CHAR_NOTIFICATION_DATA))
        notifService.addCharacteristic(createWriteCharacteristic(BleConstants.CHAR_NOTIFICATION_ACTION))
        notifService.addCharacteristic(createWriteCharacteristic(BleConstants.CHAR_NOTIFICATION_DISMISS))
        notifService.addCharacteristic(createNotifyCharacteristic(BleConstants.CHAR_NOTIFICATION_DISMISS_NOTIFY))
        services.add(notifService)

        // Media Service
        val mediaService = BluetoothGattService(
            BleConstants.SERVICE_MEDIA,
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        mediaService.addCharacteristic(createNotifyCharacteristic(BleConstants.CHAR_MEDIA_STATE))
        mediaService.addCharacteristic(createWriteCharacteristic(BleConstants.CHAR_MEDIA_CONTROL))
        mediaService.addCharacteristic(createWriteCharacteristic(BleConstants.CHAR_MAC_MEDIA_STATE))
        services.add(mediaService)

        // Clipboard Service
        services.add(clipboardService())

        return services
    }

    private fun clipboardService(): BluetoothGattService =
        BluetoothGattService(BleConstants.SERVICE_CLIPBOARD, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(createNotifyCharacteristic(BleConstants.CHAR_CLIPBOARD_DATA_NOTIFY))
            addCharacteristic(createWriteCharacteristic(BleConstants.CHAR_CLIPBOARD_DATA_WRITE))
        }

    private fun dropSession(reason: String) {
        val device = authenticatedDevice ?: return
        Log.w(TAG, "Dropping BLE session: $reason")
        isAuthenticated = false
        authenticatedFlag.set(false)
        clearSession()
        clearQueues()
        stopHeartbeat()
        try {
            gattServer?.cancelConnection(device)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cancel connection: ${e.message}")
        }
        connectedDevices.remove(device)
        publishState()
        if (gattServer != null && isBleSyncEnabled && !isAdvertisingPaused) startAdvertising()
    }

    private fun checkLink() {
        val device = authenticatedDevice ?: return
        val connected = try {
            bluetoothManager.getConnectedDevices(BluetoothProfile.GATT_SERVER).contains(device)
        } catch (_: Exception) {
            false
        }
        BleLink.staleReason(
            adapterOn = adapter?.isEnabled == true,
            deviceConnected = connected,
            encrypted = cipher != null,
            lastInboundAt = lastInboundAt,
            now = System.currentTimeMillis()
        )?.let { dropSession(it) }
    }

    private fun handleAuthRequest(device: BluetoothDevice, value: ByteArray) {
        scope.launch {
            val storedKey = dataStoreManager.getLastConnectedDevice().first()?.symmetricKey
            if (storedKey == null) {
                Log.w(TAG, "BLE Auth Failed! No symmetric key found for last connected device.")
                rejectAuth(device)
                return@launch
            }
            val token = BleTransportBridge.deriveAuthToken(storedKey)
            val keyBytes = try {
                Base64.getDecoder().decode(storedKey)
            } catch (_: IllegalArgumentException) {
                rejectAuth(device)
                return@launch
            }
            val keyFingerprint = BleCipher.fingerprint(keyBytes)
            val nonceBytes = BleConstants.AUTH_NONCE_BYTES
            val proofBytes = BleConstants.AUTH_PROOF_BYTES
            val helloVersion = value.firstOrNull()?.let { BleAuthPolicy.versionFor(it) }

            when {
                value.size == 1 + nonceBytes && helloVersion != null -> {
                    if (!BleAuthPolicy.acceptsHello(helloVersion, securityPrefs.getString(ENCRYPTED_KEY_PREF, null), keyFingerprint)) {
                        Log.w(TAG, "BLE Auth Failed! Plain Bluetooth refused for a pairing that used encryption.")
                        rejectAuth(device)
                        return@launch
                    }
                    val clientNonce = value.copyOfRange(1, value.size)
                    val serverNonce = ByteArray(nonceBytes).also { java.security.SecureRandom().nextBytes(it) }
                    pendingChallenges[device.address] = Challenge(clientNonce, serverNonce, helloVersion)
                    sendNotification(
                        BleConstants.CHAR_AUTH_RESULT,
                        byteArrayOf(value[0]) + serverNonce,
                        device
                    )
                }

                value.size == 1 + proofBytes && value[0] == BleConstants.AUTH_PROOF -> {
                    val challenge = pendingChallenges.remove(device.address) ?: run {
                        rejectAuth(device)
                        return@launch
                    }
                    val (clientNonce, serverNonce, version) = challenge
                    val expected = BleAuthPolicy.proof('C', version, token, clientNonce, serverNonce)
                    if (java.security.MessageDigest.isEqual(expected, value.copyOfRange(1, value.size))) {
                        val serverProof = BleAuthPolicy.proof('S', version, token, clientNonce, serverNonce)
                        val sessionCipher = if (version >= BleAuthPolicy.ENCRYPTED_VERSION) {
                            BleCipher(keyBytes, clientNonce, serverNonce)
                        } else null
                        onAuthenticated(device, byteArrayOf(BleConstants.AUTH_SUCCESS) + serverProof, sessionCipher)
                        if (sessionCipher != null) {
                            securityPrefs.edit().putString(ENCRYPTED_KEY_PREF, keyFingerprint).apply()
                        }
                    } else {
                        Log.w(TAG, "BLE Auth Failed! Proof mismatch.")
                        rejectAuth(device)
                    }
                }

                else -> {
                    Log.w(TAG, "BLE Auth Failed! Unrecognised or wrong credentials.")
                    rejectAuth(device)
                }
            }
        }
    }

    private suspend fun onAuthenticated(device: BluetoothDevice, result: ByteArray, sessionCipher: BleCipher?) {
        Log.i(TAG, "BLE Auth Success!")
        serviceRefresh.authenticated(device.address)
        synchronized(sendLock) {
            frameBuffers.clear()
            characteristicQueues.values.forEach { it.clear() }
            isSending.clear()
            cipher = null
            authenticatedDevice = device
            lastInboundAt = System.currentTimeMillis()
            sendNotification(BleConstants.CHAR_AUTH_RESULT, result, device)
            cipher = sessionCipher
        }
        isAuthenticated = true
        authenticatedFlag.set(true)
        publishState()
        BleTransportBridge.sendDeviceName()
        com.sameerasw.airsync.AirSyncApp.getContext()?.let {
            com.sameerasw.airsync.utils.LockStateMonitor.publish(it, force = true)
        }
        dataStoreManager.setUserManuallyDisconnected(false)
        startHeartbeat()
    }

    private fun isNotifyExplicitlyDisabled(device: BluetoothDevice, uuid: UUID): Boolean =
        unsubscribedNotifyChars[device.address]?.contains(uuid) == true

    private fun startHeartbeat() {
        stopHeartbeat()
        heartbeatJob = scope.launch {
            while (isActive && isAuthenticated) {
                delay(HEARTBEAT_INTERVAL_MS)
                checkLink()
                if (!isAuthenticated) break
                val device = authenticatedDevice ?: continue
                if (connectedDevices.contains(device) &&
                    !isNotifyExplicitlyDisabled(device, BleConstants.CHAR_BATTERY_LEVEL)
                ) {
                    val level =
                        com.sameerasw.airsync.utils.DeviceInfoUtil.getBatteryInfo(context).level
                    sendNotification(BleConstants.CHAR_BATTERY_LEVEL, byteArrayOf(level.toByte()), device)
                }
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun handleNotificationDismiss(id: String) {
        Log.d(TAG, "Handling notification dismissal from BLE: $id")
        NotificationDismissalUtil.dismissNotification(id)
    }

    private fun handleMacBattery(value: ByteArray) {
        if (!isAuthenticated) return
        val payload = String(value, Charsets.UTF_8)
        val parts = payload.split(BleConstants.DELIMITER)
        if (parts.size >= 2) {
            val level = parts[0].toIntOrNull() ?: -1
            val isCharging = parts[1] == "1"
            Log.d(TAG, "Received Mac battery level via BLE: $level%, charging: $isCharging")
            MacDeviceStatusManager.updateBatteryStatus(context, level, isCharging)
        } else if (value.size == 1) {
            // Legacy 1-byte fallback
            val level = value[0].toInt() and 0xFF
            MacDeviceStatusManager.updateBatteryStatus(context, level, false)
        }
    }

    private fun handleMacMediaState(payload: String) {
        if (!isAuthenticated) return
        val parts = payload.split(BleConstants.DELIMITER)
        if (parts.size >= 6) {
            val isPlaying = parts[0] == "1"
            val title = parts[1]
            val artist = parts[2]
            val volume = parts[3].toIntOrNull() ?: 0
            val isMuted = parts[4] == "1"
            val likeStatus = parts[5]
            val albumArt = if (parts.size >= 7) parts[6] else null

            Log.d(TAG, "Received Mac media state via BLE: $title by $artist (Playing: $isPlaying)")
            MacDeviceStatusManager.updateMusicStatus(
                context, isPlaying, title, artist, volume, isMuted, likeStatus, albumArt
            )
        }
    }

    private fun handleNotificationAction(value: ByteArray) {
        if (!isAuthenticated) return
        val data = String(value, Charsets.UTF_8)
        BleTransportBridge.handleNotificationAction(data, context)
    }

    private fun handleMediaControl(value: ByteArray) {
        if (!isAuthenticated) return
        val action = String(value, Charsets.UTF_8)
        BleTransportBridge.handleMediaControl(action, context)
    }

    /**
     * Send a notification to all connected devices (with chunking)
     */
    fun sendNotification(characteristicUuid: UUID, data: ByteArray, target: BluetoothDevice? = null): Boolean {
        if (connectedDevices.isEmpty()) return false
        synchronized(sendLock) {
            val device = target ?: authenticatedDevice ?: return false
            val sessionCipher = cipher
            if (sessionCipher != null && characteristicUuid != BleConstants.CHAR_AUTH_RESULT) {
                enqueue(characteristicUuid, device, sealedChunks(sessionCipher, data, characteristicUuid))
            } else {
                enqueue(characteristicUuid, device, listOf(data))
            }
        }
        return true
    }

    fun sendChunkedNotification(characteristicUuid: UUID, payload: String, traceId: String? = null): Boolean {
        if (connectedDevices.isEmpty()) return false
        synchronized(sendLock) {
            val device = authenticatedDevice ?: return false
            val sessionCipher = cipher
            if (sessionCipher != null) {
                val text = if (characteristicUuid == BleConstants.CHAR_NOTIFICATION_DATA) {
                    BleCipher.truncateUtf8(payload, MAX_NOTIFICATION_BYTES - BleCipher.OVERHEAD)
                } else payload
                val plain = text.toByteArray(Charsets.UTF_8)
                val frame = sessionCipher.seal(plain, characteristicUuid)
                enqueue(characteristicUuid, device, BleFrameReassembler.split(frame, negotiatedMtu - 3))
                traceType(characteristicUuid)?.let { type ->
                    TimingLog.sent(type, "ble", traceId, plain.size, "${sessionCipher.traceLabel}:${BleCipher.seqOf(frame)}")
                }
                return true
            }

            // Truncate notification text to conserve BLE bandwidth
            val truncatedPayload = if (characteristicUuid == BleConstants.CHAR_NOTIFICATION_DATA) {
                payload.take(500)
            } else payload

            val mtu = negotiatedMtu
            enqueue(characteristicUuid, device, BleChunkUtil.splitIntoChunks(truncatedPayload, mtu))
        }
        return true
    }

    private fun answerClock(text: String, receivedAt: Long) {
        val t1 = text.removePrefix(CLOCK_PREFIX).toLongOrNull() ?: return
        sendChunkedNotification(BleConstants.CHAR_MAC_CONTROL, "$CLOCK_PREFIX$t1|$receivedAt|${System.currentTimeMillis()}")
    }

    private fun traceType(uuid: UUID): String? = when (uuid) {
        BleConstants.CHAR_NOTIFICATION_DATA -> "notification"
        BleConstants.CHAR_CLIPBOARD_DATA_NOTIFY, BleConstants.CHAR_CLIPBOARD_DATA_WRITE -> "clipboard"
        else -> null
    }

    private fun sealedChunks(sessionCipher: BleCipher, plain: ByteArray, uuid: UUID): List<ByteArray> =
        BleFrameReassembler.split(sessionCipher.seal(plain, uuid), negotiatedMtu - 3)

    private fun enqueue(uuid: UUID, device: BluetoothDevice, packets: List<ByteArray>) {
        val queue = characteristicQueues.getOrPut(uuid) { ConcurrentLinkedQueue() }
        packets.forEach { queue.add(device to it) }

        if (isSending[uuid] != true) {
            processNextInQueue(uuid)
        }
    }

    private fun processNextInQueues() {
        characteristicQueues.keys.forEach { uuid ->
            if (isSending[uuid] == true) {
                isSending[uuid] = false
                processNextInQueue(uuid)
            }
        }
    }

    private fun processNextInQueue(uuid: UUID) {
        val queue = characteristicQueues[uuid] ?: return
        while (true) {
            val (device, data) = queue.poll() ?: run {
                isSending[uuid] = false
                return
            }
            val characteristic = findCharacteristic(uuid)
            if (characteristic == null || device !in connectedDevices) continue
            isSending[uuid] = true
            val accepted = try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    gattServer?.notifyCharacteristicChanged(device, characteristic, false, data) ==
                            BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    characteristic.value = data
                    @Suppress("DEPRECATION")
                    gattServer?.notifyCharacteristicChanged(device, characteristic, false) == true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Notification failed: ${e.message}")
                false
            }
            if (accepted) return
            isSending[uuid] = false
            queue.clear()
            scope.launch { checkLink() }
            return
        }
    }

    private fun findCharacteristic(uuid: UUID): BluetoothGattCharacteristic? {
        gattServer?.services?.forEach { service ->
            service.getCharacteristic(uuid)?.let { return it }
        }
        return null
    }

    private fun createReadCharacteristic(uuid: UUID): BluetoothGattCharacteristic {
        return BluetoothGattCharacteristic(
            uuid,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
    }

    private fun createWriteCharacteristic(uuid: UUID): BluetoothGattCharacteristic {
        return BluetoothGattCharacteristic(
            uuid,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
    }

    private fun createNotifyCharacteristic(uuid: UUID): BluetoothGattCharacteristic {
        val char = BluetoothGattCharacteristic(
            uuid,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        // Add CCCD for notification support
        val configDescriptor = BluetoothGattDescriptor(
            CCCD_UUID,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
        )
        char.addDescriptor(configDescriptor)
        return char
    }

    fun disconnectAllConnectedDevices() {
        Log.d(TAG, "Disconnecting all connected BLE devices manually...")
        val devicesCopy = synchronized(connectedDevices) { connectedDevices.toList() }
        for (device in devicesCopy) {
            try {
                gattServer?.cancelConnection(device)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to cancel connection for ${device.address}: ${e.message}")
            }
        }
        isAuthenticated = false
        authenticatedFlag.set(false)
        clearSession()
        clearQueues()
        stopHeartbeat()
        isAdvertisingPaused = false
        publishState()
        if (gattServer != null && isBleSyncEnabled) {
            startAdvertising()
        }
    }
}
