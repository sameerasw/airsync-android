package com.sameerasw.airsync.data.ble

object BleLink {

    const val LIVENESS_TIMEOUT_MS = 45_000L

    fun staleReason(
        adapterOn: Boolean,
        deviceConnected: Boolean,
        encrypted: Boolean,
        lastInboundAt: Long,
        now: Long
    ): String? = when {
        !adapterOn -> "bluetooth off"
        !deviceConnected -> "link lost"
        encrypted && now - lastInboundAt > LIVENESS_TIMEOUT_MS -> "no traffic from Mac"
        else -> null
    }

    fun state(
        serverUp: Boolean,
        authenticated: Boolean,
        anyConnected: Boolean,
        advertising: Boolean,
        paused: Boolean
    ): BleGattServer.BleConnectionState = when {
        !serverUp -> BleGattServer.BleConnectionState.DISCONNECTED
        authenticated -> BleGattServer.BleConnectionState.AUTHENTICATED
        anyConnected -> BleGattServer.BleConnectionState.CONNECTED
        advertising -> BleGattServer.BleConnectionState.ADVERTISING
        paused -> BleGattServer.BleConnectionState.CONNECTED
        else -> BleGattServer.BleConnectionState.DISCONNECTED
    }
}

class BleServiceRefresh {
    private val authenticated = mutableSetOf<String>()
    private val refreshedConnections = mutableSetOf<String>()

    @Synchronized
    fun reset() {
        authenticated.clear()
        refreshedConnections.clear()
    }

    @Synchronized
    fun servicesRegistered(connected: Collection<String>) {
        refreshedConnections.addAll(connected)
    }

    @Synchronized
    fun shouldRefresh(address: String, bonded: Boolean, servicesReady: Boolean): Boolean =
        bonded && servicesReady && address !in authenticated && refreshedConnections.add(address)

    @Synchronized
    fun disconnected(address: String) {
        refreshedConnections.remove(address)
    }

    @Synchronized
    fun authenticated(address: String) {
        authenticated.add(address)
    }
}
