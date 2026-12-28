package com.sameerasw.airsync.utils

import org.json.JSONObject
import com.sameerasw.airsync.data.ble.BleConstants

object JsonUtil {

    /**
     * Ensures JSON string is a single line by removing all newlines and extra whitespace
     */
    fun toSingleLine(json: String): String {
        return json.replace(Regex("\\s*\\n\\s*"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Creates a single-line JSON string for device info
     */
    fun createDeviceInfoJson(
        name: String,
        ipAddress: String,
        port: Int,
        version: String,
        targetIpAddress: String? = null
    ): String {
        val targetIpJson =
            if (targetIpAddress != null) """, "targetIpAddress": "${escape(targetIpAddress)}" """ else ""
        return """{"type":"device","data":{"name":"${escape(name)}","ipAddress":"${escape(ipAddress)}","port":$port,"version":"${escape(version)}","adbPorts":[]$targetIpJson}}"""
    }

    /**
     * Creates a single-line JSON string for device info with ADB ports
     */
    fun createDeviceInfoJson(
        id: String,
        name: String,
        ipAddress: String,
        port: Int,
        version: String,
        adbPorts: List<String>,
        targetIpAddress: String? = null,
        isLocked: Boolean
    ): String {
        val portsJson = adbPorts.joinToString(",") { "\"${escape(it)}\"" }
        val targetIpJson =
            if (targetIpAddress != null) """, "targetIpAddress": "${escape(targetIpAddress)}" """ else ""
        return """{"type":"device","data":{"id":"${escape(id)}","name":"${escape(name)}","ipAddress":"${escape(ipAddress)}","port":$port,"version":"${escape(version)}","adbPorts":[$portsJson],"isLocked":$isLocked$targetIpJson}}"""
    }

    /**
     * Creates a single-line JSON string for device info with wallpaper
     */
    fun createDeviceInfoJson(
        id: String,
        name: String,
        ipAddress: String,
        port: Int,
        version: String,
        wallpaperBase64: String?,
        adbPorts: List<String>,
        bleAuthToken: String? = null,
        targetIpAddress: String? = null,
        isLocked: Boolean
    ): String {
        val wallpaperJson = if (wallpaperBase64 != null) {
            ""","wallpaper":"${escape(wallpaperBase64)}""""
        } else {
            ""
        }
        val bleTokenJson = if (bleAuthToken != null) {
            ""","bleAuthToken":"${escape(bleAuthToken)}","bleAuthVersion":${BleConstants.AUTH_VERSION}"""
        } else {
            ""
        }
        val portsJson = adbPorts.joinToString(",") { "\"${escape(it)}\"" }
        val targetIpJson =
            if (targetIpAddress != null) """, "targetIpAddress": "${escape(targetIpAddress)}" """ else ""
        return """{"type":"device","data":{"id":"${escape(id)}","name":"${escape(name)}","ipAddress":"${escape(ipAddress)}","port":$port,"version":"${escape(version)}","adbPorts":[$portsJson],"isLocked":$isLocked$wallpaperJson$bleTokenJson$targetIpJson}}"""
    }

    fun createMediaDragStartJson(
        path: String,
        name: String,
        mime: String,
        thumbnailBase64: String,
        sizeFraction: Float
    ): String {
        return """{"type":"mediaDragStart","data":{"path":"${escape(path)}","name":"${escape(name)}","mime":"${escape(mime)}","thumbnail":"${escape(thumbnailBase64)}","sizeFraction":$sizeFraction}}"""
    }

    fun createMediaGridStateJson(isOpen: Boolean): String {
        return """{"type":"mediaGridState","data":{"isOpen":$isOpen}}"""
    }

    fun createLockStatusJson(isLocked: Boolean): String {
        return """{"type":"lockStatus","data":{"isLocked":$isLocked}}"""
    }

    /**
     * Creates a single-line JSON string for notifications with unique ID
     */
    fun createNotificationJson(
        id: String,
        title: String,
        body: String,
        app: String,
        packageName: String
    ): String {
        return """{"type":"notification","data":{"id":"${escape(id)}","title":"${escape(title)}","body":"${escape(body)}","app":"${escape(app)}","package":"${escape(packageName)}"}}"""
    }

    /**
     * Creates a single-line JSON string for notifications with actions included.
     * actions: list of objects { name: String, type: "button" | "reply" }
     */
    fun createNotificationJson(
        id: String,
        title: String,
        body: String,
        app: String,
        packageName: String,
        priority: String = "alerting",
        actions: List<Pair<String, String>>,
        progress: Int? = null,
        progressMax: Int? = null,
        progressIndeterminate: Boolean? = null,
        ongoing: Boolean? = null,
        existing: Boolean = false
    ): String {
        val actionsJson = if (actions.isNotEmpty()) {
            val items = actions.joinToString(",") { (name, type) ->
                """{"name":"${escape(name)}","type":"${escape(type)}"}"""
            }
            ",\"actions\":[${items}]"
        } else {
            ""
        }
        val progressJson = if (progress != null) ",\"progress\":$progress" else ""
        val progressMaxJson = if (progressMax != null) ",\"progressMax\":$progressMax" else ""
        val progressIndeterminateJson = if (progressIndeterminate != null) ",\"progressIndeterminate\":$progressIndeterminate" else ""
        val ongoingJson = if (ongoing != null) ",\"ongoing\":$ongoing" else ""
        val existingJson = if (existing) ",\"existing\":true" else ""
        return """{"type":"notification","data":{"id":"${escape(id)}","title":"${escape(title)}","body":"${
            escape(
                body
            )
        }","app":"${escape(app)}","package":"${escape(packageName)}","priority":"${escape(priority)}"$actionsJson$progressJson$progressMaxJson$progressIndeterminateJson$ongoingJson$existingJson}}"""
    }

    /**
     * Creates a one-line JSON for Android->Mac notification state updates (e.g., dismissals).
     * If action is not provided, defaults to "dismiss" when dismissed=true.
     */
    fun createNotificationUpdateJson(
        id: String,
        dismissed: Boolean = true,
        action: String? = null
    ): String {
        val safeAction = action ?: if (dismissed) "dismiss" else null
        val actionPart = safeAction?.let { ",\"action\":\"${escape(it)}\"" } ?: ""
        return """{"type":"notificationUpdate","data":{"id":"${escape(id)}","dismissed":$dismissed$actionPart}}"""
    }

    fun escape(value: String): String {
        val sb = StringBuilder(value.length)
        for (c in value) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                // Other control characters are not allowed unescaped in JSON strings
                else -> if (c < ' ') {
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(c)
                }
            }
        }
        return sb.toString()
    }

    /**
     * Creates a single-line JSON string for device status with media playing state
     */
    fun createDeviceStatusJson(
        batteryLevel: Int,
        isCharging: Boolean,
        isPaired: Boolean,
        isPlaying: Boolean,
        title: String,
        artist: String,
        volume: Int,
        isMuted: Boolean,
        albumArt: String?,
        albumArtLite: String? = null,
        duration: Long = 0L,
        position: Long = 0L,
        positionTimestamp: Long = 0L,
        isBuffering: Boolean = false,
        likeStatus: String
    ): String {
        val albumArtJson = if (albumArt != null) ",\"albumArt\":\"${escape(albumArt)}\"" else ""
        val albumArtLiteJson =
            if (albumArtLite != null) ",\"albumArtLite\":\"${escape(albumArtLite)}\"" else ""
        return """{"type":"status","data":{"battery":{"level":$batteryLevel,"isCharging":$isCharging},"isPaired":$isPaired,"music":{"isPlaying":$isPlaying,"title":"${escape(title)}","artist":"${escape(artist)}","volume":$volume,"isMuted":$isMuted$albumArtJson$albumArtLiteJson,"duration":$duration,"position":$position,"positionTimestamp":$positionTimestamp,"isBuffering":$isBuffering,"likeStatus":"${escape(likeStatus)}"}}}"""
    }

    /**
     * Creates a response JSON for notification dismissal result
     */
    fun createNotificationDismissalResponse(
        id: String,
        success: Boolean,
        message: String = ""
    ): String {
        return """{"type":"dismissalResponse","data":{"id":"${escape(id)}","success":$success,"message":"${escape(message)}"}}"""
    }

    /**
     * Creates a response JSON for notification action result
     */
    fun createNotificationActionResponse(
        id: String,
        actionName: String,
        success: Boolean,
        message: String = ""
    ): String {
        return """{"type":"notificationActionResponse","data":{"id":"${escape(id)}","action":"${
            escape(
                actionName
            )
        }","success":$success,"message":"${escape(message)}"}}"""
    }

    /**
     * Creates a response JSON for media control result
     */
    fun createMediaControlResponse(action: String, success: Boolean, message: String = ""): String {
        return """{"type":"mediaControlResponse","data":{"action":"${escape(action)}","success":$success,"message":"${escape(message)}"}}"""
    }

    /**
     * Creates a response JSON for volume control result
     */
    fun createVolumeControlResponse(
        action: String,
        success: Boolean,
        message: String = ""
    ): String {
        return """{"type":"volumeControlResponse","data":{"action":"${escape(action)}","success":$success,"message":"${escape(message)}"}}"""
    }

    /**
     * Creates a JSON string for app icons
     */
    fun createAppIconsJson(
        apps: List<com.sameerasw.airsync.domain.model.NotificationApp>,
        iconMap: Map<String, String>
    ): String {
        val appEntries = apps.joinToString(",") { app ->
            val iconData = iconMap[app.packageName] ?: ""
            """
            "${escape(app.packageName)}": {
                "name": "${escape(app.appName)}",
                "icon": "${escape(iconData)}",
                "listening": ${app.isEnabled},
                "systemApp": ${app.isSystemApp}
            }
            """.trimIndent()
        }
        return """{"type":"appIcons","data":{ $appEntries }}"""
    }

    /**
     * Creates a JSON string for clipboard updates
     */
    fun createClipboardUpdateJson(text: String, sensitive: Boolean = false): String {
        val data = JSONObject().put("text", text)
        if (sensitive) data.put("sensitive", true)
        return JSONObject().put("type", "clipboardUpdate").put("data", data).toString()
    }

    /**
     * Creates a response JSON for app notification toggle result
     */
    fun createToggleAppNotificationResponse(
        packageName: String,
        success: Boolean,
        newState: Boolean,
        message: String = ""
    ): String {
        return """{"type":"toggleAppNotifResponse","data":{"package":"${escape(packageName)}","success":$success,"newState":$newState,"message":"${escape(message)}"}}"""
    }

    /**
     * Creates a response JSON for toggleNowPlaying command
     */
    fun createToggleNowPlayingResponse(
        success: Boolean,
        newState: Boolean?,
        message: String = ""
    ): String {
        val statePart = newState?.let { ",\"state\":$it" } ?: ""
        return """{"type":"toggleNowPlayingResponse","data":{"success":$success$statePart,"message":"${
            escape(
                message
            )
        }"}}"""
    }
}
