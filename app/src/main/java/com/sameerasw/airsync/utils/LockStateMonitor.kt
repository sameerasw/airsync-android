package com.sameerasw.airsync.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

object LockStateMonitor {
    private val recheckDelaysMs = longArrayOf(1_000, 5_000, 15_000, 30_000, 60_000, 300_000)

    private val handler = Handler(Looper.getMainLooper())
    private var receiver: BroadcastReceiver? = null

    @Volatile
    private var lastSent: Boolean? = null

    fun start(context: Context) {
        if (receiver != null) return
        val appContext = context.applicationContext
        val newReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                handler.removeCallbacksAndMessages(null)
                publish(appContext)
                if (intent.action == Intent.ACTION_SCREEN_OFF) {
                    recheckDelaysMs.forEach { delay ->
                        handler.postDelayed({ publish(appContext) }, delay)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(appContext, newReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiver = newReceiver
    }

    fun stop(context: Context) {
        handler.removeCallbacksAndMessages(null)
        receiver?.let { context.applicationContext.unregisterReceiver(it) }
        receiver = null
    }

    fun stateForSync(context: Context): Boolean =
        KeyguardHelper.isKeyguardLocked(context).also { lastSent = it }

    fun publish(context: Context, force: Boolean = false) {
        val isLocked = KeyguardHelper.isKeyguardLocked(context)
        if (!force && isLocked == lastSent) return
        if (WebSocketUtil.sendMessage(JsonUtil.createLockStatusJson(isLocked))) {
            lastSent = isLocked
        }
    }
}
