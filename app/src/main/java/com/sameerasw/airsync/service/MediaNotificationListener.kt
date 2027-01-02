package com.sameerasw.airsync.service

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import android.util.Log
import com.sameerasw.airsync.data.local.DataStoreManager
import com.sameerasw.airsync.domain.model.MediaInfo
import com.sameerasw.airsync.utils.JsonUtil
import com.sameerasw.airsync.utils.NotificationDismissalUtil
import com.sameerasw.airsync.utils.SyncManager
import com.sameerasw.airsync.utils.WebSocketUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.LinkedList
import android.os.SystemClock
import com.sameerasw.airsync.utils.TestSender
import com.sameerasw.airsync.utils.TimingLog

class MediaNotificationListener : NotificationListenerService() {

    companion object {
        @Volatile
        private var currentMediaInfo: MediaInfo? = null

        @Volatile
        private var serviceInstance: MediaNotificationListener? = null
        private const val TAG = "MediaNotificationListener"
        private const val EXISTING_SYNC_DELAY_MS = 1500L
        private const val EXISTING_SYNC_SPACING_MS = 75L

        // Flag to pause media listener when receiving playing media from Mac
        @Volatile
        private var isMediaListenerPaused = false

        // New: global toggle for now playing reporting
        @Volatile
        private var isNowPlayingEnabled: Boolean = true

        // Excluded media packages
        @Volatile
        private var excludedMediaPackages: Set<String> = emptySet()

        fun setExcludedMediaPackages(packages: Set<String>) {
            excludedMediaPackages = packages
            Log.d(TAG, "Updated excluded media packages: ${packages.size} apps excluded")
        }

        fun setNowPlayingEnabled(context: Context, enabled: Boolean) {
            isNowPlayingEnabled = enabled
            if (!enabled) {
                // Clear cached media and pause listener
                currentMediaInfo = null
                lastMediaPackageName = null
                clearAlbumArtCache()
                isMediaListenerPaused = true
                Log.d(TAG, "Now playing disabled: pausing media listener and clearing cache")
            } else {
                isMediaListenerPaused = false
                Log.d(TAG, "Now playing enabled: resuming media listener")
            }
            // Trigger a status sync to reflect change
            SyncManager.checkAndSyncDeviceStatus(context, forceSync = true)
        }

        fun hasSignificantMediaChange(old: MediaInfo?, new: MediaInfo?): Boolean {
            if (old == null && new == null) return false
            if (old == null || new == null) return true
            return old.isPlaying != new.isPlaying ||
                   old.title != new.title ||
                   old.artist != new.artist ||
                   old.albumArt != new.albumArt ||
                   old.albumArtLite != new.albumArtLite ||
                   old.durationMs != new.durationMs ||
                   old.isBuffering != new.isBuffering ||
                   old.likeStatus != new.likeStatus
        }

        // In-memory cache of like status per track key
        private val likeStatusCache = LinkedHashMap<String, String>(32, 0.75f, true)

        @Volatile
        private var lastMediaPackageName: String? = null

        private val albumArtCacheLock = Any()
        private var cachedArtKey: String? = null
        private var cachedArtBitmap: Bitmap? = null
        private var cachedAlbumArt: String? = null
        private var cachedAlbumArtLite: String? = null

        private fun clearAlbumArtCache() {
            synchronized(albumArtCacheLock) {
                cachedArtKey = null
                cachedArtBitmap = null
                cachedAlbumArt = null
                cachedAlbumArtLite = null
            }
        }

        private fun encodeAlbumArt(artKey: String, albumArtBitmap: Bitmap?): Pair<String?, String?> {
            if (albumArtBitmap == null) {
                clearAlbumArtCache()
                return null to null
            }
            synchronized(albumArtCacheLock) {
                val prev = cachedArtBitmap
                val isUnchanged = cachedArtKey == artKey && prev != null && try {
                    !prev.isRecycled && albumArtBitmap.sameAs(prev)
                } catch (_: Exception) {
                    false
                }
                if (isUnchanged) {
                    return cachedAlbumArt to cachedAlbumArtLite
                }
            }
            val albumArtBase64 = try {
                val outputStream = ByteArrayOutputStream()
                // Compress to a smaller size to avoid large payloads
                albumArtBitmap.compress(Bitmap.CompressFormat.JPEG, 50, outputStream)
                Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
            } catch (_: Exception) {
                null
            }
            val albumArtLiteBase64 = try {
                val outputStream = ByteArrayOutputStream()
                // Scale down to 80x80 and lower quality for BLE
                val scaled = Bitmap.createScaledBitmap(albumArtBitmap, 80, 80, true)
                try {
                    scaled.compress(Bitmap.CompressFormat.JPEG, 30, outputStream)
                    Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
                } finally {
                    if (scaled !== albumArtBitmap) {
                        scaled.recycle()
                    }
                }
            } catch (_: Exception) {
                null
            }
            synchronized(albumArtCacheLock) {
                cachedArtKey = artKey
                cachedArtBitmap = albumArtBitmap
                cachedAlbumArt = albumArtBase64
                cachedAlbumArtLite = albumArtLiteBase64
            }
            return albumArtBase64 to albumArtLiteBase64
        }

        private fun isMediaRelatedNotification(sbn: StatusBarNotification): Boolean {
            if (currentMediaInfo == null) return true
            val notification = sbn.notification ?: return false
            return notification.category == Notification.CATEGORY_TRANSPORT ||
                notification.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true ||
                sbn.packageName == lastMediaPackageName
        }

        // System packages to ignore
        private val SYSTEM_PACKAGES = setOf(
            "android",
            "com.android.systemui",
            "com.android.providers.downloads",
            "com.google.android.gms",
            "com.android.vending"
        )

        // Only attach like status for these media apps
        private val ALLOWED_PACKAGES = setOf(
            "com.google.android.apps.youtube.music", // YouTube Music
            "com.spotify.music" // Spotify
        )

        fun getInstance(): MediaNotificationListener? {
            return serviceInstance
        }

        fun getMediaInfo(context: Context): MediaInfo {
            // Respect global toggle; if disabled, return empty media
            if (!isNowPlayingEnabled) {
                return MediaInfo(false, "", "", null, null, 0L, 0L, 0L, false, "none")
            }
            return try {
                val mediaSessionManager =
                    context.getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager

                val componentName = ComponentName(context, MediaNotificationListener::class.java)

                val activeSessions = try {
                    mediaSessionManager.getActiveSessions(componentName)
                } catch (e: SecurityException) {
                    Log.w(TAG, "SecurityException getting active sessions: ${e.message}")
                    emptyList()
                }

                // Log.d(TAG, "Found ${activeSessions.size} active media sessions")

                if (activeSessions.isNotEmpty()) {
                    for (controller in activeSessions) {
                        try {
                            if (controller.packageName == context.packageName || excludedMediaPackages.contains(controller.packageName)) {
                                continue
                            }
                        } catch (_: Exception) {
                        }

                        val metadata = controller.metadata
                        val playbackState = controller.playbackState

                        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
                        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
                        val isPlaying = playbackState?.state == PlaybackState.STATE_PLAYING
                        val durationMs =
                            metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
                        val positionMs = playbackState?.position ?: 0L
                        val positionTimestampMs = System.currentTimeMillis()
                        val isBuffering = when (playbackState?.state) {
                            PlaybackState.STATE_BUFFERING,
                            PlaybackState.STATE_CONNECTING -> true

                            else -> false
                        }

                        val albumArtBitmap =
                            metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

                        // Log.d(TAG, "Media session - Title: $title, Artist: $artist, Playing: $isPlaying, State: ${playbackState?.state}")

                        // Determine like status; apply app filter and strict positive-only like detection
                        val (detectedStatus, source) = determineLikeStatusWithSource(
                            context,
                            controller
                        )
                        var likeStatus = detectedStatus

                        // If filtered by app, force none and skip cache
                        if (source == "appfilter") {
                            likeStatus = "none"
                        }

                        // Return the first session that has media info or is playing
                        if (title.isNotEmpty() || artist.isNotEmpty() || isPlaying) {
                            lastMediaPackageName = controller.packageName
                            val artKey = "${controller.packageName}|$title|$artist|$durationMs"
                            val (albumArtBase64, albumArtLiteBase64) = encodeAlbumArt(artKey, albumArtBitmap)
                            return MediaInfo(
                                isPlaying = isPlaying,
                                title = title,
                                artist = artist,
                                albumArt = albumArtBase64,
                                albumArtLite = albumArtLiteBase64,
                                durationMs = durationMs,
                                positionMs = positionMs,
                                positionTimestampMs = positionTimestampMs,
                                isBuffering = isBuffering,
                                likeStatus = likeStatus
                            )
                        }
                    }
                }

                // Return current cached info if no active sessions but we have cached data
                currentMediaInfo?.let { cached ->
                    if (cached.title.isNotEmpty() || cached.artist.isNotEmpty()) {
                        Log.d(TAG, "Using cached media info")
                        return cached.copy(isPlaying = false)
                    }
                }

                // Log.d(TAG, "No media info found")
                MediaInfo(false, "", "", null, null, 0L, 0L, 0L, false, "none")
            } catch (e: Exception) {
                Log.e(TAG, "Error getting media info: ${e.message}")
                MediaInfo(false, "", "", null, null, 0L, 0L, 0L, false, "none")
            }
        }

        private fun determineLikeStatusWithSource(
            context: Context,
            controller: MediaController
        ): Pair<String, String> {
            // Enforce package filter first
            val pkg = controller.packageName
            if (pkg.isNullOrEmpty() || !ALLOWED_PACKAGES.contains(pkg)) {
                return "none" to "appfilter"
            }

            try {
                val md = controller.metadata
                // Prefer explicit user rating/heart/thumbs metadata if present
                val userRating: Rating? = try {
                    md?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
                } catch (_: Exception) {
                    null
                }
                val rating: Rating? = userRating ?: try {
                    md?.getRating(MediaMetadata.METADATA_KEY_RATING)
                } catch (_: Exception) {
                    null
                }
                if (rating != null) {
                    if (rating.isRated) {
                        when (rating.ratingStyle) {
                            Rating.RATING_HEART -> {
                                val liked = try {
                                    rating.hasHeart()
                                } catch (_: Exception) {
                                    false
                                }
                                Log.d(TAG, "Like from HEART rating: $liked")
                                return if (liked) "liked" to "rating" else "not_liked" to "rating"
                            }

                            Rating.RATING_THUMB_UP_DOWN -> {
                                val up = try {
                                    rating.isThumbUp
                                } catch (_: Exception) {
                                    false
                                }
                                Log.d(TAG, "Like from THUMB rating: $up")
                                return if (up) "liked" to "rating" else "not_liked" to "rating"
                            }

                            else -> Log.d(
                                TAG,
                                "Rating present but not mappable (style=${rating.ratingStyle})"
                            )
                        }
                    } else {
                        // Not rated counts as not_liked per requirement
                        Log.d(TAG, "Rating present but not rated -> not_liked")
                        return "not_liked" to "rating"
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to read metadata rating: ${e.message}")
            }

            // For allowed apps: if no positive rating, treat as not_liked
            return "not_liked" to "rating"
        }

        private fun detectLikeStatusForPackage(targetPackage: String?): String {
            val service = getInstance() ?: return "none"
            val notifs = try {
                service.activeNotifications
            } catch (_: Exception) {
                emptyArray<StatusBarNotification>()
            }
            if (notifs.isEmpty()) return "none"

            // Look for notification from the target package first, then others
            val candidates =
                notifs.filter { it.packageName == targetPackage } + notifs.filter { it.packageName != targetPackage }

            for (sbn in candidates) {
                val n = sbn.notification
                val actions = n.actions ?: continue
                // Debug log action titles and semantic actions for inspection
                try {
                    actions.forEachIndexed { idx, act ->
                        Log.d(
                            TAG,
                            "Notif action[$idx]: title='${act.title}', semantic=${act.semanticAction}"
                        )
                    }
                } catch (_: Exception) {
                }
                val status = inferLikeStatusFromActions(actions)
                if (status != null) return status
            }
            return "none"
        }

        private fun inferLikeStatusFromActions(actions: Array<Notification.Action>): String? {
            // Priority 1: explicit text indicating Unlike/Remove -> liked
            for (action in actions) {
                val title = action.title?.toString()?.lowercase()?.trim() ?: ""
                if (title.isEmpty()) continue
                if (title.contains("unlike") || title.contains("remove from liked") || title.contains(
                        "remove like"
                    ) || title == "liked"
                ) {
                    return "liked"
                }
            }
            // Priority 2: semantic thumbs up/down if titles are missing
            for (action in actions) {
                val sem = action.semanticAction
                if (sem == Notification.Action.SEMANTIC_ACTION_THUMBS_DOWN) {
                    return "liked" // apps often show "unlike" when already liked
                }
            }
            for (action in actions) {
                val title = action.title?.toString()?.lowercase()?.trim() ?: ""
                val sem = action.semanticAction
                if (title.contains("like") || title.contains("favorite") || title.contains("favourite") ||
                    title.contains("❤") || title.contains("♥") ||
                    sem == Notification.Action.SEMANTIC_ACTION_THUMBS_UP
                ) {
                    return "not_liked"
                }
            }
            return null
        }

        // Build a track key using most stable metadata available
        private fun buildTrackKey(controller: MediaController): String? {
            return try {
                val pkg = controller.packageName ?: return null
                val md = controller.metadata ?: return null
                val mediaId = md.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
                val title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
                val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
                val album = md.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
                val base = if (!mediaId.isNullOrEmpty()) mediaId else listOf(
                    title,
                    artist,
                    album
                ).joinToString("|")
                if (base.isBlank()) null else "$pkg|$base"
            } catch (_: Exception) {
                null
            }
        }

        private fun getCachedLikeStatusFor(controller: MediaController): String {
            val key = buildTrackKey(controller) ?: return "none"
            synchronized(likeStatusCache) {
                return likeStatusCache[key] ?: "none"
            }
        }

        private fun updateCachedLikeStatusFor(controller: MediaController, status: String) {
            val key = buildTrackKey(controller) ?: return
            synchronized(likeStatusCache) {
                likeStatusCache[key] = status
                // Trim cache to 100 entries
                if (likeStatusCache.size > 100) {
                    val it = likeStatusCache.entries.iterator()
                    if (it.hasNext()) {
                        it.next()
                        it.remove()
                    }
                }
            }
        }

        // Public helpers for other components
        fun setCachedLikeStatusForCurrent(context: Context, status: String): Boolean {
            return try {
                val msm = context.getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
                val componentName = ComponentName(context, MediaNotificationListener::class.java)
                val sessions = try {
                    msm.getActiveSessions(componentName)
                } catch (_: Exception) {
                    emptyList()
                }
                val controller =
                    sessions.firstOrNull { it.playbackState?.actions != 0L } ?: return false
                updateCachedLikeStatusFor(controller, status)
                true
            } catch (_: Exception) {
                false
            }
        }

        fun pauseMediaListener() {
            isMediaListenerPaused = true
            Log.d(TAG, "Media listener paused - receiving playing media from Mac")
        }

        fun resumeMediaListener() {
            // Don't resume if globally disabled
            if (!isNowPlayingEnabled) return
            isMediaListenerPaused = false
            Log.d(TAG, "Media listener resumed")
        }
    }

    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)
    private lateinit var dataStoreManager: DataStoreManager

    // Cache to store last 5 notifications
    private val notificationCache = LinkedList<Pair<String, String>>()
    private val maxCache = 1

    @Volatile
    private var cachedNotificationApps: List<com.sameerasw.airsync.domain.model.NotificationApp>? = null

    override fun onCreate() {
        super.onCreate()
        dataStoreManager = DataStoreManager(this)
        serviceInstance = this

        // Load the persisted now playing setting
        serviceScope.launch {
            try {
                val enabled = dataStoreManager.getSendNowPlayingEnabled().first()
                isNowPlayingEnabled = enabled
                if (!enabled) {
                    isMediaListenerPaused = true
                }
                Log.d(TAG, "Initialized now playing setting: $enabled")
            } catch (_: Exception) {
            }
        }

        // Keep notification app preferences cached in memory instead of reading DataStore per notification
        serviceScope.launch {
            try {
                dataStoreManager.getNotificationApps().collect { apps ->
                    cachedNotificationApps = apps
                }
            } catch (_: Exception) {
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.d(TAG, "Notification listener connected - Ready to sync notifications")
        // Start AirSyncService scanning when listener connects (effectively on boot)
        try {
            AirSyncService.startScanning(applicationContext)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start AirSyncService from listener", e)
        }

        // Re-register notifications that were already in the shade before this
        // process started. Without this, actions and dismissals coming from the
        // client fail with "not found" for every notification that predates the
        // listener connecting. The persisted key->id mapping recovers the exact
        // ID the client already holds even when the notification was updated
        // since (its postTime — embedded in generated IDs — changes on update,
        // while sbn.key stays stable).
        try {
            val currentKeys = mutableSetOf<String>()
            activeNotifications?.forEach { sbn ->
                currentKeys.add(sbn.key)
                val title = sbn.notification?.extras?.getString(Notification.EXTRA_TITLE) ?: ""
                val notificationId = NotificationDismissalUtil.getIdBySystemKey(sbn.key)
                    ?: NotificationDismissalUtil.getPersistedIdBySystemKey(sbn.key)
                    ?: NotificationDismissalUtil.generateNotificationId(
                        sbn.packageName,
                        title,
                        sbn.postTime
                    )
                NotificationDismissalUtil.storeNotification(notificationId, sbn)
            }
            NotificationDismissalUtil.prunePersistedMappings(currentKeys)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to restore active notifications on listener connect", e)
        }

        updateMediaInfo()
        WebSocketUtil.registerConnectionStatusListener(existingSyncListener)
    }

    private val existingSyncListener: (Boolean) -> Unit = { connected ->
        if (connected) {
            serviceScope.launch {
                delay(EXISTING_SYNC_DELAY_MS)
                syncExistingNotifications()
            }
        }
    }

    fun syncExistingNotifications() {
        serviceScope.launch {
            if (!WebSocketUtil.isConnected()) return@launch
            if (!dataStoreManager.getSyncExistingNotifications().first()) return@launch
            val current = try {
                activeNotifications
            } catch (e: Exception) {
                Log.w(TAG, "Unable to read active notifications: ${e.message}")
                null
            } ?: return@launch
            current
                .filter {
                    it.notification.flags and
                        (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_GROUP_SUMMARY) == 0
                }
                .sortedBy { it.postTime }
                .forEach {
                    processNotificationForSync(it, existing = true)
                    delay(EXISTING_SYNC_SPACING_MS)
                }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        WebSocketUtil.unregisterConnectionStatusListener(existingSyncListener)
        Log.d(TAG, "Notification listener disconnected")

        serviceJob.cancel()
        WebSocketUtil.cleanup()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val calledAt = System.currentTimeMillis()
        val calledAtMono = SystemClock.elapsedRealtime()
        super.onNotificationPosted(sbn)
        if (!WebSocketUtil.isConnected()) {
            return
        }
        sbn?.let { notification ->
            Log.d(
                TAG,
                "Notification posted: ${notification.packageName} - ${
                    notification.notification?.extras?.getString(Notification.EXTRA_TITLE)
                }"
            )

            // Skip media processing if media listener is paused, globally disabled, or notification is unrelated to media
            if (!isMediaListenerPaused && isNowPlayingEnabled && isMediaRelatedNotification(notification)) {
                // Update media info and check for changes (includes like status)
                val previousMediaInfo = currentMediaInfo
                updateMediaInfo()

                // If media info changed, trigger sync
                if (hasSignificantMediaChange(previousMediaInfo, currentMediaInfo)) {
                    Log.d(TAG, "Media info changed, triggering sync")
                    SyncManager.onMediaStateChanged(this)
                }
            } else {
                Log.d(
                    TAG,
                    "Skipping media state change processing (paused/disabled/non-media)"
                )
            }

            // Always process notification for sync (non-media notifications)
            processNotificationForSync(notification, calledAt = calledAt, calledAtMono = calledAtMono)
        }
    }

    // The framework calls this overload and its default forwards to the shorter ones, so handle removals here only.
    override fun onNotificationRemoved(
        sbn: StatusBarNotification,
        rankingMap: RankingMap,
        reason: Int
    ) {
        super.onNotificationRemoved(sbn, rankingMap, reason)
        if (!WebSocketUtil.isConnected()) {
            return
        }
        handleNotificationRemoval(sbn)
    }

    private fun handleNotificationRemoval(sbn: StatusBarNotification) {
        Log.d(TAG, "Notification removed: ${sbn.packageName}")

        // Skip media processing if media listener is paused, globally disabled, or notification is unrelated to media
        if (!isMediaListenerPaused && isNowPlayingEnabled && isMediaRelatedNotification(sbn)) {
            // Update media info and check for changes
            val previousMediaInfo = currentMediaInfo
            updateMediaInfo()

            // If media info changed, trigger sync
            if (hasSignificantMediaChange(previousMediaInfo, currentMediaInfo)) {
                Log.d(TAG, "Media info changed after notification removal, triggering sync")
                SyncManager.onMediaStateChanged(this)
            }
        } else {
            Log.d(
                TAG,
                "Skipping media state change processing after removal (paused/disabled/non-media)"
            )
        }

        // Sync dismissal to Mac
        serviceScope.launch {
            try {
                val id = NotificationDismissalUtil.getIdForSbn(sbn) ?: sbn.key

                // If this dismissal was initiated by our own dismiss request, skip echo
                val wasSuppressed = NotificationDismissalUtil.consumeSuppressed(id)
                if (wasSuppressed) {
                    Log.d(TAG, "Dismissal for $id was suppressed (originated from Mac)")
                    NotificationDismissalUtil.removeFromCaches(id)
                    return@launch
                }

                // Build and send update via WebSocket
                val updateJson = JsonUtil.toSingleLine(
                    JsonUtil.createNotificationUpdateJson(
                        id,
                        dismissed = true,
                        action = "dismiss"
                    )
                )
                WebSocketUtil.sendMessage(updateJson)

                Log.d(TAG, "Sent notification removal sync for $id")

                // Remove from caches since it's gone now
                NotificationDismissalUtil.removeFromCaches(id)
            } catch (e: Exception) {
                Log.e(TAG, "Error syncing notification removal: ${e.message}")
            }
        }
    }

    private fun processNotificationForSync(
        sbn: StatusBarNotification,
        existing: Boolean = false,
        calledAt: Long = System.currentTimeMillis(),
        calledAtMono: Long = SystemClock.elapsedRealtime()
    ) {
        val testSeq = if (sbn.packageName == packageName) TestSender.seqOf(sbn.notification.channelId, sbn.notification.extras) else null
        serviceScope.launch {
            try {
                // Skip notifications from AirSync itself to prevent feedback loops
                if (sbn.packageName == packageName && testSeq == null) {
                    return@launch
                }

                // Skip Phone app notifications - call handling is done via BroadcastReceiver
                if (sbn.packageName == "com.google.android.dialer") {
                    Log.d(
                        TAG,
                        "Skipping Phone app notification - call handling via BroadcastReceiver"
                    )
                    return@launch
                }

                // Check if notification sync is enabled
                val isSyncEnabled = dataStoreManager.getNotificationSyncEnabled().first()
                if (!isSyncEnabled) {
                    Log.d(TAG, "Notification sync is disabled, skipping notification")
                    return@launch
                }

                // Check if this specific app is enabled for notifications
                val notificationApps = cachedNotificationApps
                    ?: dataStoreManager.getNotificationApps().first().also {
                        cachedNotificationApps = it
                    }
                val appSettings = notificationApps.find { it.packageName == sbn.packageName }

                // If app settings exist and it's disabled, skip
                if (appSettings != null && !appSettings.isEnabled) {
                    Log.d(TAG, "App ${sbn.packageName} is disabled for notifications, skipping")
                    return@launch
                }

                // Skip system notifications and media-only notifications
                if (shouldSkipNotification(sbn)) {
                    Log.d(TAG, "Skipping notification from ${sbn.packageName}")
                    return@launch
                }

                val notification = sbn.notification
                val extras = notification.extras

                val title = extras.getString(Notification.EXTRA_TITLE) ?: ""
                val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
                val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()

                // Use big text if available, otherwise use regular text
                val body = bigText?.takeIf { it.isNotEmpty() } ?: text

                // Get app name from package name
                val appName = getAppNameFromPackage(sbn.packageName)

                // Only sync if we have meaningful content
                if (title.isNotEmpty() || body.isNotEmpty()) {
                    Log.d(
                        TAG,
                        "Syncing notification - App: $appName, Package: ${sbn.packageName}, Title: $title, Body: $body"
                    )

                    // Save the app to our list if it's new (auto-enable new apps)
                    if (appSettings == null && testSeq == null) {
                        Log.d(TAG, "New app detected: ${sbn.packageName}, adding to preferences")
                        saveNewAppToPreferences(sbn.packageName, appName)
                    }

                    // Check for duplicate notifications
                    if (!existing && isDuplicateNotification(sbn.packageName, body)) {
                        Log.d(TAG, "Duplicate notification detected, skipping sync: $title")
                        return@launch
                    }

                    // Retrieve existing notification ID (in-memory, then persisted
                    // from a previous process) or generate a new one
                    val notificationId = NotificationDismissalUtil.getIdBySystemKey(sbn.key)
                        ?: NotificationDismissalUtil.getPersistedIdBySystemKey(sbn.key)
                        ?: NotificationDismissalUtil.generateNotificationId(
                            sbn.packageName,
                            title,
                            sbn.postTime
                        )

                    // Store notification for potential dismissal or actions
                    NotificationDismissalUtil.storeNotification(notificationId, sbn)
                    TimingLog.notificationPosted(notificationId, sbn.postTime, calledAt, calledAtMono, testSeq ?: -1)

                    // Extract actions: button or reply
                    val actions = mutableListOf<Pair<String, String>>()
                    try {
                        val notifActions = notification.actions
                        if (notifActions != null) {
                            for (action in notifActions) {
                                val hasReply =
                                    action.remoteInputs?.any { it.allowFreeFormInput } == true
                                val type = if (hasReply) "reply" else "button"
                                val name = action.title?.toString() ?: "Action"
                                actions.add(name to type)
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to extract actions: ${e.message}")
                    }

                    // Check for progress bar extras
                    var progress: Int? = null
                    var progressMax: Int? = null
                    var progressIndeterminate: Boolean? = null
                    val ongoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0

                    try {
                        val hasProgress = extras.containsKey(Notification.EXTRA_PROGRESS) ||
                                extras.containsKey(Notification.EXTRA_PROGRESS_MAX)
                        if (hasProgress) {
                            val maxVal = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
                            val progressVal = extras.getInt(Notification.EXTRA_PROGRESS, 0)
                            val indeterminateVal = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)

                            if (maxVal > 0 || indeterminateVal) {
                                progress = progressVal
                                progressMax = maxVal
                                progressIndeterminate = indeterminateVal
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to parse notification progress: ${e.message}")
                    }

                    // Get notification priority (alerting vs silent)
                    var priority = getNotificationPriority(sbn)
                    if (progressMax != null || progressIndeterminate == true) {
                        priority = "silent"
                    }

                    // Create notification JSON with actions and progress details
                    val notificationJson = JsonUtil.toSingleLine(
                        JsonUtil.createNotificationJson(
                            id = notificationId,
                            title = title,
                            body = body,
                            app = appName,
                            packageName = sbn.packageName,
                            priority = priority,
                            actions = actions,
                            progress = progress,
                            progressMax = progressMax,
                            progressIndeterminate = progressIndeterminate,
                            ongoing = ongoing,
                            existing = existing
                        )
                    )

                    Log.d(TAG, "Preparing to send notification: $notificationJson")

                    Log.d(TAG, "Sending notification via WS/BLE")
                    val success = WebSocketUtil.sendMessage(notificationJson)
                    if (success) {
                        Log.d(
                            TAG,
                            "Notification sent successfully"
                        )
                    } else {
                        Log.e(TAG, "Failed to send notification")
                    }
                } else {
                    Log.d(TAG, "Skipping empty notification from ${sbn.packageName}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error processing notification: ${e.message}")
            }
        }
    }

    private fun updateMediaInfo() {
        currentMediaInfo = getMediaInfo(this)
        Log.d(TAG, "Updated media info: $currentMediaInfo")
    }

    private fun isDuplicateNotification(packageName: String, body: String?): Boolean {
        if (body == null) return false

        synchronized(notificationCache) {
            // Check if the notification is already in the cache
            val isDuplicate = notificationCache.any { it.first == packageName && it.second == body }

            // If not a duplicate, add it to the cache
            if (!isDuplicate) {
                if (notificationCache.size >= maxCache) {
                    notificationCache.removeFirst() // Remove the oldest notification
                }
                notificationCache.add(Pair(packageName, body))
            }

            return isDuplicate
        }
    }

    private fun getNotificationPriority(sbn: StatusBarNotification): String {
        return try {
            val ranking = Ranking()
            if (currentRanking.getRanking(sbn.key, ranking)) {
                val importance = ranking.importance
                if (importance >= NotificationManager.IMPORTANCE_DEFAULT) {
                    "alerting"
                } else {
                    "silent"
                }
            } else {
                "alerting" // Default to alerting if ranking not found
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting notification priority: ${e.message}")
            "alerting"
        }
    }

    private fun shouldSkipNotification(sbn: StatusBarNotification): Boolean {
        // Skip system packages
        return SYSTEM_PACKAGES.contains(sbn.packageName)
    }

    private fun getAppNameFromPackage(packageName: String): String {
        return try {
            val applicationInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(applicationInfo).toString()
        } catch (e: Exception) {
            packageName
        }
    }

    private suspend fun saveNewAppToPreferences(packageName: String, appName: String) {
        try {
            val currentApps = dataStoreManager.getNotificationApps().first().toMutableList()
            val isSystemApp = try {
                val applicationInfo = packageManager.getApplicationInfo(packageName, 0)
                (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            } catch (e: Exception) {
                false
            }

            val newApp = com.sameerasw.airsync.domain.model.NotificationApp(
                packageName = packageName,
                appName = appName,
                isEnabled = true,
                isSystemApp = isSystemApp,
                lastUpdated = System.currentTimeMillis()
            )

            currentApps.add(newApp)
            dataStoreManager.saveNotificationApps(currentApps)
        } catch (e: Exception) {
            Log.e(TAG, "Error saving new app to preferences", e)
        }
    }
}
