package com.sameerasw.airsync.utils

import android.content.Context
import android.util.Log
import com.sameerasw.airsync.data.local.DataStoreManager
import com.sameerasw.airsync.service.AirSyncService
import com.sameerasw.airsync.utils.discovery.DiscoveryOrchestrator
import kotlinx.coroutines.flow.first

object SyncControl {
    private const val TAG = "SyncControl"

    suspend fun pause(context: Context) {
        DataStoreManager.getInstance(context).setAppPaused(true)
        WebSocketUtil.stopAutoReconnect(context)
        WebSocketUtil.disconnect(context, manual = true)
        DiscoveryOrchestrator.stop(context)
        if (AirSyncService.isRunning()) {
            AirSyncService.stop(context)
        }
        ShortcutUtil.refreshShortcuts(context, false)
    }

    suspend fun resume(context: Context) {
        val ds = DataStoreManager.getInstance(context)
        ds.setAppPaused(false)
        ds.setUserManuallyDisconnected(false)
        DiscoveryOrchestrator.start(context, ds.getDeviceDiscoveryEnabled().first())
        // Android 12+ can refuse a foreground service start from the background
        try {
            AirSyncService.startScanning(context)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't start the service from the background: ${e.message}")
        }
        WebSocketUtil.requestAutoReconnect(context)
        ShortcutUtil.refreshShortcuts(context, false)
    }
}
