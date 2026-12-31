package com.sameerasw.airsync.utils

import java.util.Locale

class TimingRecorder(
    private val device: String,
    private val maxRows: Int = 200_000,
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val monoClock: () -> Long = { System.nanoTime() / 1_000_000 }
) {

    @Volatile
    var enabled = false
        private set

    var runLabel = ""
        private set

    var dropped = 0
        private set

    private var written = 0
    private val pending = ArrayList<String>()

    @Synchronized
    fun start(label: String) {
        runLabel = sanitizeLabel(label)
        pending.clear()
        dropped = 0
        written = 0
        enabled = true
    }

    @Synchronized
    fun stop() {
        enabled = false
    }

    fun record(
        event: String,
        type: String,
        direction: String,
        transport: String,
        envelopeId: String? = null,
        bleKey: String? = null,
        size: Int = 0,
        resend: Int = 0,
        seq: Int? = null,
        offsetMs: Double? = null,
        rttMs: Double? = null,
        wallMs: Long = wallClock(),
        monoMs: Long = monoClock()
    ) {
        if (!enabled) return
        val row = listOf(
            runLabel,
            device,
            pick(event, EVENTS),
            id(envelopeId, ID_FORMAT),
            id(bleKey, BLE_KEY_FORMAT),
            pick(type, TYPES),
            pick(direction, DIRECTIONS),
            pick(transport, TRANSPORTS),
            maxOf(size, 0).toString(),
            maxOf(resend, 0).toString(),
            seq?.takeIf { it >= 0 }?.toString() ?: "",
            wallMs.toString(),
            monoMs.toString(),
            offsetMs?.let { "%.3f".format(Locale.ROOT, it) } ?: "",
            rttMs?.let { "%.3f".format(Locale.ROOT, it) } ?: ""
        ).joinToString(",") { escape(it) }
        synchronized(this) {
            if (!enabled) return
            if (written + pending.size >= maxRows) {
                dropped++
                return
            }
            pending.add(row)
        }
    }

    @Synchronized
    fun drain(): List<String> {
        val rows = pending.toList()
        written += rows.size
        pending.clear()
        return rows
    }

    companion object {
        const val HEADER = "run,device,event,envelope_id,ble_key,type,direction,transport,size,resend,seq,wall_ms,mono_ms,offset_ms,rtt_ms"

        val EVENTS = setOf("gen", "t0", "post", "t1", "t2", "t3", "t3_written", "ack", "clock")
        val TYPES = setOf("notification", "dismissal", "clipboard", "ping")
        val DIRECTIONS = setOf("phone_to_mac", "mac_to_phone")
        val TRANSPORTS = setOf("wifi", "ble")

        private val ID_FORMAT = Regex("^[A-Za-z0-9-]{1,64}$")
        private val BLE_KEY_FORMAT = Regex("^[a-f0-9]{1,16}:[0-9]{1,20}$")
        private val LABEL_CHARS = Regex("[^A-Za-z0-9._-]")

        fun escape(value: String): String =
            if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + value.replace("\"", "\"\"") + "\"" else value

        fun sanitizeLabel(label: String): String = label.replace(LABEL_CHARS, "_").take(64).ifEmpty { "run" }

        private fun pick(value: String, allowed: Set<String>): String = when {
            value.isEmpty() -> ""
            value in allowed -> value
            else -> "other"
        }

        private fun id(value: String?, format: Regex): String = value?.takeIf { format.matches(it) } ?: ""
    }
}
