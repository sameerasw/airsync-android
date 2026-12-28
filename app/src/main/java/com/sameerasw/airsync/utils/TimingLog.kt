package com.sameerasw.airsync.utils

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileWriter
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

object TimingLog {
    private const val TAG = "TimingLog"
    private const val DIR = "timing"
    private const val FLUSH_MS = 500L
    private const val PENDING_LIMIT = 512

    private val recorder = TimingRecorder("phone", monoClock = { SystemClock.elapsedRealtime() })
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private var flushTask: ScheduledFuture<*>? = null
    private var file: File? = null

    private val pendingNotifications = object : LinkedHashMap<String, LongArray>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LongArray>?) = size > PENDING_LIMIT
    }
    private var pendingClipboard: LongArray? = null
    private val writes = object : LinkedHashMap<String, Int>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > PENDING_LIMIT
    }

    private val _enabled = MutableStateFlow(false)
    val enabledState = _enabled.asStateFlow()

    val enabled: Boolean get() = recorder.enabled

    @Synchronized
    fun start(context: Context, label: String? = null) {
        if (recorder.enabled) return
        val started = Instant.now()
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC).format(started)
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
        } catch (_: Exception) {
            "unknown"
        }
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val target = File(dir, "airsync-timing-phone-$stamp-v${TimingRecorder.sanitizeLabel(version)}.csv")
        executor.execute {
            try {
                FileWriter(target).use {
                    it.write("# airsync timing log\n# device=phone\n# app_version=${TimingRecorder.sanitizeLabel(version)}\n# started=$started\n")
                    it.write(TimingRecorder.HEADER + "\n")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not create timing log: ${e.message}")
            }
        }
        file = target
        recorder.start(label?.let { "$it-$stamp" } ?: "run-$stamp")
        flushTask = executor.scheduleWithFixedDelay({ flush() }, FLUSH_MS, FLUSH_MS, TimeUnit.MILLISECONDS)
        _enabled.value = true
    }

    @Synchronized
    fun stop() {
        if (!recorder.enabled) return
        recorder.stop()
        flushTask?.cancel(false)
        flushTask = null
        executor.execute { flush() }
        synchronized(pendingNotifications) {
            pendingNotifications.clear()
            writes.clear()
            pendingClipboard = null
        }
        _enabled.value = false
    }

    fun files(context: Context): List<File> =
        File(context.filesDir, DIR).listFiles { f -> f.name.endsWith(".csv") }?.sortedBy { it.name }.orEmpty()

    fun clear(context: Context) {
        stop()
        executor.execute { File(context.filesDir, DIR).listFiles()?.forEach { it.delete() } }
    }

    fun notificationPosted(notificationId: String, postTime: Long, calledAt: Long, calledAtMono: Long, seq: Int = -1) {
        if (!recorder.enabled) return
        val now = longArrayOf(calledAt, calledAtMono, postTime, seq.toLong())
        synchronized(pendingNotifications) { pendingNotifications[notificationId] = now }
    }

    fun clipboardCaptured(seq: Int = -1) {
        if (!recorder.enabled) return
        synchronized(pendingNotifications) {
            pendingClipboard = longArrayOf(System.currentTimeMillis(), SystemClock.elapsedRealtime(), -1, seq.toLong())
        }
    }

    fun generated(type: String, seq: Int, size: Int) {
        if (!recorder.enabled) return
        recorder.record("gen", type, "phone_to_mac", "", size = size, seq = seq)
    }

    fun bind(type: String, envelopeId: String, size: Int, notificationId: String? = null) {
        if (!recorder.enabled) return
        val start = synchronized(pendingNotifications) {
            if (type == "notification") notificationId?.let { pendingNotifications.remove(it) }
            else pendingClipboard.also { pendingClipboard = null }
        } ?: return
        val seq = start[3].toInt()
        recorder.record("t0", type, "phone_to_mac", "", envelopeId = envelopeId, size = size, seq = seq, wallMs = start[0], monoMs = start[1])
        if (start[2] >= 0) {
            recorder.record("post", type, "phone_to_mac", "", envelopeId = envelopeId, size = size, seq = seq, wallMs = start[2], monoMs = start[1])
        }
    }

    fun sent(type: String, transport: String, envelopeId: String?, size: Int, bleKey: String? = null) {
        if (!recorder.enabled) return
        val resend = if (envelopeId == null) 0 else synchronized(pendingNotifications) {
            val count = (writes[envelopeId] ?: -1) + 1
            writes[envelopeId] = count
            count
        }
        recorder.record("t1", type, "phone_to_mac", transport, envelopeId = envelopeId, bleKey = bleKey, size = size, resend = resend)
    }

    fun event(event: String, type: String, direction: String, transport: String, envelopeId: String? = null, bleKey: String? = null, size: Int = 0) {
        if (!recorder.enabled) return
        recorder.record(event, type, direction, transport, envelopeId = envelopeId, bleKey = bleKey, size = size)
    }

    private fun flush() {
        val rows = recorder.drain()
        val target = file ?: return
        if (rows.isEmpty()) return
        try {
            FileWriter(target, true).use { writer -> rows.forEach { writer.write(it); writer.write("\n") } }
        } catch (e: Exception) {
            Log.w(TAG, "Could not write timing log: ${e.message}")
        }
    }
}
