package com.sameerasw.airsync.data.ble

import android.util.Log
import com.sameerasw.airsync.domain.model.AudioInfo
import com.sameerasw.airsync.domain.model.BatteryInfo
import com.sameerasw.airsync.utils.CallControlUtil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.util.Base64

object BleTransportBridge {
    private const val TAG = "BleTransportBridge"

    private var gattServer: BleGattServer? = null

    fun initialize(server: BleGattServer) {
        gattServer = server
    }

    fun deriveAuthToken(symmetricKey: String): String {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val hash = md.digest(symmetricKey.toByteArray(Charsets.UTF_8))
            Base64.getEncoder().encodeToString(hash.copyOf(16))
        } catch (e: Exception) {
            Log.e(TAG, "Error deriving auth token: ${e.message}")
            ""
        }
    }

    // The proof of knowing the token for one challenge; label is 'C' for the client's, 'S' for the server's.
    fun authProof(label: Char, token: String, clientNonce: ByteArray, serverNonce: ByteArray): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        mac.update(label.code.toByte())
        mac.update(clientNonce)
        mac.update(serverNonce)
        return mac.doFinal().copyOf(BleConstants.AUTH_PROOF_BYTES)
    }

    // --- Outbound (Android -> Mac) ---

    fun sendNotification(pkg: String, appName: String, title: String, text: String) {
        val payload = listOf(pkg, appName, title, text).joinToString(BleConstants.DELIMITER)
        gattServer?.sendChunkedNotification(BleConstants.CHAR_NOTIFICATION_DATA, payload)
    }

    fun sendBatteryStatus(battery: BatteryInfo) {
        val level = battery.level.toByte()
        gattServer?.sendNotification(BleConstants.CHAR_BATTERY_LEVEL, byteArrayOf(level))
    }

    fun sendMediaState(audio: AudioInfo) {
        val payload = listOf(
            if (audio.isPlaying) "1" else "0",
            audio.title,
            audio.artist,
            audio.volume.toString(),
            if (audio.isMuted) "1" else "0",
            audio.likeStatus,
            "" // Avoid sending heavy base64 art over BLE to conserve bandwidth
        ).joinToString(BleConstants.DELIMITER)

        gattServer?.sendChunkedNotification(BleConstants.CHAR_MEDIA_STATE, payload)
    }

    fun sendSystemState(isDnd: Boolean, isPowerSave: Boolean) {
        val payload = listOf(
            if (isDnd) "1" else "0",
            if (isPowerSave) "1" else "0"
        ).joinToString(BleConstants.DELIMITER)

        gattServer?.sendNotification(BleConstants.CHAR_SYSTEM_STATE, payload.toByteArray())
    }

    fun sendClipboard(text: String) {
        gattServer?.sendChunkedNotification(BleConstants.CHAR_CLIPBOARD_DATA_NOTIFY, text)
    }

    fun sendNotificationDismissal(id: String) {
        gattServer?.sendChunkedNotification(BleConstants.CHAR_NOTIFICATION_DISMISS_NOTIFY, id)
    }

    fun sendManualDisconnect() {
        gattServer?.sendChunkedNotification(BleConstants.CHAR_MAC_CONTROL, "remote|manual_disconnect")
    }

    fun sendDeviceName(context: android.content.Context? = null) {
        val ctx = context ?: com.sameerasw.airsync.AirSyncApp.getContext() ?: return
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            val dataStoreManager = com.sameerasw.airsync.data.local.DataStoreManager.getInstance(ctx)
            val persistedName = dataStoreManager.getDeviceName().first().ifBlank { null }
            val name = persistedName ?: com.sameerasw.airsync.utils.DeviceInfoUtil.getDeviceName(ctx)
            gattServer?.sendChunkedNotification(BleConstants.CHAR_DEVICE_NAME, name)
        }
    }

    // --- Inbound (Mac -> Android) ---

    fun handleMediaControl(action: String, context: android.content.Context) {
        Log.d(TAG, "Media control from BLE: $action")
        when {
            action.startsWith("lockStatus|") -> {
                com.sameerasw.airsync.utils.MacDeviceStatusManager.setMacLocked(
                    action.substringAfter("lockStatus|") == "1"
                )
            }

            action == "manual_disconnect" -> {
                Log.d(TAG, "Received manual disconnect from Mac via BLE")
                com.sameerasw.airsync.utils.WebSocketUtil.disconnect(context, manual = true)
                gattServer?.disconnectAllConnectedDevices()
            }

            action == "playPause" -> com.sameerasw.airsync.utils.MediaControlUtil.playPause(context)
            action == "play" -> com.sameerasw.airsync.utils.MediaControlUtil.play(context)
            action == "pause" -> com.sameerasw.airsync.utils.MediaControlUtil.pause(context)
            action == "next" -> com.sameerasw.airsync.utils.MediaControlUtil.skipNext(context)
            action == "previous" -> com.sameerasw.airsync.utils.MediaControlUtil.skipPrevious(
                context
            )

            action == "callAccept" -> CallControlUtil.acceptCall(context)
            action == "callDecline" || action == "callEnd" -> CallControlUtil.endCall(context)

            // Volume Controls over BLE
            action == "volumeUp" -> com.sameerasw.airsync.utils.VolumeControlUtil.increaseVolume(
                context
            )

            action == "volumeDown" -> com.sameerasw.airsync.utils.VolumeControlUtil.decreaseVolume(
                context
            )

            action == "muteToggle" -> com.sameerasw.airsync.utils.VolumeControlUtil.toggleMute(
                context
            )

            action.startsWith("setVolume|") -> {
                val volStr = action.substringAfter("setVolume|")
                val vol = volStr.toIntOrNull()
                if (vol != null && vol in 0..100) {
                    com.sameerasw.airsync.utils.VolumeControlUtil.setVolume(context, vol)
                }
            }

            action.startsWith("toggleNotif|") -> {
                val parts = action.split("|")
                if (parts.size >= 3) {
                    val pkg = parts[1]
                    val state = parts[2] == "true"
                    Log.d(TAG, "Received toggleAppNotif via BLE: pkg=$pkg, state=$state")
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        try {
                            val dataStoreManager =
                                com.sameerasw.airsync.data.local.DataStoreManager.getInstance(
                                    context
                                )
                            val currentApps =
                                dataStoreManager.getNotificationApps().first().toMutableList()
                            val idx = currentApps.indexOfFirst { it.packageName == pkg }
                            if (idx != -1) {
                                currentApps[idx] = currentApps[idx].copy(
                                    isEnabled = state,
                                    lastUpdated = System.currentTimeMillis()
                                )
                                dataStoreManager.saveNotificationApps(currentApps)
                                Log.d(
                                    TAG,
                                    "Successfully toggled app notification preference via BLE for $pkg to $state"
                                )
                            } else {
                                val isSystemApp = try {
                                    val applicationInfo =
                                        context.packageManager.getApplicationInfo(pkg, 0)
                                    (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                                } catch (_: Exception) {
                                    false
                                }
                                val newApp = com.sameerasw.airsync.domain.model.NotificationApp(
                                    packageName = pkg,
                                    appName = pkg,
                                    isEnabled = state,
                                    isSystemApp = isSystemApp,
                                    lastUpdated = System.currentTimeMillis()
                                )
                                currentApps.add(newApp)
                                dataStoreManager.saveNotificationApps(currentApps)
                                Log.d(
                                    TAG,
                                    "Saved new app notification preference via BLE for $pkg to $state"
                                )
                            }
                            com.sameerasw.airsync.utils.SyncManager.checkAndSyncDeviceStatus(
                                context,
                                forceSync = true
                            )
                        } catch (e: Exception) {
                            Log.e(
                                TAG,
                                "Error toggling app notification preference via BLE: ${e.message}"
                            )
                        }
                    }
                }
            }
        }
    }

    fun handleNotificationAction(data: String, context: android.content.Context) {
        Log.d(TAG, "Notification action from BLE: $data")
        val parts = data.split(BleConstants.DELIMITER)
        if (parts.size >= 2) {
            val id = parts[0]
            val actionName = parts[1]
            // Reply text is optional and was previously dropped, so inline replies
            // never worked over BLE. Empty means "plain button", not an empty reply.
            val replyText = parts.getOrNull(2)?.takeIf { it.isNotEmpty() }
            com.sameerasw.airsync.utils.NotificationDismissalUtil.performNotificationAction(
                id,
                actionName,
                replyText
            )
        }
    }
}
