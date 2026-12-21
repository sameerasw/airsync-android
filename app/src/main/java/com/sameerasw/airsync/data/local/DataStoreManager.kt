package com.sameerasw.airsync.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.sameerasw.airsync.domain.model.ConnectedDevice
import com.sameerasw.airsync.domain.model.NetworkDeviceConnection
import com.sameerasw.airsync.domain.model.NotificationApp
import com.sameerasw.airsync.domain.model.mergeClientIps
import com.sameerasw.airsync.utils.KeyVault
import com.sameerasw.airsync.domain.model.withoutTailscaleIps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "airsync_settings")

class DataStoreManager(private val context: Context) {

    companion object {
        private val IP_ADDRESS = stringPreferencesKey("ip_address")
        private val PORT = stringPreferencesKey("port")
        private val DEVICE_NAME = stringPreferencesKey("device_name")
        private val FIRST_RUN = booleanPreferencesKey("first_run")
        private val PERMISSIONS_CHECKED = booleanPreferencesKey("permissions_checked")
        private val LAST_CONNECTED_PC_NAME = stringPreferencesKey("last_connected_pc_name")
        private val LAST_CONNECTED_PC_IP = stringPreferencesKey("last_connected_pc_ip")
        private val LAST_CONNECTED_PC_PORT = stringPreferencesKey("last_connected_pc_port")
        private val LAST_CONNECTED_TIMESTAMP = stringPreferencesKey("last_connected_timestamp")
        private val LAST_CONNECTED_PC_PLUS = booleanPreferencesKey("last_connected_pc_plus")
        private val LAST_CONNECTED_SYMMETRIC_KEY =
            stringPreferencesKey("last_connected_symmetric_key")
        private val LAST_CONNECTED_MODEL = stringPreferencesKey("last_connected_model")
        private val LAST_CONNECTED_DEVICE_TYPE = stringPreferencesKey("last_connected_device_type")
        private val LAST_SYNC_TIME = stringPreferencesKey("last_sync_time")

        // Essentials island provider
        private val ISLAND_SHOW_BATTERY = booleanPreferencesKey("island_show_battery")
        private val ISLAND_SHOW_WHEN_DISCONNECTED = booleanPreferencesKey("island_show_when_disconnected")

        // Widget-visible Mac status keys
        private val MAC_BATTERY_LEVEL = intPreferencesKey("mac_battery_level")
        private val MAC_BATTERY_CHARGING = booleanPreferencesKey("mac_battery_charging")
        private val MAC_MUSIC_TITLE = stringPreferencesKey("mac_music_title")
        private val MAC_MUSIC_ARTIST = stringPreferencesKey("mac_music_artist")
        private val MAC_WIDGET_REFRESH_AT = longPreferencesKey("mac_widget_refresh_at")
        private val NOTIFICATION_SYNC_ENABLED = booleanPreferencesKey("notification_sync_enabled")
        private val DEVELOPER_MODE = booleanPreferencesKey("developer_mode")
        private val DEVELOPER_MODE_VISIBLE = booleanPreferencesKey("developer_mode_visible")
        private val CLIPBOARD_SYNC_ENABLED = booleanPreferencesKey("clipboard_sync_enabled")
        private val CLIPBOARD_HISTORY_ENABLED = booleanPreferencesKey("clipboard_history_enabled")
        private val SHIZUKU_CLIPBOARD_CONSENT = booleanPreferencesKey("shizuku_clipboard_consent")
        private val EXTERNAL_CONTROL_TOKEN = stringPreferencesKey("external_control_token")
        private val EXTERNAL_CONTROL_ENABLED = booleanPreferencesKey("external_control_enabled")

        // Consent and secrets stay on the device: they never go into the settings export
        private val DEVICE_BOUND_KEYS = setOf(
            SHIZUKU_CLIPBOARD_CONSENT.name,
            EXTERNAL_CONTROL_TOKEN.name,
            EXTERNAL_CONTROL_ENABLED.name,
            LAST_CONNECTED_SYMMETRIC_KEY.name
        )
        private const val PAIRING_KEY_SUFFIX = "_symmetric_key"
        private val ICON_SYNC_COUNT = stringPreferencesKey("icon_sync_count")
        private val LAST_ICON_SYNC_DATE = stringPreferencesKey("last_icon_sync_date")
        private val USER_MANUALLY_DISCONNECTED = booleanPreferencesKey("user_manually_disconnected")
        private val APP_PAUSED = booleanPreferencesKey("app_paused")

        // Auto reconnect toggle
        private val AUTO_RECONNECT_ENABLED = booleanPreferencesKey("auto_reconnect_enabled")

        // Continue Browsing feature toggle
        private val CONTINUE_BROWSING_ENABLED = booleanPreferencesKey("continue_browsing_enabled")

        // Send now playing toggle
        private val SEND_NOW_PLAYING_ENABLED = booleanPreferencesKey("send_now_playing_enabled")

        // Excluded media packages preference
        private val EXCLUDED_MEDIA_PACKAGES = stringPreferencesKey("excluded_media_packages")

        // Keep previous link toggle
        private val KEEP_PREVIOUS_LINK_ENABLED = booleanPreferencesKey("keep_previous_link_enabled")

        // Always show in Smartspacer toggle
        private val SMARTSPACER_SHOW_WHEN_DISCONNECTED =
            booleanPreferencesKey("smartspacer_show_when_disconnected")
        private val EXPAND_NETWORKING_ENABLED = booleanPreferencesKey("expand_networking_enabled")

        // Mac Media controls toggle (for user-initiated proof for Play Store)
        private val MAC_MEDIA_CONTROLS_ENABLED = booleanPreferencesKey("mac_media_controls_enabled")

        // Essentials Bridge
        private val ESSENTIALS_CONNECTION_ENABLED =
            booleanPreferencesKey("essentials_connection_enabled")

        private val DEFAULT_TAB = stringPreferencesKey("default_tab")
        private val FIRST_MAC_CONNECTION_TIME = longPreferencesKey("first_mac_connection_time")
        private val LAST_PROMPT_DISMISSED_VERSION =
            intPreferencesKey("last_prompt_dismissed_version")
        private val HAS_RATED_APP = booleanPreferencesKey("has_rated_app")


        // Call monitoring preferences
        private val CALL_SYNC_ENABLED = booleanPreferencesKey("call_sync_enabled")
        private val DEVICE_DISCOVERY_ENABLED = booleanPreferencesKey("device_discovery_enabled")
        private val LAST_CALL_SYNC_TIMESTAMP = longPreferencesKey("last_call_sync_timestamp")
        private val DEVICE_ID = stringPreferencesKey("device_id")
        private val USE_BLUR = booleanPreferencesKey("use_blur")
        private val USE_RIPPLE = booleanPreferencesKey("use_ripple")
        private val PITCH_BLACK_THEME = booleanPreferencesKey("pitch_black_theme")
        private val QUICK_SHARE_ENABLED = booleanPreferencesKey("quick_share_enabled")
        private val FILE_ACCESS_ENABLED = booleanPreferencesKey("file_access_enabled")

        // Widget preferences
        private val WIDGET_TRANSPARENCY =
            androidx.datastore.preferences.core.floatPreferencesKey("widget_transparency")

        private val REMOTE_FLIPPED = booleanPreferencesKey("remote_flipped")

        private val BLE_SYNC_ENABLED = booleanPreferencesKey("ble_sync_enabled")
        private val BLE_AUTO_CONNECT_ENABLED = booleanPreferencesKey("ble_auto_connect_enabled")
        private val NOTIFY_ON_CRASH = booleanPreferencesKey("notify_on_crash")
        private val LIVE_UPDATES_ENABLED = booleanPreferencesKey("live_updates_enabled")
        private val LIVE_UPDATES_SHOW_TEXT = booleanPreferencesKey("live_updates_show_text")
        private val SYNC_EXISTING_NOTIFICATIONS = booleanPreferencesKey("sync_existing_notifications")
        private val HIDE_NOTIFICATION_WHEN_DISCONNECTED = booleanPreferencesKey("hide_notification_when_disconnected")

        private const val NETWORK_DEVICES_PREFIX = "network_device_"
        private const val NETWORK_CONNECTIONS_PREFIX = "network_connections_"

        private var instance: DataStoreManager? = null

        fun getInstance(context: Context): DataStoreManager {
            return instance ?: DataStoreManager(context).also {
                instance = it
                CoroutineScope(Dispatchers.IO).launch { it.encryptStoredPairingKeys() }
            }
        }
    }

    suspend fun saveIpAddress(ipAddress: String) {
        context.dataStore.edit { preferences ->
            preferences[IP_ADDRESS] = ipAddress
        }
    }

    fun getIpAddress(): Flow<String> {
        return context.dataStore.data.map { preferences ->
            preferences[IP_ADDRESS] ?: ""
        }
    }

    suspend fun savePort(port: String) {
        context.dataStore.edit { preferences ->
            preferences[PORT] = port
        }
    }

    fun getPort(): Flow<String> {
        return context.dataStore.data.map { preferences ->
            preferences[PORT] ?: "6996"
        }
    }

    suspend fun saveDeviceName(deviceName: String) {
        context.dataStore.edit { preferences ->
            preferences[DEVICE_NAME] = deviceName
        }
    }

    fun getDeviceName(): Flow<String> {
        return context.dataStore.data.map { preferences ->
            preferences[DEVICE_NAME] ?: ""
        }
    }

    suspend fun setFirstRun(isFirstRun: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[FIRST_RUN] = isFirstRun
        }
    }

    fun getFirstRun(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[FIRST_RUN] != false
        }
    }

    suspend fun setPermissionsChecked(checked: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PERMISSIONS_CHECKED] = checked
        }
    }

    fun getPermissionsChecked(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[PERMISSIONS_CHECKED] == true
        }
    }

    suspend fun setNotificationSyncEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[NOTIFICATION_SYNC_ENABLED] = enabled
        }
    }

    fun getNotificationSyncEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[NOTIFICATION_SYNC_ENABLED] != false // Default to enabled
        }
    }

    suspend fun setClipboardSyncEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[CLIPBOARD_SYNC_ENABLED] = enabled
        }
    }

    fun getClipboardSyncEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[CLIPBOARD_SYNC_ENABLED] != false // Default to enabled
        }
    }

    suspend fun setExternalControlEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[EXTERNAL_CONTROL_ENABLED] = enabled
        }
    }

    fun getExternalControlEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[EXTERNAL_CONTROL_ENABLED] == true
        }
    }

    suspend fun setExternalControlToken(token: String) {
        context.dataStore.edit { preferences ->
            preferences[EXTERNAL_CONTROL_TOKEN] = token.trim()
        }
    }

    fun getExternalControlToken(): Flow<String> {
        return context.dataStore.data.map { preferences ->
            preferences[EXTERNAL_CONTROL_TOKEN].orEmpty()
        }
    }

    suspend fun setShizukuClipboardConsent(granted: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[SHIZUKU_CLIPBOARD_CONSENT] = granted
        }
    }

    fun getShizukuClipboardConsent(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[SHIZUKU_CLIPBOARD_CONSENT] == true
        }
    }

    suspend fun setClipboardHistoryEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[CLIPBOARD_HISTORY_ENABLED] = enabled
        }
    }

    fun getClipboardHistoryEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[CLIPBOARD_HISTORY_ENABLED] != false // Default to enabled
        }
    }

    // Auto Reconnect toggle
    suspend fun setAutoReconnectEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[AUTO_RECONNECT_ENABLED] = enabled
        }
    }

    fun getAutoReconnectEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[AUTO_RECONNECT_ENABLED] != false // Default to enabled
        }
    }

    // Continue Browsing toggle
    suspend fun setContinueBrowsingEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[CONTINUE_BROWSING_ENABLED] = enabled
        }
    }

    fun getContinueBrowsingEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[CONTINUE_BROWSING_ENABLED] != false // Default to enabled
        }
    }

    // Send now playing toggle
    suspend fun setSendNowPlayingEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[SEND_NOW_PLAYING_ENABLED] = enabled
        }
    }

    fun getSendNowPlayingEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[SEND_NOW_PLAYING_ENABLED] != false // Default to enabled
        }
    }

    // Excluded media packages
    suspend fun setExcludedMediaPackages(packages: Set<String>) {
        context.dataStore.edit { preferences ->
            preferences[EXCLUDED_MEDIA_PACKAGES] = packages.joinToString(",")
        }
    }

    fun getExcludedMediaPackages(): Flow<Set<String>> {
        return context.dataStore.data.map { preferences ->
            val raw = preferences[EXCLUDED_MEDIA_PACKAGES] ?: ""
            if (raw.isBlank()) emptySet() else raw.split(",").toSet()
        }
    }

    // Keep previous link toggle
    suspend fun setKeepPreviousLinkEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[KEEP_PREVIOUS_LINK_ENABLED] = enabled
        }
    }

    fun getKeepPreviousLinkEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[KEEP_PREVIOUS_LINK_ENABLED] != false // Default to enabled
        }
    }

    // Always show in Smartspacer toggle
    suspend fun setSmartspacerShowWhenDisconnected(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[SMARTSPACER_SHOW_WHEN_DISCONNECTED] = enabled
        }
    }

    fun getSmartspacerShowWhenDisconnected(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[SMARTSPACER_SHOW_WHEN_DISCONNECTED] ?: false
        }
    }

    suspend fun setExpandNetworkingEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[EXPAND_NETWORKING_ENABLED] = enabled
            if (!enabled) removeSavedTailscaleIps(prefs)
        }
    }

    suspend fun encryptStoredPairingKeys() {
        try {
            context.dataStore.edit { prefs ->
                prefs.asMap().entries
                    .filter { (key, value) ->
                        value is String && !KeyVault.isEncrypted(value) &&
                            (key.name == LAST_CONNECTED_SYMMETRIC_KEY.name || key.name.endsWith(PAIRING_KEY_SUFFIX))
                    }
                    .forEach { (key, value) ->
                        prefs[stringPreferencesKey(key.name)] = KeyVault.encrypt(value as String)
                    }
            }
        } catch (e: Exception) {
            android.util.Log.e("DataStoreManager", "Could not encrypt stored pairing keys", e)
        }
    }

    private fun removeSavedTailscaleIps(prefs: MutablePreferences) {
        val keys = prefs.asMap().keys.map { it.name }.filter { it.startsWith(NETWORK_CONNECTIONS_PREFIX) }
        for (name in keys) {
            val key = stringPreferencesKey(name)
            val saved = try {
                JSONObject(prefs[key] ?: continue)
            } catch (_: Exception) {
                continue
            }
            val cleaned = JSONObject()
            saved.keys().forEach { network ->
                val ips = withoutTailscaleIps(saved.getString(network))
                if (ips.isNotEmpty()) cleaned.put(network, ips)
            }
            prefs[key] = cleaned.toString()
        }
    }

    fun getExpandNetworkingEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { prefs ->
            prefs[EXPAND_NETWORKING_ENABLED] ?: false
        }
    }

    suspend fun setMacMediaControlsEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[MAC_MEDIA_CONTROLS_ENABLED] = enabled
        }
    }

    fun getMacMediaControlsEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { prefs ->
            prefs[MAC_MEDIA_CONTROLS_ENABLED] ?: true // Default to true
        }
    }

    suspend fun setUseBlurEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[USE_BLUR] = enabled
        }
    }

    fun getUseBlurEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[USE_BLUR] ?: true // Default to enabled
        }
    }

    suspend fun setPitchBlackThemeEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PITCH_BLACK_THEME] = enabled
        }
    }

    fun getPitchBlackThemeEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[PITCH_BLACK_THEME] ?: false // Default to disabled
        }
    }



    suspend fun setQuickShareEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[QUICK_SHARE_ENABLED] = enabled
        }
    }

    fun isQuickShareEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[QUICK_SHARE_ENABLED] ?: false // Default to disabled
        }
    }

    suspend fun setFileAccessEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[FILE_ACCESS_ENABLED] = enabled
        }
    }

    fun isFileAccessEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[FILE_ACCESS_ENABLED] != false // Default to enabled
        }
    }

    suspend fun setDefaultTab(tab: String) {
        context.dataStore.edit { prefs ->
            prefs[DEFAULT_TAB] = tab
        }
    }

    fun getDefaultTab(): Flow<String> {
        return context.dataStore.data.map { prefs ->
            prefs[DEFAULT_TAB] ?: "dynamic"
        }
    }

    suspend fun setFirstMacConnectionTime(time: Long) {
        context.dataStore.edit { prefs ->
            if (prefs[FIRST_MAC_CONNECTION_TIME] == null) {
                prefs[FIRST_MAC_CONNECTION_TIME] = time
            }
        }
    }

    fun getFirstMacConnectionTime(): Flow<Long> {
        return context.dataStore.data.map { prefs ->
            prefs[FIRST_MAC_CONNECTION_TIME] ?: 0L
        }
    }

    suspend fun setLastPromptDismissedVersion(version: Int) {
        context.dataStore.edit { prefs ->
            prefs[LAST_PROMPT_DISMISSED_VERSION] = version
        }
    }

    fun getLastPromptDismissedVersion(): Flow<Int> {
        return context.dataStore.data.map { prefs ->
            prefs[LAST_PROMPT_DISMISSED_VERSION] ?: -1
        }
    }

    suspend fun setHasRatedApp(hasRated: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[HAS_RATED_APP] = hasRated
        }
    }

    fun hasRatedApp(): Flow<Boolean> {
        return context.dataStore.data.map { prefs ->
            prefs[HAS_RATED_APP] ?: false
        }
    }

    suspend fun saveLastConnectedDevice(device: ConnectedDevice) {
        context.dataStore.edit { preferences ->
            preferences[LAST_CONNECTED_PC_NAME] = device.name
            preferences[LAST_CONNECTED_PC_IP] = device.ipAddress
            preferences[LAST_CONNECTED_PC_PORT] = device.port
            preferences[LAST_CONNECTED_TIMESTAMP] = device.lastConnected.toString()
            preferences[LAST_CONNECTED_PC_PLUS] = device.isPlus
            device.symmetricKey?.let {
                preferences[LAST_CONNECTED_SYMMETRIC_KEY] = KeyVault.encrypt(it)
            }
            device.model?.let {
                preferences[LAST_CONNECTED_MODEL] = it
            }
            device.deviceType?.let {
                preferences[LAST_CONNECTED_DEVICE_TYPE] = it
            }
            preferences[ICON_SYNC_COUNT] = device.iconSyncCount.toString()
            device.lastIconSyncDate?.let {
                preferences[LAST_ICON_SYNC_DATE] = it
            }
            device.lastSyncTime?.let {
                preferences[LAST_SYNC_TIME] = it.toString()
            }
        }
    }

    fun getLastConnectedDevice(): Flow<ConnectedDevice?> {
        return context.dataStore.data.map { preferences ->
            val name = preferences[LAST_CONNECTED_PC_NAME]
            val ip = preferences[LAST_CONNECTED_PC_IP]
            val port = preferences[LAST_CONNECTED_PC_PORT]
            val timestamp = preferences[LAST_CONNECTED_TIMESTAMP]
            val isPlus = preferences[LAST_CONNECTED_PC_PLUS] ?: false
            val symmetricKey = preferences[LAST_CONNECTED_SYMMETRIC_KEY]?.let { KeyVault.decrypt(it) }
            val model = preferences[LAST_CONNECTED_MODEL]
            val deviceType = preferences[LAST_CONNECTED_DEVICE_TYPE]
            val lastSyncTime = preferences[LAST_SYNC_TIME]?.toLongOrNull()
            val iconSyncCount = preferences[ICON_SYNC_COUNT]?.toIntOrNull() ?: 0
            val lastIconSyncDate = preferences[LAST_ICON_SYNC_DATE]

            if (name != null && ip != null && port != null && timestamp != null) {
                ConnectedDevice(
                    name = name,
                    ipAddress = ip,
                    port = port,
                    lastConnected = timestamp.toLongOrNull() ?: 0L,
                    lastSyncTime = lastSyncTime,
                    isPlus = isPlus,
                    iconSyncCount = iconSyncCount,
                    lastIconSyncDate = lastIconSyncDate,
                    symmetricKey = symmetricKey,
                    model = model,
                    deviceType = deviceType
                )
            } else {
                null
            }
        }
    }

    suspend fun updateLastSyncTime(timestamp: Long) {
        context.dataStore.edit { preferences ->
            preferences[LAST_SYNC_TIME] = timestamp.toString()
        }
    }

    fun getLastSyncTime(): Flow<Long?> {
        return context.dataStore.data.map { preferences ->
            preferences[LAST_SYNC_TIME]?.toLongOrNull()
        }
    }

    // --- Mac status persisted for widget ---
    suspend fun saveMacStatusForWidget(
        batteryLevel: Int,
        isCharging: Boolean,
        title: String,
        artist: String
    ) {
        context.dataStore.edit { preferences ->
            preferences[MAC_BATTERY_LEVEL] = batteryLevel
            preferences[MAC_BATTERY_CHARGING] = isCharging
            preferences[MAC_MUSIC_TITLE] = title
            preferences[MAC_MUSIC_ARTIST] = artist
        }
    }

    suspend fun setMacWidgetRefreshedAt(timestamp: Long) {
        context.dataStore.edit { preferences ->
            preferences[MAC_WIDGET_REFRESH_AT] = timestamp
        }
    }

    fun getMacWidgetRefreshedAt(): Flow<Long?> {
        return context.dataStore.data.map { preferences ->
            preferences[MAC_WIDGET_REFRESH_AT]
        }
    }

    data class MacStatusSnapshot(
        val batteryLevel: Int?,
        val isCharging: Boolean?,
        val title: String?,
        val artist: String?
    )

    fun getMacStatusForWidget(): Flow<MacStatusSnapshot> =
        context.dataStore.data.map { preferences ->
            MacStatusSnapshot(
                batteryLevel = preferences[MAC_BATTERY_LEVEL],
                isCharging = preferences[MAC_BATTERY_CHARGING],
                title = preferences[MAC_MUSIC_TITLE],
                artist = preferences[MAC_MUSIC_ARTIST]
            )
        }

    suspend fun saveNotificationApps(apps: List<NotificationApp>) {
        context.dataStore.edit { preferences ->
            // Clear existing app preferences
            val keysToRemove = preferences.asMap().keys.filter { it.name.startsWith("app_") }
            keysToRemove.forEach { preferences.remove(it) }

            // Save new app preferences
            apps.forEach { app ->
                val enabledKey = booleanPreferencesKey("app_${app.packageName}_enabled")
                val nameKey = stringPreferencesKey("app_${app.packageName}_name")
                val systemKey = booleanPreferencesKey("app_${app.packageName}_system")
                val updatedKey = stringPreferencesKey("app_${app.packageName}_updated")

                preferences[enabledKey] = app.isEnabled
                preferences[nameKey] = app.appName
                preferences[systemKey] = app.isSystemApp
                preferences[updatedKey] = app.lastUpdated.toString()
            }
        }
    }

    fun getNotificationApps(): Flow<List<NotificationApp>> {
        return context.dataStore.data.map { preferences ->
            val apps = mutableListOf<NotificationApp>()
            val packageNames = mutableSetOf<String>()

            // Extract package names from preference keys
            preferences.asMap().keys.forEach { key ->
                if (key.name.startsWith("app_") && key.name.endsWith("_enabled")) {
                    val packageName = key.name.removePrefix("app_").removeSuffix("_enabled")
                    packageNames.add(packageName)
                }
            }

            // Build app objects from preferences
            packageNames.forEach { packageName ->
                val enabledKey = booleanPreferencesKey("app_${packageName}_enabled")
                val nameKey = stringPreferencesKey("app_${packageName}_name")
                val systemKey = booleanPreferencesKey("app_${packageName}_system")
                val updatedKey = stringPreferencesKey("app_${packageName}_updated")

                val isEnabled = preferences[enabledKey] != false
                val appName = preferences[nameKey] ?: packageName
                val isSystemApp = preferences[systemKey] == true
                val lastUpdated = preferences[updatedKey]?.toLongOrNull() ?: 0L

                apps.add(
                    NotificationApp(
                        packageName = packageName,
                        appName = appName,
                        isEnabled = isEnabled,
                        isSystemApp = isSystemApp,
                        lastUpdated = lastUpdated
                    )
                )
            }

            apps.sortedBy { it.appName }
        }
    }

    suspend fun setDeveloperMode(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[DEVELOPER_MODE] = enabled
        }
    }

    fun getDeveloperMode(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[DEVELOPER_MODE] == true // Default to disabled
        }
    }

    suspend fun setDeveloperModeVisible(visible: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[DEVELOPER_MODE_VISIBLE] = visible
        }
    }

    fun getDeveloperModeVisible(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[DEVELOPER_MODE_VISIBLE] == true // Default to hidden
        }
    }

    suspend fun setUserManuallyDisconnected(disconnected: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[USER_MANUALLY_DISCONNECTED] = disconnected
        }
    }

    fun getUserManuallyDisconnected(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[USER_MANUALLY_DISCONNECTED] == true // Default to false
        }
    }

    suspend fun setAppPaused(paused: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[APP_PAUSED] = paused
        }
    }

    fun isAppPaused(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[APP_PAUSED] == true
        }
    }

    suspend fun setWidgetTransparency(alpha: Float) {
        context.dataStore.edit { preferences ->
            preferences[WIDGET_TRANSPARENCY] = alpha
        }
    }

    fun getWidgetTransparency(): Flow<Float> {
        return context.dataStore.data.map { preferences ->
            preferences[WIDGET_TRANSPARENCY] ?: 1f
        }
    }

    suspend fun setRemoteFlipped(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[REMOTE_FLIPPED] = enabled
        }
    }

    fun isRemoteFlipped(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[REMOTE_FLIPPED] ?: false
        }
    }

    suspend fun setNotifyOnCrashEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[NOTIFY_ON_CRASH] = enabled
        }
    }

    fun getNotifyOnCrashEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[NOTIFY_ON_CRASH] != false
        }
    }

    suspend fun setLiveUpdatesEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[LIVE_UPDATES_ENABLED] = enabled
        }
    }

    fun getLiveUpdatesEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[LIVE_UPDATES_ENABLED] ?: false
        }
    }

    suspend fun setLiveUpdatesShowText(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[LIVE_UPDATES_SHOW_TEXT] = enabled
        }
    }

    fun getLiveUpdatesShowText(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[LIVE_UPDATES_SHOW_TEXT] ?: true
        }
    }

    suspend fun setSyncExistingNotifications(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[SYNC_EXISTING_NOTIFICATIONS] = enabled
        }
    }

    fun getSyncExistingNotifications(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[SYNC_EXISTING_NOTIFICATIONS] ?: false
        }
    }

    suspend fun setHideNotificationWhenDisconnected(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[HIDE_NOTIFICATION_WHEN_DISCONNECTED] = enabled
        }
    }

    fun getHideNotificationWhenDisconnected(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[HIDE_NOTIFICATION_WHEN_DISCONNECTED] ?: false
        }
    }

    // Network-aware device connections
    suspend fun saveNetworkDeviceConnection(
        deviceName: String,
        ourIp: String,
        clientIp: String,
        port: String,
        isPlus: Boolean,
        symmetricKey: String?,
        model: String? = null,
        deviceType: String? = null
    ) {
        context.dataStore.edit { preferences ->
            // Load existing connections for this device
            val existingConnectionsJson =
                preferences[stringPreferencesKey("${NETWORK_CONNECTIONS_PREFIX}${deviceName}")]
                    ?: "{}"
            val existingConnections = try {
                val json = JSONObject(existingConnectionsJson)
                val map = mutableMapOf<String, String>()
                json.keys().forEach { key ->
                    map[key] = json.getString(key)
                }
                map
            } catch (_: Exception) {
                mutableMapOf()
            }

            // Add/update the new connection
            val expandNetworking = preferences[EXPAND_NETWORKING_ENABLED] ?: false
            existingConnections[ourIp] =
                if (expandNetworking) mergeClientIps(existingConnections[ourIp], clientIp) else clientIp

            // Convert back to JSON
            val updatedJson = JSONObject(existingConnections).toString()

            // Save device info
            preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_name")] =
                deviceName
            preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_port")] = port
            preferences[booleanPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_plus")] =
                isPlus
            symmetricKey?.let {
                preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_symmetric_key")] =
                    KeyVault.encrypt(it)
            }
            model?.let {
                preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_model")] =
                    it
            }
            deviceType?.let {
                preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_type")] =
                    it
            }
            preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_last_connected")] =
                System.currentTimeMillis().toString()
            preferences[stringPreferencesKey("${NETWORK_CONNECTIONS_PREFIX}${deviceName}")] =
                updatedJson
        }
    }

    fun getNetworkDeviceConnection(deviceName: String): Flow<NetworkDeviceConnection?> {
        return context.dataStore.data.map { preferences ->
            val name =
                preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_name")]
            val port =
                preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_port")]
            val isPlus =
                preferences[booleanPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_plus")]
                    ?: false
            val symmetricKey =
                preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_symmetric_key")]
                    ?.let { KeyVault.decrypt(it) }
            val model =
                preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_model")]
            val deviceType =
                preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_type")]
            val lastConnected =
                preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_last_connected")]?.toLongOrNull()
                    ?: 0L
            val connectionsJson =
                preferences[stringPreferencesKey("${NETWORK_CONNECTIONS_PREFIX}${deviceName}")]
                    ?: "{}"

            if (name != null && port != null) {
                val connections = try {
                    val json = JSONObject(connectionsJson)
                    val map = mutableMapOf<String, String>()
                    json.keys().forEach { key ->
                        map[key] = json.getString(key)
                    }
                    map
                } catch (_: Exception) {
                    emptyMap()
                }

                NetworkDeviceConnection(
                    deviceName = name,
                    networkConnections = connections,
                    port = port,
                    lastConnected = lastConnected,
                    isPlus = isPlus,
                    symmetricKey = symmetricKey,
                    model = model,
                    deviceType = deviceType
                )
            } else {
                null
            }
        }
    }

    fun getAllNetworkDeviceConnections(): Flow<List<NetworkDeviceConnection>> {
        return context.dataStore.data.map { preferences ->
            val devices = mutableListOf<NetworkDeviceConnection>()
            val deviceNames = mutableSetOf<String>()

            // Extract device names from preference keys
            preferences.asMap().keys.forEach { key ->
                if (key.name.startsWith(NETWORK_DEVICES_PREFIX) && key.name.endsWith("_name")) {
                    val deviceName =
                        key.name.removePrefix(NETWORK_DEVICES_PREFIX).removeSuffix("_name")
                    deviceNames.add(deviceName)
                }
            }

            // Build device objects
            deviceNames.forEach { deviceName ->
                val name =
                    preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_name")]
                val port =
                    preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_port")]
                val isPlus =
                    preferences[booleanPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_plus")]
                        ?: false
                val symmetricKey =
                    preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_symmetric_key")]
                        ?.let { KeyVault.decrypt(it) }
                val model =
                    preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_model")]
                val deviceType =
                    preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_type")]
                val lastConnected =
                    preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_last_connected")]?.toLongOrNull()
                        ?: 0L
                val connectionsJson =
                    preferences[stringPreferencesKey("${NETWORK_CONNECTIONS_PREFIX}${deviceName}")]
                        ?: "{}"

                if (name != null && port != null) {
                    val connections = try {
                        val json = JSONObject(connectionsJson)
                        val map = mutableMapOf<String, String>()
                        json.keys().forEach { key ->
                            map[key] = json.getString(key)
                        }
                        map
                    } catch (_: Exception) {
                        emptyMap()
                    }

                    devices.add(
                        NetworkDeviceConnection(
                            deviceName = name,
                            networkConnections = connections,
                            port = port,
                            lastConnected = lastConnected,
                            isPlus = isPlus,
                            symmetricKey = symmetricKey,
                            model = model,
                            deviceType = deviceType
                        )
                    )
                }
            }

            devices.sortedByDescending { it.lastConnected }
        }
    }

    suspend fun updateNetworkDeviceLastConnected(deviceName: String, timestamp: Long) {
        context.dataStore.edit { preferences ->
            preferences[stringPreferencesKey("${NETWORK_DEVICES_PREFIX}${deviceName}_last_connected")] =
                timestamp.toString()
        }
    }

    /**
     * Export all DataStore preferences to a JSON string.
     * Excludes very large strings and anything that looks like a base64 image (data:image/...base64,...)
     */
    suspend fun exportAllDataToJson(): String {
        val prefs = context.dataStore.data.first()
        val exportObj = JSONObject()
        val dataObj = JSONObject()
        val mutedArray = org.json.JSONArray()

        prefs.asMap().forEach { (key, value) ->
            if (key.name in DEVICE_BOUND_KEYS || key.name.endsWith(PAIRING_KEY_SUFFIX)) return@forEach
            try {
                // If string looks like an embedded image or is very large, skip
                if (value is String) {
                    val lower = value.lowercase()
                    if (lower.contains("data:image") || lower.contains("base64,") || value.length > 10000) {
                        // mark skipped
                        return@forEach
                    }
                }

                // Collect muted apps: keys like app_<package>_enabled with value false
                if (key.name.startsWith("app_") && key.name.endsWith("_enabled")) {
                    val pkg = key.name.removePrefix("app_").removeSuffix("_enabled")
                    val enabled = (value as? Boolean) ?: true
                    if (!enabled) {
                        mutedArray.put(pkg)
                    }
                }

                val entry = JSONObject()
                when (value) {
                    is String -> {
                        entry.put("type", "string")
                        entry.put("value", value)
                    }

                    is Boolean -> {
                        entry.put("type", "boolean")
                        entry.put("value", value)
                    }

                    is Int -> {
                        entry.put("type", "int")
                        entry.put("value", value)
                    }

                    is Long -> {
                        entry.put("type", "long")
                        entry.put("value", value)
                    }

                    else -> {
                        // Fallback to string representation
                        entry.put("type", "string")
                        entry.put("value", value.toString())
                    }
                }
                dataObj.put(key.name, entry)
            } catch (_: Exception) {
                // ignore problematic entries
            }
        }

        exportObj.put("version", 1)
        exportObj.put("preferences", dataObj)
        // Include list of apps explicitly disabled for notification syncing so import can restore this
        exportObj.put("muted_apps", mutedArray)
        return exportObj.toString()
    }

    /**
     * Import preferences from JSON produced by exportAllDataToJson.
     * Only writes keys present in the JSON; missing keys are left unchanged.
     */
    suspend fun importAllDataFromJson(json: String): Boolean {
        try {
            val root = JSONObject(json)
            val prefsObj = root.optJSONObject("preferences") ?: return false
            val mutedApps = mutableListOf<String>()
            val mutedJson = root.optJSONArray("muted_apps")
            if (mutedJson != null) {
                for (i in 0 until mutedJson.length()) {
                    try {
                        mutedApps.add(mutedJson.getString(i))
                    } catch (_: Exception) {
                    }
                }
            }

            context.dataStore.edit { preferences ->
                val keys = prefsObj.keys()
                while (keys.hasNext()) {
                    val keyName = keys.next()
                    if (keyName in DEVICE_BOUND_KEYS || keyName.endsWith(PAIRING_KEY_SUFFIX)) continue
                    try {
                        val entry = prefsObj.getJSONObject(keyName)
                        val type = entry.optString("type", "string")
                        when (type) {
                            "boolean" -> {
                                val key = booleanPreferencesKey(keyName)
                                val v = entry.getBoolean("value")
                                preferences[key] = v
                            }

                            "int" -> {
                                val key = intPreferencesKey(keyName)
                                val v = entry.getInt("value")
                                preferences[key] = v
                            }

                            "long" -> {
                                val key = longPreferencesKey(keyName)
                                val v = entry.getLong("value")
                                preferences[key] = v
                            }

                            else -> {
                                val key = stringPreferencesKey(keyName)
                                val v = entry.optString("value", "")
                                // Skip if value looks like embedded image or very large
                                val lower = v.lowercase()
                                if (lower.contains("data:image") || lower.contains("base64,") || v.length > 10000) {
                                    // skip this key
                                } else {
                                    preferences[key] = v
                                }
                            }
                        }
                    } catch (_: Exception) {
                        // ignore specific key import errors
                    }
                }

                // Apply muted apps (explicitly disable per-app notification flags)
                mutedApps.forEach { pkg ->
                    try {
                        val enabledKey = booleanPreferencesKey("app_${pkg}_enabled")
                        preferences[enabledKey] = false
                    } catch (_: Exception) {
                    }
                }
            }

            return true
        } catch (e: Exception) {
            e.printStackTrace()
            return false
        }
    }

    // Call sync methods
    suspend fun setCallSyncEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[CALL_SYNC_ENABLED] = enabled
        }
    }

    fun getCallSyncEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[CALL_SYNC_ENABLED] ?: false // Default to disabled
        }
    }

    suspend fun setDeviceDiscoveryEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[DEVICE_DISCOVERY_ENABLED] = enabled
        }
    }

    fun getDeviceDiscoveryEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { preferences ->
            preferences[DEVICE_DISCOVERY_ENABLED] != false // Default to enabled
        }
    }

    suspend fun setLastCallSyncTimestamp(timestamp: Long) {
        context.dataStore.edit { preferences ->
            preferences[LAST_CALL_SYNC_TIMESTAMP] = timestamp
        }
    }

    fun getLastCallSyncTimestamp(): Flow<Long> {
        return context.dataStore.data.map { preferences ->
            preferences[LAST_CALL_SYNC_TIMESTAMP] ?: 0L
        }
    }

    suspend fun setDeviceId(deviceId: String) {
        context.dataStore.edit { preferences ->
            preferences[DEVICE_ID] = deviceId
        }
    }

    fun getDeviceId(): Flow<String> {
        return context.dataStore.data.map { preferences ->
            preferences[DEVICE_ID] ?: ""
        }
    }

    suspend fun setEssentialsConnectionEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[ESSENTIALS_CONNECTION_ENABLED] = enabled
        }
    }

    fun getEssentialsConnectionEnabled(): Flow<Boolean> {
        return context.dataStore.data.map { prefs ->
            prefs[ESSENTIALS_CONNECTION_ENABLED] ?: false
        }
    }

    suspend fun setBleSyncEnabled(enabled: Boolean) {
        context.dataStore.edit { it[BLE_SYNC_ENABLED] = enabled }
    }

    fun getBleSyncEnabled(): Flow<Boolean> =
        context.dataStore.data.map { it[BLE_SYNC_ENABLED] ?: false }

    suspend fun setBleAutoConnectEnabled(enabled: Boolean) {
        context.dataStore.edit { it[BLE_AUTO_CONNECT_ENABLED] = enabled }
    }

    fun getBleAutoConnectEnabled(): Flow<Boolean> =
        context.dataStore.data.map { it[BLE_AUTO_CONNECT_ENABLED] ?: true }

    suspend fun setUseRippleEnabled(enabled: Boolean) {
        context.dataStore.edit { it[USE_RIPPLE] = enabled }
    }

    fun getUseRippleEnabled(): Flow<Boolean> =
        context.dataStore.data.map { it[USE_RIPPLE] ?: true }

    fun getIslandShowWhenDisconnected(): Flow<Boolean> =
        context.dataStore.data.map { it[ISLAND_SHOW_WHEN_DISCONNECTED] ?: true }

    suspend fun setIslandShowWhenDisconnected(enabled: Boolean) {
        context.dataStore.edit { it[ISLAND_SHOW_WHEN_DISCONNECTED] = enabled }
    }

    fun getIslandShowBattery(): Flow<Boolean> =
        context.dataStore.data.map { it[ISLAND_SHOW_BATTERY] ?: true }

    suspend fun setIslandShowBattery(enabled: Boolean) {
        context.dataStore.edit { it[ISLAND_SHOW_BATTERY] = enabled }
    }
}
