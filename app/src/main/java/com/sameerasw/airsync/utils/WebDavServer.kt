package com.sameerasw.airsync.utils

import android.content.Context
import android.os.Environment
import android.util.Log
import com.sameerasw.airsync.data.local.DataStoreManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The phone's storage for Finder on the connected Mac, read-only, on port 9081.
 * The HTTP side is [DavHttpServer]; this adds the Android storage root and the access rule.
 */
class WebDavServer(private val context: Context) {
    private val port = 9081
    private val TAG = "WebDavServer"
    private var server: DavHttpServer? = null
    private var scope: CoroutineScope? = null

    // Addresses of the stored Mac, kept current here: reading the stored device decrypts it with
    // the keystore, too slow to repeat for every connection and request
    @Volatile private var storedMacAddresses: Set<String> = emptySet()

    fun start() {
        if (server?.isRunning() == true) {
            Log.d(TAG, "WebDAV server already initialized")
            return
        }
        val watch = CoroutineScope(Dispatchers.IO + SupervisorJob())
        watch.launch {
            DataStoreManager.getInstance(context).getLastConnectedDevice().collect { device ->
                storedMacAddresses = device?.ipAddress?.split(",")?.map { normalizeHost(it) }?.toSet().orEmpty()
            }
        }
        val s = DavHttpServer(
            root = Environment.getExternalStorageDirectory(),
            port = port,
            isAllowed = ::isAllowedClient,
            log = { warn, message -> if (warn) Log.w(TAG, message) else Log.i(TAG, message) }
        )
        if (s.start()) {
            server = s
            scope = watch
            Log.i(TAG, "WebDAV server started on port $port")
        } else {
            watch.cancel()
            Log.e(TAG, "WebDAV server cannot start: port $port is not free")
        }
    }

    fun isRunning(): Boolean = server?.isRunning() == true

    fun stop() {
        try {
            server?.stop()
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping WebDAV server", e)
        } finally {
            server = null
            scope?.cancel()
            scope = null
            Log.i(TAG, "WebDAV server stopped")
        }
    }

    // Only the Mac this phone has an authenticated session with may read files; the server listens
    // on every interface, so the caller's address is the only gate until a session credential exists.
    private fun isAllowedClient(remote: String): Boolean {
        if (!WebSocketUtil.isConnected()) return false
        val client = normalizeHost(remote)
        if (WebSocketUtil.currentIpAddress?.split(",")?.any { normalizeHost(it) == client } == true) return true
        return client in storedMacAddresses
    }

    private fun normalizeHost(host: String): String = host.trim().removePrefix("::ffff:")
}
