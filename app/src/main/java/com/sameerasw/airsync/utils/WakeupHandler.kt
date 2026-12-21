package com.sameerasw.airsync.utils

import android.content.Context
import android.util.Log
import com.sameerasw.airsync.data.local.DataStoreManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Shared logic for processing wake-up requests from Mac clients.
 * This can be triggered via HTTP (WakeupService) or UDP (UDPDiscoveryManager).
 */
object WakeupHandler {
    private const val TAG = "WakeupHandler"

    private const val MAX_WAKEUP_AGE_MS = 10 * 60 * 1000L

    suspend fun processWakeupMessage(context: Context, json: JSONObject) {
        val enc = json.optString("enc")
        if (enc.isNotEmpty()) {
            if (!processEncryptedWakeup(context, enc)) {
                Log.w(TAG, "Ignoring wake-up request that could not be authenticated")
            }
            return
        }
        val data = json.optJSONObject("data") ?: json
        processWakeupRequest(
            context,
            data.optString("macIP", data.optString("macIp", "")),
            data.optInt("macPort", 6996),
            data.optString("macName", "Mac")
        )
    }

    // The Mac seals the request with the shared key, so any stored key that opens it identifies the Mac.
    private suspend fun processEncryptedWakeup(context: Context, enc: String): Boolean {
        val dataStoreManager = DataStoreManager.getInstance(context)
        val keys = storedKeys(dataStoreManager)
        for (keyBase64 in keys) {
            val plain = (try {
                CryptoUtil.decryptMessage(enc, CryptoUtil.decodeKey(keyBase64))
            } catch (_: Exception) {
                null
            }) ?: continue
            if (!ReplayGuard.firstSighting(enc)) return false
            val data = try {
                JSONObject(plain)
            } catch (_: Exception) {
                return false
            }
            val sentAt = data.optLong("ts", 0L)
            if (kotlin.math.abs(System.currentTimeMillis() - sentAt) > MAX_WAKEUP_AGE_MS) return false
            processWakeupRequest(
                context,
                data.optString("macIP", ""),
                data.optInt("macPort", 6996),
                data.optString("macName", "Mac"),
                authenticatedKey = keyBase64
            )
            return true
        }
        return false
    }

    private suspend fun storedKeys(dataStoreManager: DataStoreManager): List<String> {
        val keys = mutableListOf<String>()
        dataStoreManager.getLastConnectedDevice().first()?.symmetricKey?.let { keys += it }
        dataStoreManager.getAllNetworkDeviceConnections().first().forEach { device ->
            device.symmetricKey?.let { keys += it }
        }
        return keys.distinct()
    }

    // An unauthenticated (older Mac) request may only point at an address already saved for that Mac.
    private suspend fun isSavedMacAddress(
        dataStoreManager: DataStoreManager,
        macIp: String,
        macName: String
    ): Boolean {
        val cleanName = cleanDeviceName(macName)
        val last = dataStoreManager.getLastConnectedDevice().first()
        if (last != null && cleanDeviceName(last.name) == cleanName &&
            last.ipAddress.split(",").map { it.trim() }.contains(macIp)
        ) return true
        return dataStoreManager.getAllNetworkDeviceConnections().first().any { device ->
            cleanDeviceName(device.deviceName) == cleanName &&
                device.networkConnections.values.any { ips -> ips.split(",").map { it.trim() }.contains(macIp) }
        }
    }

    suspend fun processWakeupRequest(
        context: Context,
        macIp: String,
        macPort: Int,
        macName: String,
        authenticatedKey: String? = null
    ) {
        try {
            Log.i(TAG, "Processing wake-up request from $macName at $macIp:$macPort")

            if (macIp.isEmpty()) {
                Log.w(TAG, "Wake-up request missing Mac IP address")
                return
            }

            if (!isLocalAddress(macIp) || macPort !in 1..65535) {
                Log.w(TAG, "Ignoring wake-up request for a non-local address or invalid port")
                return
            }

            val dataStoreManager = DataStoreManager.getInstance(context)

            if (WebSocketUtil.isWifiConnected()) {
                Log.d(TAG, "Already connected via Wi-Fi, ignoring wake-up request")
                return
            }

            if (authenticatedKey == null && !isSavedMacAddress(dataStoreManager, macIp, macName)) {
                Log.w(TAG, "Ignoring unauthenticated wake-up request for an address not saved for $macName")
                return
            }

            val encryptionKey = authenticatedKey
                ?: findStoredEncryptionKey(context, dataStoreManager, macIp, macPort, macName)

            if (encryptionKey == null) {
                Log.w(TAG, "No stored encryption key found for $macName at $macIp:$macPort")
                return
            }

            Log.d(TAG, "Found stored encryption key for $macName")

            // The wake-up message is not authenticated, so nothing is saved or cleared from it up front:
            // the address is stored by the normal post-handshake path and the manual-disconnect flag is
            // cleared only once the Mac has proven it holds the key.
            Log.d(TAG, "Attempting to connect to Mac at $macIp:$macPort")
            WebSocketUtil.connect(
                context = context,
                ipAddress = macIp,
                port = macPort,
                symmetricKey = encryptionKey,
                manualAttempt = false,
                onConnectionStatus = { connected ->
                    if (connected) {
                        Log.i(TAG, "Successfully connected after wake-up")
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                dataStoreManager.setUserManuallyDisconnected(false)
                                dataStoreManager.updateNetworkDeviceLastConnected(
                                    macName,
                                    System.currentTimeMillis()
                                )
                            } catch (e: Exception) {
                            }
                        }
                    }
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error processing wake-up request", e)
        }
    }

    private suspend fun findStoredEncryptionKey(
        context: Context,
        dataStoreManager: DataStoreManager,
        macIp: String,
        macPort: Int,
        macName: String
    ): String? {
        try {
            val networkDevices = dataStoreManager.getAllNetworkDeviceConnections().first()
            val ourIp = DeviceInfoUtil.getWifiIpAddress(context)
            val cleanMacName = cleanDeviceName(macName)

            if (ourIp != null) {
                val networkDevice = networkDevices.firstOrNull { device ->
                    cleanDeviceName(device.deviceName) == cleanMacName && device.getClientIpForNetwork(ourIp)?.split(",")?.contains(macIp) == true
                }
                if (networkDevice?.symmetricKey != null) return networkDevice.symmetricKey
            }

            val lastConnectedDevice = dataStoreManager.getLastConnectedDevice().first()
            if (lastConnectedDevice?.symmetricKey != null &&
                (cleanDeviceName(lastConnectedDevice.name) == cleanMacName || networkDevices.size <= 1)
            ) {
                return lastConnectedDevice.symmetricKey
            }

            val matchedDevice = networkDevices.firstOrNull { cleanDeviceName(it.deviceName) == cleanMacName }
            if (matchedDevice?.symmetricKey != null) return matchedDevice.symmetricKey

            if (networkDevices.size == 1) {
                return networkDevices.first().symmetricKey
            }

            return null
        } catch (e: Exception) {
            return null
        }
    }

    private val IPV4_LITERAL = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    private fun isLocalAddress(ip: String): Boolean {
        if (!IPV4_LITERAL.matches(ip)) return false
        return try {
            val address = java.net.InetAddress.getByName(ip)
            address.isSiteLocalAddress || address.isLinkLocalAddress || ip.startsWith("100.")
        } catch (_: Exception) {
            false
        }
    }

    private fun cleanDeviceName(name: String): String {
        return name
            .replace("’", "'")
            .trim()
            .lowercase()
    }
}
