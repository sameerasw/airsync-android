package com.sameerasw.airsync.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.app.NotificationCompat
import com.sameerasw.airsync.R
import com.sameerasw.airsync.data.local.DataStoreManager
import com.sameerasw.airsync.quickshare.OutboundQuickShareConnection
import com.sameerasw.airsync.quickshare.QuickShareDiscovery
import com.sameerasw.airsync.utils.NotificationUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service that sends one or more files to the paired Mac via Quick Share, initiated
 * from within the AirSync app (share-sheet target) rather than Android's system Quick Share.
 * Mirrors QuickShareService's structure, but drives OutboundQuickShareConnection instead.
 */
class OutboundQuickShareService : Service() {

    companion object {
        private const val TAG = "OutboundQuickShare"
        private const val NOTIFICATION_ID = 2101
        private const val CHANNEL_ID = "quick_share_send_channel"
        private const val DISCOVERY_TIMEOUT_MS = 15_000L
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val RESULT_NOTIFICATION_ID = 2102

        const val EXTRA_URIS = "uris"

        fun start(context: Context, uris: List<Uri>) {
            val intent = Intent(context, OutboundQuickShareService::class.java).apply {
                putParcelableArrayListExtra(EXTRA_URIS, ArrayList(uris))
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private lateinit var dataStoreManager: DataStoreManager
    private val serviceScope = CoroutineScope(Dispatchers.IO)

    // One transfer at a time, and every share gets sent. A share that came while a transfer was
    // open used to be dropped without a word. A transfer that hung (the Mac never answered, 2026-12-23 13:09)
    // or failed left the service "connecting" for good, so every later share was dropped as well, until the
    // app restarted. Now shares wait in a queue, every attempt ends (sent, declined, failed or timed out),
    // and then the next one starts.
    private val queue = ArrayDeque<List<Uri>>()   // guarded by this
    private var current: Attempt? = null          // guarded by this
    @Volatile
    private var lastStartId = 0

    private class Attempt {
        val connecting = AtomicBoolean(false)
        val ended = AtomicBoolean(false)
        @Volatile var discovery: QuickShareDiscovery? = null
        @Volatile var connection: OutboundQuickShareConnection? = null
        @Volatile var timeoutJob: Job? = null
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        dataStoreManager = DataStoreManager.getInstance(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                createNotification("Preparing to send..."),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, createNotification("Preparing to send..."))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val uris: List<Uri> = intent?.getParcelableArrayListExtra(EXTRA_URIS) ?: emptyList()
        if (uris.isEmpty()) {
            Log.w(TAG, "No files to send")
            stopIfIdle()
            return START_NOT_STICKY
        }
        val waiting = synchronized(this) {
            queue.addLast(uris)
            if (current == null) 0 else queue.size
        }
        if (waiting == 0) startNext() else Log.i(TAG, "A transfer is open: this share waits ($waiting in the queue)")
        return START_NOT_STICKY
    }

    private fun startNext() {
        val attempt = Attempt()
        val uris = synchronized(this) {
            if (current != null) null else queue.removeFirstOrNull()?.also { current = attempt }
        } ?: return

        serviceScope.launch {
            val pairedDevice = dataStoreManager.getLastConnectedDevice().first()
            if (pairedDevice == null) {
                Log.w(TAG, "No paired Mac, cannot send")
                end(attempt, "No paired Mac found", failed = true)
                return@launch
            }

            // Must match SyncManager's fallback chain exactly — this is what the Mac stored as
            // AppState.shared.device?.name during pairing, and its Quick Share auto-accept does
            // an exact string match against it (no normalization), so any divergence here means
            // it silently falls through to a manual consent notification instead of auto-accepting.
            val ourName = dataStoreManager.getDeviceName().first().ifBlank { null }
                ?: com.sameerasw.airsync.utils.DeviceInfoUtil.getDeviceName(this@OutboundQuickShareService)
            val files = uris.mapNotNull { toPendingFile(it) }
            if (files.isEmpty()) {
                Log.w(TAG, "Could not read any of the shared files")
                end(attempt, "Couldn't read the selected file(s)", failed = true)
                return@launch
            }

            updateNotification("Looking for ${pairedDevice.name}...")
            findAndSend(attempt, pairedDevice.name, ourName, files)
        }
    }

    private fun findAndSend(
        attempt: Attempt,
        macName: String,
        ourName: String,
        files: List<OutboundQuickShareConnection.PendingFile>
    ) {
        val d = QuickShareDiscovery(this)
        attempt.discovery = d

        attempt.timeoutJob = serviceScope.launch {
            delay(DISCOVERY_TIMEOUT_MS)
            if (!attempt.connecting.get()) {
                Log.w(TAG, "Discovery timed out")
                end(attempt, "Couldn't find $macName", failed = true)
            }
        }

        d.start(macName) { resolved ->
            if (attempt.ended.get() || !attempt.connecting.compareAndSet(false, true)) return@start
            attempt.timeoutJob?.cancel()
            d.stop()

            // NSD resolve callbacks land on the main thread — do the blocking socket connect
            // off of it.
            serviceScope.launch {
                try {
                    val socket = Socket()
                    socket.connect(InetSocketAddress(resolved.host, resolved.port), CONNECT_TIMEOUT_MS)
                    val conn = OutboundQuickShareConnection(
                        context = this@OutboundQuickShareService,
                        socket = socket,
                        ourDeviceName = ourName,
                        files = files
                    )
                    attempt.connection = conn
                    if (attempt.ended.get()) {
                        conn.closeConnection()
                        return@launch
                    }
                    wireCallbacks(attempt, conn, macName)
                    Log.i(TAG, "Connected to the Mac, sending ${files.size} file(s)")
                    conn.start()
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to connect to $macName", e)
                    end(attempt, "Couldn't connect to $macName", failed = true)
                }
            }
        }
    }

    private fun wireCallbacks(attempt: Attempt, conn: OutboundQuickShareConnection, macName: String) {
        conn.onConnectionReady = { pin ->
            Log.d(TAG, "Connection ready, PIN: $pin")
            updateNotification("Connecting to $macName (PIN $pin)...")
        }

        conn.onAwaitingAccept = {
            updateNotification("Waiting for $macName to accept...")
        }

        conn.onRejected = {
            Log.i(TAG, "Transfer declined by the Mac")
            end(attempt, "$macName declined the transfer", failed = true)
        }

        var lastUpdate = 0L
        conn.onFileProgress = { fileName, percent, bytesTransferred, totalSize, transferId ->
            val now = System.currentTimeMillis()
            if (now - lastUpdate > 800) {
                lastUpdate = now
                NotificationUtil.showFileProgress(
                    this,
                    transferId.hashCode(),
                    fileName,
                    percent,
                    transferId,
                    isSending = true
                )
            }
        }

        conn.onFileComplete = { fileName, transferId, success ->
            NotificationUtil.showFileComplete(
                this,
                transferId.hashCode(),
                fileName,
                success,
                isSending = true
            )
        }

        conn.onError = { e ->
            Log.e(TAG, "Transfer error", e)
            val text = if (e is SocketTimeoutException) "No answer from $macName, nothing was sent" else "Failed to send to $macName"
            end(attempt, text, failed = true)
        }

        conn.onFinished = {
            Log.i(TAG, "Transfer finished")
            end(attempt, "Sent to $macName", failed = false)
        }
    }

    /**
     * Ends [attempt] once, whatever ended it, then starts the next share or stops the service.
     * A failure stays as its own notification: the sending one goes away with the service.
     */
    private fun end(attempt: Attempt, message: String, failed: Boolean) {
        if (!attempt.ended.compareAndSet(false, true)) return
        attempt.timeoutJob?.cancel()
        attempt.discovery?.stop()
        attempt.connection?.closeConnection()
        if (failed) showResult(message) else updateNotification(message)
        val more = synchronized(this) {
            if (current === attempt) current = null
            queue.isNotEmpty()
        }
        serviceScope.launch {
            if (more) startNext() else {
                delay(1500)
                stopIfIdle()
            }
        }
    }

    /** Stops only when nothing is open or waiting, and only if no share came after the last one seen. */
    private fun stopIfIdle() {
        val idle = synchronized(this) { current == null && queue.isEmpty() }
        if (idle) stopSelf(lastStartId)
    }

    private fun toPendingFile(uri: Uri): OutboundQuickShareConnection.PendingFile? {
        return try {
            // Files we cached ourselves (see QuickShareSendActivity.copyUrisToCache) — a plain
            // java.io.File is always the accurate source of truth for these, and ContentResolver
            // has no provider registered for the "file" scheme to query metadata from anyway.
            if (uri.scheme == "file") {
                val f = java.io.File(uri.path ?: return null)
                if (!f.exists() || f.length() <= 0) {
                    Log.w(TAG, "Cached file missing or empty: $uri")
                    return null
                }
                return OutboundQuickShareConnection.PendingFile(
                    uri = uri,
                    name = f.name,
                    mimeType = contentResolver.getType(uri) ?: "application/octet-stream",
                    size = f.length()
                )
            }

            var name = "file"
            var size = 0L
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                }
            }

            // OpenableColumns.SIZE is unreliable for some providers (returns 0/null) — the Mac
            // hard-rejects any chunk that would exceed the size we declared in FileMetadata, so
            // a wrong-but-truthy 0 here breaks the very first real chunk. Fall back to the AFD's
            // stat size, which reflects the real underlying file.
            if (size <= 0) {
                size = try {
                    contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                } catch (e: Exception) {
                    -1L
                }
            }
            if (size <= 0) {
                Log.w(TAG, "Could not determine size for $uri, skipping")
                return null
            }

            val mimeType = contentResolver.getType(uri) ?: "application/octet-stream"
            OutboundQuickShareConnection.PendingFile(
                uri = uri,
                name = name,
                mimeType = mimeType,
                size = size
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read metadata for $uri", e)
            null
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Quick Share (Sending)",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun showResult(content: String) {
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Sending via AirSync")
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_laptop_24)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        getSystemService(NotificationManager::class.java).notify(RESULT_NOTIFICATION_ID, n)
    }

    private fun updateNotification(content: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, createNotification(content))
    }

    private fun createNotification(content: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Sending via AirSync")
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_laptop_24)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        synchronized(this) { current }?.let {
            it.discovery?.stop()
            it.connection?.closeConnection()
        }
        // Clean up the cache copies QuickShareSendActivity made (see copyUrisToCache) now that
        // this transfer attempt is done, successful or not.
        File(cacheDir, "quickshare_outgoing").deleteRecursively()
        super.onDestroy()
    }
}
