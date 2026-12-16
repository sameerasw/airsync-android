package com.sameerasw.airsync.cast

import android.content.Context
import androidx.core.content.edit

/** Viewer settings that survive between casts. Plain SharedPreferences: nothing here is secret. */
class CastPrefs(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("airsync_cast", Context.MODE_PRIVATE)

    var quality: String
        get() = p.getString("quality", "balanced") ?: "balanced"
        set(v) = p.edit { putString("quality", v) }

    var fps: Int
        get() = p.getInt("fps", 30)
        set(v) = p.edit { putInt("fps", v) }

    var audio: Boolean
        get() = p.getBoolean("audio", false)
        set(v) = p.edit { putBoolean("audio", v) }

    /** Extended display only: ask macOS for a Retina-style mode (2x pixels), needs a new session to change. */
    var sharpText: Boolean
        get() = p.getBoolean("sharp", true)
        set(v) = p.edit { putBoolean("sharp", v) }

    var cursorSpeed: Float
        get() = p.getFloat("cursorSpeed", 1.6f)
        set(v) = p.edit { putFloat("cursorSpeed", v) }

    /** false = content follows the fingers (like a phone); true = classic wheel direction. */
    var reverseScroll: Boolean
        get() = p.getBoolean("reverseScroll", false)
        set(v) = p.edit { putBoolean("reverseScroll", v) }

    var showStats: Boolean
        get() = p.getBoolean("stats", false)
        set(v) = p.edit { putBoolean("stats", v) }

    /** Last pointer style per mode: trackpad suits a big mirrored screen, direct touch suits an extended display. */
    fun trackpad(extend: Boolean): Boolean = p.getBoolean(if (extend) "padExtend" else "padShare", !extend)
    fun setTrackpad(extend: Boolean, on: Boolean) = p.edit { putBoolean(if (extend) "padExtend" else "padShare", on) }

    fun options() = CastOptions(quality, fps, audio, sharpText)
}

data class CastOptions(
    val quality: String = "balanced",   // low | balanced | high
    val fps: Int = 30,
    val audio: Boolean = false,
    val sharp: Boolean = true,
)
