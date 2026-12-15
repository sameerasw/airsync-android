package com.sameerasw.airsync.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.sameerasw.airsync.data.ble.BleGattServer
import com.sameerasw.airsync.data.local.DataStoreManager
import com.sameerasw.airsync.domain.model.MacBattery
import com.sameerasw.airsync.domain.model.MacDeviceStatus
import com.sameerasw.airsync.domain.model.MacMusicInfo
import com.sameerasw.airsync.service.MacMediaPlayerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

object MacDeviceStatusManager {
    private const val TAG = "MacDeviceStatusManager"

    private val _macDeviceStatus = MutableStateFlow<MacDeviceStatus?>(null)
    val macDeviceStatus: StateFlow<MacDeviceStatus?> = _macDeviceStatus.asStateFlow()

    private val _isMacLocked = MutableStateFlow(false)
    val isMacLocked: StateFlow<Boolean> = _isMacLocked.asStateFlow()

    fun setMacLocked(isLocked: Boolean) {
        _isMacLocked.value = isLocked
    }

    private val _albumArt = MutableStateFlow<Bitmap?>(null)
    val albumArt: StateFlow<Bitmap?> = _albumArt.asStateFlow()

    private const val SEEK_THRESHOLD_MS = 2_000L
    private const val SERVICE_REFRESH_MS = 30_000L
    private var lastArtString: String? = null
    private var lastServiceKey: String? = null
    private var lastServiceElapsedMs = 0L
    private var lastServiceAtMs = 0L

    fun updateBatteryStatus(context: Context, level: Int, isCharging: Boolean) {
        val current = _macDeviceStatus.value
        updateStatus(
            context = context,
            name = current?.name ?: "Unknown",
            batteryLevel = level,
            isCharging = isCharging,
            isPaired = current?.isPaired ?: true,
            isPlaying = current?.music?.isPlaying ?: false,
            title = current?.music?.title ?: "",
            artist = current?.music?.artist ?: "",
            volume = current?.music?.volume ?: 0,
            isMuted = current?.music?.isMuted ?: false,
            albumArt = null, // keep current
            likeStatus = current?.music?.likeStatus ?: "none",
            elapsedTime = current?.music?.elapsedTime ?: 0L,
            duration = current?.music?.duration ?: 0L,
            timestamp = current?.music?.timestamp,
            playbackRate = current?.music?.playbackRate ?: 1.0
        )
    }

    fun updateMacStatus(context: Context, name: String) {
        val current = _macDeviceStatus.value
        updateStatus(
            context = context,
            name = name,
            batteryLevel = current?.battery?.level ?: -1,
            isCharging = current?.battery?.isCharging ?: false,
            isPaired = current?.isPaired ?: true,
            isPlaying = current?.music?.isPlaying ?: false,
            title = current?.music?.title ?: "",
            artist = current?.music?.artist ?: "",
            volume = current?.music?.volume ?: 0,
            isMuted = current?.music?.isMuted ?: false,
            albumArt = null, // keep current
            likeStatus = current?.music?.likeStatus ?: "none",
            elapsedTime = current?.music?.elapsedTime ?: 0L,
            duration = current?.music?.duration ?: 0L,
            timestamp = current?.music?.timestamp,
            playbackRate = current?.music?.playbackRate ?: 1.0
        )
    }

    fun updateMusicStatus(
        context: Context,
        isPlaying: Boolean,
        title: String,
        artist: String,
        volume: Int,
        isMuted: Boolean,
        likeStatus: String,
        albumArt: String? = null
    ) {
        val current = _macDeviceStatus.value
        updateStatus(
            context = context,
            name = current?.name ?: "Unknown",
            batteryLevel = current?.battery?.level ?: -1,
            isCharging = current?.battery?.isCharging ?: false,
            isPaired = current?.isPaired ?: true,
            isPlaying = isPlaying,
            title = title,
            artist = artist,
            volume = volume,
            isMuted = isMuted,
            albumArt = albumArt,
            likeStatus = likeStatus,
            elapsedTime = current?.music?.elapsedTime ?: 0L,
            duration = current?.music?.duration ?: 0L,
            timestamp = current?.music?.timestamp,
            playbackRate = current?.music?.playbackRate ?: 1.0
        )
    }

    fun updateStatus(
        context: Context,
        name: String,
        batteryLevel: Int,
        isCharging: Boolean,
        isPaired: Boolean,
        isPlaying: Boolean,
        title: String,
        artist: String,
        volume: Int,
        isMuted: Boolean,
        albumArt: String?,
        likeStatus: String,
        elapsedTime: Long = 0L,
        duration: Long = 0L,
        timestamp: String? = null,
        playbackRate: Double = 1.0
    ) {
        try {
            val effectiveAlbumArt = albumArt ?: _macDeviceStatus.value?.music?.albumArt ?: ""

            val macBattery = MacBattery(level = batteryLevel, isCharging = isCharging)
            val macMusicInfo = MacMusicInfo(
                isPlaying = isPlaying,
                title = title,
                artist = artist,
                volume = volume,
                isMuted = isMuted,
                albumArt = effectiveAlbumArt,
                likeStatus = likeStatus,
                elapsedTime = elapsedTime,
                duration = duration,
                timestamp = timestamp,
                playbackRate = playbackRate
            )

            val status = MacDeviceStatus(
                name = name,
                battery = macBattery,
                isPaired = isPaired,
                music = macMusicInfo
            )

            _macDeviceStatus.value = status

            var bitmap: Bitmap? = _albumArt.value

            // The Mac resends the same art with every update; decoding it again is wasted work
            if (albumArt != null && albumArt != lastArtString) {
                bitmap = decodeAlbumArt(albumArt)
                _albumArt.value = bitmap
                lastArtString = albumArt
            }

            // Position ticks alone don't need the service: its media session interpolates from
            // the last reported position, so only a visible change or a seek is passed on.
            val nowMs = SystemClock.elapsedRealtime()
            val serviceKey =
                "$title|$artist|$isPlaying|$duration|$playbackRate|$batteryLevel|$isCharging|" +
                        "${System.identityHashCode(bitmap)}"
            val expectedElapsedMs = lastServiceElapsedMs +
                    if (isPlaying) ((nowMs - lastServiceAtMs) * playbackRate).toLong() else 0L
            val sought = abs(elapsedTime - expectedElapsedMs) > SEEK_THRESHOLD_MS
            if (serviceKey == lastServiceKey && !sought && nowMs - lastServiceAtMs < SERVICE_REFRESH_MS) {
                return
            }
            lastServiceKey = serviceKey
            lastServiceElapsedMs = elapsedTime
            lastServiceAtMs = nowMs

            // Start/update or stop the Mac media player service based on media state and USER SETTING
            CoroutineScope(Dispatchers.IO).launch {
                val ds = DataStoreManager(context)
                val isMediaControlsEnabled = ds.getMacMediaControlsEnabled().first()
                val isConnected =
                    WebSocketUtil.isConnected() || WebSocketUtil.isConnecting() || BleGattServer.isAnyAuthenticated()
                val isEssentialsEnabled = ds.getEssentialsConnectionEnabled().first()

                if (isConnected && isMediaControlsEnabled && (title.isNotEmpty() || artist.isNotEmpty() || isPlaying)) {
                    MacMediaPlayerService.startMacMedia(
                        context,
                        title,
                        artist,
                        isPlaying,
                        bitmap,
                        elapsedTime,
                        duration,
                        timestamp,
                        playbackRate
                    )
                    Log.d(TAG, "Started/Updated Mac media player service")
                } else {
                    MacMediaPlayerService.stopMacMedia(context)
                    if (!isMediaControlsEnabled) {
                        Log.d(
                            TAG,
                            "Stopped Mac media player service - controls explicitly disabled by user"
                        )
                    } else if (!isConnected) {
                        Log.d(TAG, "Stopped Mac media player service - device disconnected")
                    } else {
                        Log.d(TAG, "Stopped Mac media player service - no active media")
                    }
                }

                // Broadcast to Essentials if enabled
                if (isEssentialsEnabled) {
                    broadcastToEssentials(context, batteryLevel, isCharging, true)
                }
            }

            Log.d(
                TAG,
                "Mac device status updated - Playing: $isPlaying, Title: $title, Artist: $artist"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error updating Mac device status: ${e.message}")
        }
    }

    private fun decodeAlbumArt(base64String: String): Bitmap? {
        return try {
            if (base64String.isNotEmpty()) {
                val decodedBytes = Base64.decode(base64String, Base64.DEFAULT)
                val boundsOptions = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size, boundsOptions)

                val targetSize = 512
                var inSampleSize = 1
                if (boundsOptions.outHeight > targetSize || boundsOptions.outWidth > targetSize) {
                    val halfHeight = boundsOptions.outHeight / 2
                    val halfWidth = boundsOptions.outWidth / 2
                    while ((halfHeight / inSampleSize) >= targetSize && (halfWidth / inSampleSize) >= targetSize) {
                        inSampleSize *= 2
                    }
                }

                val decodeOptions = BitmapFactory.Options().apply {
                    this.inSampleSize = inSampleSize
                }
                BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size, decodeOptions)
            } else {
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error decoding album art: ${e.message}")
            null
        }
    }

    private fun broadcastToEssentials(
        context: Context,
        level: Int,
        isCharging: Boolean,
        isConnected: Boolean
    ) {
        try {
            val intent =
                android.content.Intent("com.sameerasw.essentials.action.UPDATE_MAC_BATTERY").apply {
                    putExtra("level", level)
                    putExtra("isCharging", isCharging)
                    putExtra("lastUpdated", System.currentTimeMillis())
                    putExtra("isConnected", isConnected)
                    setPackage("com.sameerasw.essentials")
                }
            context.sendBroadcast(intent, "com.sameerasw.permission.ESSENTIALS_AIRSYNC_BRIDGE")
            Log.d(TAG, "Broadcasted Mac status to Essentials (connected: $isConnected)")
        } catch (e: Exception) {
            Log.e(TAG, "Error broadcasting to Essentials: ${e.message}")
        }
    }

    private var connectionListener: ((Boolean) -> Unit)? = null

    fun startMonitoring(context: Context) {
        if (connectionListener != null) return // Already monitoring

        Log.d(TAG, "Starting connection monitoring for MacDeviceStatusManager")
        connectionListener = { isConnected ->
            CoroutineScope(Dispatchers.IO).launch {
                val ds = DataStoreManager(context)
                val isEssentialsEnabled = ds.getEssentialsConnectionEnabled().first()
                if (isEssentialsEnabled) {
                    if (!isConnected) {
                        broadcastToEssentials(context, -1, false, false)
                    }
                }
            }
        }
        WebSocketUtil.registerConnectionStatusListener(connectionListener!!)
    }

    fun stopMonitoring() {
        connectionListener?.let {
            WebSocketUtil.unregisterConnectionStatusListener(it)
        }
        connectionListener = null
    }

    fun broadcastCurrentStatus(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Check current state
                val isConnected = WebSocketUtil.isConnected() || BleGattServer.isAnyAuthenticated()
                val currentStatus = _macDeviceStatus.value

                if (isConnected && currentStatus != null) {
                    // Send actual data with connected = true
                    broadcastToEssentials(
                        context,
                        currentStatus.battery.level,
                        currentStatus.battery.isCharging,
                        true
                    )
                } else {
                    // Send connected = false (no data needed, or stale)
                    broadcastToEssentials(context, -1, false, false)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error broadcasting current status: ${e.message}")
            }
        }
    }

    fun cleanup(context: Context? = null) {
        try {
            _albumArt.value = null
            _macDeviceStatus.value = null
            _isMacLocked.value = false
            Log.d(TAG, "Mac device status cleaned up")

            // If context is provided, broadcast disconnection to Essentials
            if (context != null) {
                CoroutineScope(Dispatchers.IO).launch {
                    val ds = DataStoreManager(context)
                    val isEssentialsEnabled = ds.getEssentialsConnectionEnabled().first()
                    if (isEssentialsEnabled) {
                        broadcastToEssentials(context, -1, false, false)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error cleaning up: ${e.message}")
        }
    }
}
