package com.sameerasw.airsync.utils

import com.sameerasw.airsync.domain.model.ConnectedDevice

/**
 * The saved record for the Mac a connection reached.
 *
 * A wake-up or discovery can connect to a different Mac than the one saved last. Renaming the saved
 * record to this Mac's name would keep the other Mac's address and key under it, and this Mac's key
 * would be lost: its next wake-up could not be authenticated.
 */
object ConnectedMacRecord {

    fun of(
        saved: ConnectedDevice?,
        endpoint: WebSocketUtil.Endpoint?,
        macName: String,
        now: Long
    ): ConnectedDevice? {
        if (endpoint == null) return saved
        val savedIps = saved?.ipAddress?.split(",")?.map { it.trim() }.orEmpty()
        // The Mac's name decides when it sent one: DHCP can give another Mac an address from this list
        val sameMac = saved != null &&
            if (macName.isNotBlank()) saved.name == macName else endpoint.ipAddress in savedIps
        return if (saved != null && sameMac) {
            saved.copy(
                // A pairing link can list several addresses of the Mac; keep the list when it has this one
                ipAddress = if (endpoint.ipAddress in savedIps) saved.ipAddress else endpoint.ipAddress,
                port = endpoint.port.toString(),
                symmetricKey = endpoint.symmetricKey ?: saved.symmetricKey
            )
        } else {
            ConnectedDevice(
                name = macName.ifBlank { "My Mac" },
                ipAddress = endpoint.ipAddress,
                port = endpoint.port.toString(),
                lastConnected = now,
                symmetricKey = endpoint.symmetricKey
            )
        }
    }
}
