package com.sameerasw.airsync.data.ble

import android.content.Context
import android.util.Log
import com.sameerasw.airsync.data.local.DataStoreManager
import com.sameerasw.airsync.utils.WebSocketUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.sameerasw.airsync.utils.MacDeviceStatusManager
import com.sameerasw.airsync.widget.AirSyncWidgetProvider
import java.util.UUID

class BleConnectionManager(private val context: Context) {
    companion object {
        private const val TAG = "BleConnectionManager"
    }

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val dataStoreManager = DataStoreManager(context)
    private var bleServer: BleGattServer? = null

    private var isBleEnabled = false
    private var lastRegularConnection = false
    private var lastManuallyDisconnected = false
    private var lastPaused = false
    private var adapterReceiver: BroadcastReceiver? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val _serverFlow = kotlinx.coroutines.flow.MutableStateFlow<BleGattServer?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val connectionState = _serverFlow.flatMapLatest { server ->
        server?.connectionState
            ?: kotlinx.coroutines.flow.MutableStateFlow(BleGattServer.BleConnectionState.DISCONNECTED)
    }

    fun start() {
        if (bleServer == null) {
            bleServer = BleGattServer(context)
            _serverFlow.value = bleServer
            BleTransportBridge.initialize(bleServer!!)
        }
        registerAdapterReceiver()

        scope.launch {
            var wasAuthenticated = false
            connectionState.collect { state ->
                val authenticated = state == BleGattServer.BleConnectionState.AUTHENTICATED
                try {
                    AirSyncWidgetProvider.updateAllWidgets(context)
                } catch (_: Exception) {
                }
                if (wasAuthenticated && !authenticated && !WebSocketUtil.isWifiConnected()) {
                    MacDeviceStatusManager.cleanup(context)
                }
                wasAuthenticated = authenticated
            }
        }

        scope.launch {
            combine(
                dataStoreManager.getBleSyncEnabled(),
                dataStoreManager.getUserManuallyDisconnected(),
                dataStoreManager.isAppPaused(),
                WebSocketUtil.connectionState
            ) { enabled, manuallyDisconnected, isPaused, wsConnected ->
                data class BleInputs(val enabled: Boolean, val manuallyDisconnected: Boolean, val isPaused: Boolean, val wsConnected: Boolean)
                BleInputs(enabled, manuallyDisconnected, isPaused, wsConnected)
            }.collectLatest { inputs ->
                isBleEnabled = inputs.enabled
                lastRegularConnection = inputs.wsConnected
                lastManuallyDisconnected = inputs.manuallyDisconnected
                lastPaused = inputs.isPaused
                updateBleState(
                    regularConnectionActive = inputs.wsConnected,
                    manuallyDisconnected = inputs.manuallyDisconnected,
                    isPaused = inputs.isPaused
                )
            }
        }
    }

    private fun updateBleState(regularConnectionActive: Boolean, manuallyDisconnected: Boolean, isPaused: Boolean = false) {
        if (isPaused || !isBleEnabled) {
            Log.d(TAG, "BLE paused or disabled in settings, stopping/pausing server")
            if (isPaused || bleServer?.isAuthenticated == true) {
                bleServer?.disconnectAllConnectedDevices()
            }
            bleServer?.pauseAdvertising()
            return
        }

        if (regularConnectionActive) {
            // Regular Wi-Fi/USB connection is up — pause advertising to save power.
            Log.d(TAG, "Regular connection active — pausing BLE advertising")
            bleServer?.pauseAdvertising()
        } else {
            // No regular connection — ensure server is started and advertising so devices can discover and connect
            Log.d(TAG, "No regular connection — resuming BLE advertising")
            bleServer?.start()
            bleServer?.resumeAdvertising()
        }
    }

    private fun registerAdapterReceiver() {
        if (adapterReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                    BluetoothAdapter.STATE_TURNING_OFF,
                    BluetoothAdapter.STATE_OFF -> bleServer?.onAdapterOff()

                    BluetoothAdapter.STATE_ON -> updateBleState(
                        regularConnectionActive = lastRegularConnection,
                        manuallyDisconnected = lastManuallyDisconnected,
                        isPaused = lastPaused
                    )
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        adapterReceiver = receiver
    }

    fun stop() {
        scope.cancel()
        adapterReceiver?.let {
            try {
                context.unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        adapterReceiver = null
        bleServer?.destroy()
    }

    val isAuthenticated: Boolean
        get() = bleServer?.isAuthenticated ?: false

    fun sendChunkedNotification(characteristicUuid: UUID, payload: String, traceId: String? = null): Boolean =
        bleServer?.sendChunkedNotification(characteristicUuid, payload, traceId) == true

    fun sendNotification(characteristicUuid: UUID, data: ByteArray): Boolean =
        bleServer?.sendNotification(characteristicUuid, data) == true

    fun disconnectAllConnectedDevices() {
        bleServer?.disconnectAllConnectedDevices()
    }

    fun restartServer() {
        Log.d(TAG, "Restarting BLE GATT server...")
        bleServer?.destroy()
        bleServer = BleGattServer(context)
        _serverFlow.value = bleServer
        BleTransportBridge.initialize(bleServer!!)
        if (isBleEnabled) {
            bleServer?.start()
        }
    }
}
