package com.sameerasw.airsync.utils

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Log

object ClipboardUtil {
    private const val TAG = "ClipboardUtil"
    private const val CLIP_LABEL = "AirSync"
    private const val SENSITIVE_CLIP_LIFETIME_MS = 90_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var clearSensitiveRunnable: Runnable? = null

    // ClipDescription.EXTRA_IS_SENSITIVE exists from API 33; apps and keyboards already set the
    // same string key on older versions.
    private val EXTRA_IS_SENSITIVE: String =
        if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE
        else "android.content.extra.IS_SENSITIVE"

    /**
     * True if the clip's source marked it sensitive (password, 2FA code, ...)
     */
    fun isSensitive(description: ClipDescription?): Boolean {
        return try {
            description?.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * True if the current primary clip is marked sensitive. Reads only the clip description,
     * not the clip data.
     */
    fun isPrimaryClipSensitive(context: Context): Boolean {
        return try {
            val clipboardManager =
                context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            isSensitive(clipboardManager.primaryClipDescription)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Get the current text from clipboard
     */
    fun getClipboardText(context: Context): String? {
        return try {
            val clipboardManager =
                context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipData = clipboardManager.primaryClip

            if (clipData != null && clipData.itemCount > 0) {
                val item = clipData.getItemAt(0)
                // Use coerceToText to handle non-text items if needed, or stick to text
                item.text?.toString() ?: item.coerceToText(context)?.toString()
            } else {
                null
            }
        } catch (e: Exception) {
            // Keep error logging for exceptions
            Log.e(TAG, "Error getting clipboard text: ${e.message}")
            null
        }
    }

    /**
     * Set text to clipboard. [sensitive] marks the clip so the system hides its preview.
     */
    fun setClipboardText(context: Context, text: String, sensitive: Boolean = false): Boolean {
        return try {
            val clipboardManager =
                context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipData = ClipData.newPlainText(CLIP_LABEL, text)
            if (sensitive) {
                clipData.description.extras = PersistableBundle().apply {
                    putBoolean(EXTRA_IS_SENSITIVE, true)
                }
            }
            clipboardManager.setPrimaryClip(clipData)
            if (sensitive) {
                scheduleSensitiveClear(context.applicationContext)
            } else {
                Log.d(TAG, "Text set to clipboard: ${text.take(50)}...")
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error setting clipboard text: ${e.message}")
            false
        }
    }

    // Best effort: lost if the process dies before it fires
    private fun scheduleSensitiveClear(appContext: Context) {
        clearSensitiveRunnable?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            try {
                val clipboardManager =
                    appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val description = clipboardManager.primaryClipDescription
                if (isSensitive(description) && description?.label == CLIP_LABEL) {
                    clipboardManager.clearPrimaryClip()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error clearing sensitive clipboard: ${e.message}")
            }
        }
        clearSensitiveRunnable = task
        mainHandler.postDelayed(task, SENSITIVE_CLIP_LIFETIME_MS)
    }

    /**
     * Register clipboard change listener
     * Returns a listener that can be used to unregister
     */
    fun registerClipboardListener(
        context: Context,
        onClipboardChanged: (String) -> Unit
    ): ClipboardManager.OnPrimaryClipChangedListener {
        val clipboardManager =
            context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            try {
                val clipText = getClipboardText(context)
                if (!clipText.isNullOrEmpty()) {
                    Log.d(TAG, "Clipboard changed: ${clipText.take(50)}...")
                    onClipboardChanged(clipText)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in clipboard listener: ${e.message}")
            }
        }

        clipboardManager.addPrimaryClipChangedListener(listener)
        Log.d(TAG, "Clipboard listener registered")
        return listener
    }

    /**
     * Unregister clipboard change listener
     */
    fun unregisterClipboardListener(
        context: Context,
        listener: ClipboardManager.OnPrimaryClipChangedListener
    ) {
        try {
            val clipboardManager =
                context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboardManager.removePrimaryClipChangedListener(listener)
            Log.d(TAG, "Clipboard listener unregistered")
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering clipboard listener: ${e.message}")
        }
    }

    /**
     * Set a content URI to clipboard (useful for images)
     */
    fun copyUriToClipboard(context: Context, uri: android.net.Uri): Boolean {
        return try {
            val clipboardManager =
                context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipData =
                ClipData.newUri(context.contentResolver, "AirSync Image", uri)
            clipboardManager.setPrimaryClip(clipData)
            Log.d(TAG, "URI set to clipboard: $uri")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error setting clipboard URI: ${e.message}")
            false
        }
    }
}
