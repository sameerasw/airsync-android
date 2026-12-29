package com.sameerasw.airsync.utils

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.sameerasw.airsync.domain.model.AudioInfo
import com.sameerasw.airsync.domain.model.BatteryInfo
import com.sameerasw.airsync.service.MediaNotificationListener
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.Locale
import java.util.UUID

object DeviceInfoUtil {

    fun getDeviceName(context: Context): String {
        return try {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
                ?: Settings.Secure.getString(context.contentResolver, "bluetooth_name")
                ?: Build.MODEL
                ?: "Android Device"
        } catch (_: Exception) {
            Build.MODEL ?: "Android Device"
        }
    }

    fun getLocalIpAddress(): String? {
        try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (networkInterface in interfaces) {
                val addresses = Collections.list(networkInterface.inetAddresses)
                for (address in addresses) {
                    if (!address.isLoopbackAddress) {
                        val hostAddress = address.hostAddress
                        if (hostAddress != null && hostAddress.contains(".") && !hostAddress.contains(
                                ":"
                            )
                        ) {
                            // IPv4 address
                            return hostAddress
                        }
                    }
                }
            }
        } catch (_: Exception) {

        }
        return null
    }

    private val IPV4_LITERAL = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /**
     * This phone's address on the way to [peer] (an IPv4 literal), as the peer sees it: the source address the system
     * picks for this app (connecting a UDP socket sends nothing). The "active network" address is not that one when
     * the peer is on the phone's own hotspot (mobile data is active) or when a VPN app is on (its tunnel address).
     *
     */
    fun addressFacing(peer: String): Inet4Address? {
        val ip = peer.trim()
        if (!IPV4_LITERAL.matches(ip)) return null
        return try {
            java.net.DatagramSocket().use { s ->
                s.connect(java.net.InetAddress.getByName(ip), 9)
                (s.localAddress as? Inet4Address)?.takeIf { !it.isAnyLocalAddress && !it.isLoopbackAddress }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * True if [peer] is on a network this phone is directly on (Wi-Fi, its own hotspot, USB, Ethernet), whatever the
     * active network is: the interface the system would send from has [peer] in its subnet.
     */
    fun onLinkWith(peer: String): Boolean {
        val src = addressFacing(peer) ?: return false
        val target = try { java.net.InetAddress.getByName(peer.trim()) as? Inet4Address } catch (_: Exception) { null } ?: return false
        val prefix = try {
            NetworkInterface.getByInetAddress(src)?.interfaceAddresses?.firstOrNull { it.address == src }?.networkPrefixLength?.toInt()
        } catch (_: Exception) { null } ?: return false
        return sameSubnet(src, target, prefix)
    }

    internal fun sameSubnet(a: Inet4Address, b: Inet4Address, prefix: Int): Boolean {
        if (prefix !in 1..32) return false
        val mask = if (prefix == 32) -1 else (-1 shl (32 - prefix))
        fun Inet4Address.bits() = address.fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xff) }
        return (a.bits() and mask) == (b.bits() and mask)
    }

    private fun wifiNetworkIpv4(connectivityManager: ConnectivityManager): String? {
        @Suppress("DEPRECATION")
        val wifi = connectivityManager.allNetworks.firstOrNull { network ->
            val caps = connectivityManager.getNetworkCapabilities(network)
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } ?: return null
        return connectivityManager.getLinkProperties(wifi)?.linkAddresses
            ?.map { it.address }
            ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
    }

    fun getWifiIpAddress(context: Context): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Use ConnectivityManager and LinkProperties for Android 12+
                val connectivityManager =
                    context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                // While a VPN runs it is the active network and reports Wi-Fi as its transport, so
                // its tunnel address would be taken as the Wi-Fi address. The Mac cannot reach that
                // address, and saved Macs are looked up by it. Use the Wi-Fi network itself.
                wifiNetworkIpv4(connectivityManager)?.let { return it }
                val activeNetwork = connectivityManager.activeNetwork
                val networkCapabilities = connectivityManager.getNetworkCapabilities(activeNetwork)
                if (networkCapabilities != null &&
                    networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                ) {
                    val linkProperties: LinkProperties? =
                        connectivityManager.getLinkProperties(activeNetwork)
                    linkProperties?.linkAddresses?.forEach { linkAddress ->
                        val address = linkAddress.address
                        if (address is Inet4Address && !address.isLoopbackAddress) {
                            return address.hostAddress
                        }
                    }
                }
                // Fallback to local IP if not found
                getLocalIpAddress()
            } else {
                // Deprecated method for older versions
                val wifiManager =
                    context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

                @Suppress("DEPRECATION")
                val wifiInfo = wifiManager.connectionInfo

                @Suppress("DEPRECATION")
                val ipAddress = wifiInfo.ipAddress
                if (ipAddress != 0) {
                    String.format(
                        Locale.US,
                        "%d.%d.%d.%d",
                        ipAddress and 0xff,
                        ipAddress shr 8 and 0xff,
                        ipAddress shr 16 and 0xff,
                        ipAddress shr 24 and 0xff
                    )
                } else {
                    getLocalIpAddress()
                }
            }
        } catch (_: Exception) {
            getLocalIpAddress()
        }
    }

    fun getBatteryInfo(context: Context): BatteryInfo {
        return try {
            val batteryIntent =
                context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1

            val batteryPercent = if (level != -1 && scale != -1) {
                (level * 100 / scale.toFloat()).toInt()
            } else {
                0
            }

            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL

            BatteryInfo(batteryPercent, isCharging)
        } catch (_: Exception) {
            BatteryInfo(0, false)
        }
    }

    fun getAudioInfo(context: Context, includeNowPlaying: Boolean = true): AudioInfo {
        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val isMuted = currentVolume == 0
            val volumePercent = if (maxVolume > 0) {
                (currentVolume * 100 / maxVolume)
            } else {
                0
            }

            if (!includeNowPlaying) {
                // Skip querying media sessions; return only volume/mute info
                return AudioInfo(
                    isPlaying = false,
                    title = "",
                    artist = "",
                    volume = volumePercent,
                    isMuted = isMuted,
                    albumArt = null,
                    albumArtLite = null,
                    durationMs = 0L,
                    positionMs = 0L,
                    positionTimestampMs = 0L,
                    isBuffering = false,
                    likeStatus = "none"
                )
            }

            // Get media information including like status
            val mediaInfo = MediaNotificationListener.getMediaInfo(context)
            // Log.d("DeviceInfoUtil", "Retrieved media info: $mediaInfo")

            AudioInfo(
                isPlaying = mediaInfo.isPlaying,
                title = mediaInfo.title.ifEmpty { "" },
                artist = mediaInfo.artist.ifEmpty { "" },
                volume = volumePercent,
                isMuted = isMuted,
                albumArt = mediaInfo.albumArt,
                albumArtLite = mediaInfo.albumArtLite,
                durationMs = mediaInfo.durationMs,
                positionMs = mediaInfo.positionMs,
                positionTimestampMs = mediaInfo.positionTimestampMs,
                isBuffering = mediaInfo.isBuffering,
                likeStatus = mediaInfo.likeStatus
            )
        } catch (e: Exception) {
            Log.e("DeviceInfoUtil", "Error getting audio info: ${e.message}")
            AudioInfo(false, "", "", 0, true, null, null, 0L, 0L, 0L, false, "none")
        }
    }

    fun generateDeviceStatusJson(context: Context): String {
        val batteryInfo = getBatteryInfo(context)
        val audioInfo = getAudioInfo(context)

        return JsonUtil.createDeviceStatusJson(
            batteryLevel = batteryInfo.level,
            isCharging = batteryInfo.isCharging,
            isPaired = true,
            isPlaying = audioInfo.isPlaying,
            title = audioInfo.title,
            artist = audioInfo.artist,
            volume = audioInfo.volume,
            isMuted = audioInfo.isMuted,
            albumArt = audioInfo.albumArt,
            albumArtLite = audioInfo.albumArtLite,
            duration = audioInfo.durationMs,
            position = audioInfo.positionMs,
            positionTimestamp = audioInfo.positionTimestampMs,
            isBuffering = audioInfo.isBuffering,
            likeStatus = audioInfo.likeStatus
        )
    }

    fun isBlurProblematicDevice(): Boolean {
        // Samsung devices on One UI 7 (Android 15) or below have a broken blur implementation
        // that causes a gray screen overlay. Disable it for them. (╯°□°）╯︵ ┻━┻
        return Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
                Build.VERSION.SDK_INT <= 35 // Android 15
    }

    fun getDeviceId(context: Context): String {
        return try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
                ?: UUID.randomUUID().toString()
        } catch (_: Exception) {
            UUID.randomUUID().toString()
        }
    }

    fun isPowerSaveMode(context: Context): Boolean {
        val powerManager =
            context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        return powerManager?.isPowerSaveMode == true
    }
}
