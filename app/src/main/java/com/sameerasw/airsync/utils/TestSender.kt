package com.sameerasw.airsync.utils

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.sameerasw.airsync.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.random.Random

data class TestPlan(
    val kind: Kind,
    val count: Int = 100,
    val intervalMs: Long = 2_000,
    val jitterMs: Long = 0,
    val startDelayMs: Long = 3_000,
    val sizeBytes: Int = SIZES.first()
) {
    enum class Kind { NOTIFICATION, CLIPBOARD }

    val valid: Boolean
        get() = count in 1..MAX_COUNT && intervalMs >= MIN_INTERVAL_MS && jitterMs in 0..intervalMs / 2 &&
                startDelayMs >= 0 && sizeBytes in SIZES

    val label: String
        get() = "test-${kind.name.lowercase()}-${sizeBytes}b-${intervalMs}ms"

    fun delays(random: Random = Random.Default): List<Long> =
        (0 until count).map { i ->
            val base = if (i == 0) startDelayMs else intervalMs
            if (i == 0 || jitterMs == 0L) base else base + random.nextLong(-jitterMs, jitterMs + 1)
        }

    companion object {
        const val MAX_COUNT = 500
        const val MIN_INTERVAL_MS = 500L
        val SIZES = listOf(64, 256, 1024)

        fun text(seq: Int, sizeBytes: Int): String {
            val head = "AirSync timing test %04d ".format(Locale.ROOT, seq)
            return head + "x".repeat(maxOf(0, sizeBytes - head.length))
        }
    }
}

object TestSender {
    const val CHANNEL_ID = "airsync_timing_test"
    const val EXTRA_SEQ = "com.sameerasw.airsync.timing.SEQ"
    private const val ID_BASE = 47_000

    data class Progress(val running: Boolean = false, val sent: Int = 0, val total: Int = 0)

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var job: Job? = null
    private const val ACTIVE_LIMIT = 20
    private val posted = ArrayDeque<Int>()

    private val _progress = MutableStateFlow(Progress())
    val progress = _progress.asStateFlow()

    @Volatile
    var notificationRunActive = false
        private set

    fun start(context: Context, plan: TestPlan): Boolean {
        if (!plan.valid || job?.isActive == true || !TimingLog.enabled) return false
        if (plan.kind == TestPlan.Kind.NOTIFICATION && !canPost(context)) return false
        val app = context.applicationContext
        val savedClipboard = if (plan.kind == TestPlan.Kind.CLIPBOARD) ClipboardUtil.getClipboardText(app) else null
        TimingLog.stop()
        TimingLog.start(app, plan.label)
        if (plan.kind == TestPlan.Kind.NOTIFICATION) ensureChannel(app)
        notificationRunActive = plan.kind == TestPlan.Kind.NOTIFICATION
        _progress.value = Progress(true, 0, plan.count)
        job = scope.launch {
            try {
                plan.delays().forEachIndexed { index, wait ->
                    delay(wait)
                    val seq = index + 1
                    val text = TestPlan.text(seq, plan.sizeBytes)
                    TimingLog.generated(if (plan.kind == TestPlan.Kind.NOTIFICATION) "notification" else "clipboard", seq, text.length)
                    if (plan.kind == TestPlan.Kind.NOTIFICATION) post(app, seq, text) else ClipboardSyncManager.syncTextToDesktop(text, seq = seq)
                    _progress.value = Progress(true, seq, plan.count)
                }
                delay(plan.intervalMs)
            } finally {
                finish(app)
                if (!savedClipboard.isNullOrBlank()) ClipboardSyncManager.syncTextToDesktop(savedClipboard)
            }
        }
        return true
    }

    fun stop() {
        job?.cancel()
    }

    fun seqOf(channelId: String?, extras: Bundle?): Int? =
        if (notificationRunActive && channelId == CHANNEL_ID) extras?.getInt(EXTRA_SEQ, -1)?.takeIf { it > 0 } else null

    private fun finish(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        synchronized(posted) {
            posted.forEach { manager?.cancel(it) }
            posted.clear()
        }
        notificationRunActive = false
        _progress.value = _progress.value.copy(running = false)
    }

    private fun canPost(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.timing_test_channel), NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun post(context: Context, seq: Int, text: String) {
        val id = ID_BASE + seq
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bolt_24)
            .setContentTitle(context.getString(R.string.timing_test_title, seq))
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .addExtras(Bundle().apply { putInt(EXTRA_SEQ, seq) })
            .build()
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.notify(id, notification)
        synchronized(posted) {
            posted.addLast(id)
            while (posted.size > ACTIVE_LIMIT) manager.cancel(posted.removeFirst())
        }
    }
}
