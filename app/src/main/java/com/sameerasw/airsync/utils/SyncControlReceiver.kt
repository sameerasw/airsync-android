package com.sameerasw.airsync.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.sameerasw.airsync.data.local.DataStoreManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.security.MessageDigest

class SyncControlReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "SyncControlReceiver"
        const val ACTION_PAUSE_SYNC = "com.sameerasw.airsync.action.PAUSE_SYNC"
        const val ACTION_RESUME_SYNC = "com.sameerasw.airsync.action.RESUME_SYNC"
        const val EXTRA_TOKEN = "token"
        private const val MAX_FAILURES = 5
        private const val LOCKOUT_MS = 60_000L
        private val lock = Any()
        private var failures = 0
        private var lockedUntil = 0L
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != ACTION_PAUSE_SYNC && action != ACTION_RESUME_SYNC) return

        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (now < lockedUntil) return
        }

        val provided = intent.getStringExtra(EXTRA_TOKEN)
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val ds = DataStoreManager.getInstance(appContext)
                if (!ds.getExternalControlEnabled().first()) {
                    Log.w(TAG, "Ignored sync control request: external control is off")
                    return@launch
                }
                val expected = ds.getExternalControlToken().first()
                if (!isAuthorized(expected, provided, now)) {
                    Log.w(TAG, "Rejected sync control request with a missing or wrong token")
                    return@launch
                }
                if (action == ACTION_PAUSE_SYNC) {
                    SyncControl.pause(appContext)
                } else {
                    SyncControl.resume(appContext)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling sync control request", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun isAuthorized(expected: String, provided: String?, now: Long): Boolean {
        val ok = expected.isNotBlank() && provided != null &&
                MessageDigest.isEqual(expected.toByteArray(), provided.toByteArray())
        synchronized(lock) {
            if (ok) {
                failures = 0
            } else if (++failures >= MAX_FAILURES) {
                failures = 0
                lockedUntil = now + LOCKOUT_MS
            }
        }
        return ok
    }
}
