package com.sameerasw.airsync.domain.model

data class NetworkDeviceConnection(
    val deviceName: String,
    val networkConnections: Map<String, String>,
    val port: String,
    val lastConnected: Long,
    val isPlus: Boolean,
    val symmetricKey: String? = null,
    // New: device model and type information reported by the desktop
    val model: String? = null,
    val deviceType: String? = null
) {
    // get client IP for current network
    fun getClientIpForNetwork(ourIp: String): String? {
        return networkConnections[ourIp]
    }

    // create ConnectedDevice for current network
    fun toConnectedDevice(ourIp: String): ConnectedDevice? {
        val clientIp = getClientIpForNetwork(ourIp)
        return if (clientIp != null) {
            ConnectedDevice(
                name = deviceName,
                ipAddress = clientIp,
                port = this.port,
                lastConnected = this.lastConnected,
                isPlus = this.isPlus,
                symmetricKey = this.symmetricKey,
                model = this.model,
                deviceType = this.deviceType
            )
        } else null
    }
}

/**
 * The IPs to store for a desktop on one network. A reconnect often knows only the LAN IP (a discovered device's
 * best IP, a wake-up), so keep the Tailscale (100.x) IP saved earlier: it is the only route off this network.
 */
fun withoutTailscaleIps(ips: String): String =
    ips.split(",").map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("100.") }.joinToString(",")

fun mergeClientIps(saved: String?, latest: String): String {
    val latestIps = latest.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    if (latestIps.any { it.startsWith("100.") }) return latestIps.joinToString(",")
    val savedTailscale = saved.orEmpty().split(",").map { it.trim() }.filter { it.startsWith("100.") }
    return (latestIps + savedTailscale).distinct().joinToString(",")
}
