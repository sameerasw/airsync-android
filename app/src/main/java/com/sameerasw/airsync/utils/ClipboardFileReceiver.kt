package com.sameerasw.airsync.utils

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

/**
 * Puts a file already pushed to Downloads on the clipboard as a content URI.
 * Guarded by DUMP so only the adb shell can send it.
 */
class ClipboardFileReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "ClipboardFileReceiver"
        const val ACTION_SET_CLIPBOARD_FILE = "com.sameerasw.airsync.action.SET_CLIPBOARD_FILE"
        const val EXTRA_PATH = "path"
        const val AUTHORITY_SUFFIX = ".clipfiles"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SET_CLIPBOARD_FILE) return
        val path = intent.getStringExtra(EXTRA_PATH) ?: return

        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
        val file = File(path).canonicalFile
        if (!file.isFile || file.parentFile != downloads) {
            Log.w(TAG, "Rejected clipboard file outside Downloads: $path")
            return
        }

        runCatching {
            val uri = FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, file.name, uri))
            ClipboardSyncManager.markIncomingFile()
        }.onFailure { Log.e(TAG, "Failed to set clipboard file", it) }
    }
}
