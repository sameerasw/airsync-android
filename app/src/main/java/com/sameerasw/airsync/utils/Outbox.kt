package com.sameerasw.airsync.utils

class Outbox(
    private val maxItems: Int = 100,
    private val maxBytes: Int = 2 * 1024 * 1024
) {

    enum class Kind { NOTIFICATION, DISMISSAL, CLIPBOARD, ACTION }

    data class Item(
        val id: String,
        val kind: Kind,
        val payload: String,
        val createdAt: Long,
        val key: String? = null,
        val transient: Boolean = false,
        val sensitive: Boolean = false,
        val written: Boolean = false
    ) {
        val size: Int get() = payload.length * 2
        val ttl: Long get() = if (kind == Kind.CLIPBOARD || kind == Kind.ACTION) SHORT_TTL_MS else TTL_MS
    }

    private val items = ArrayList<Item>()
    private var lastIncomingClipboardAt = Long.MIN_VALUE

    var owner: String? = null
        private set

    @Synchronized
    fun bind(owner: String) {
        if (this.owner != owner) {
            items.clear()
            lastIncomingClipboardAt = Long.MIN_VALUE
        }
        this.owner = owner
    }

    @Synchronized
    fun clear() {
        items.clear()
        owner = null
    }

    @Synchronized
    fun add(item: Item, now: Long): Boolean {
        if (owner == null) return false
        expire(now)
        when (item.kind) {
            Kind.NOTIFICATION -> {
                if (item.transient) return false
                items.removeAll { it.kind == Kind.NOTIFICATION && it.key == item.key }
            }
            Kind.DISMISSAL -> {
                val queued = items.filter { it.kind == Kind.NOTIFICATION && it.key == item.key }
                items.removeAll(queued)
                if (!item.written && queued.isNotEmpty() && queued.none { it.written }) return false
            }
            Kind.CLIPBOARD -> {
                if (item.sensitive || item.createdAt <= lastIncomingClipboardAt) return false
                items.removeAll { it.kind == Kind.CLIPBOARD }
            }
            Kind.ACTION -> if (!item.written) return false
        }
        items.add(item)
        trim()
        return true
    }

    @Synchronized
    fun ack(id: String): Boolean = items.removeAll { it.id == id }

    @Synchronized
    fun remove(id: String) {
        items.removeAll { it.id == id }
    }

    @Synchronized
    fun markWritten(id: String) {
        val index = items.indexOfFirst { it.id == id }
        if (index >= 0) items[index] = items[index].copy(written = true)
    }

    @Synchronized
    fun noteIncomingClipboard(now: Long) {
        lastIncomingClipboardAt = now
        items.removeAll { it.kind == Kind.CLIPBOARD && it.createdAt <= now }
    }

    @Synchronized
    fun pending(now: Long): List<Item> {
        expire(now)
        return items.toList()
    }

    private fun expire(now: Long) {
        items.removeAll { now - it.createdAt >= it.ttl }
    }

    private fun trim() {
        var bytes = items.sumOf { it.size }
        while (items.size > maxItems || (bytes > maxBytes && items.isNotEmpty())) {
            bytes -= items.removeAt(0).size
        }
    }

    companion object {
        const val TTL_MS = 10 * 60 * 1000L
        const val SHORT_TTL_MS = 2 * 60 * 1000L

        private val TYPE_PREFIX = Regex("""^\s*\{\s*"type"\s*:\s*"([A-Za-z_]+)"""")
        private val ID_FORMAT = Regex("""^[A-Za-z0-9-]{1,64}$""")

        fun typeOf(json: String): String? = TYPE_PREFIX.find(json)?.groupValues?.get(1)

        fun isValidId(id: String?): Boolean = id != null && ID_FORMAT.matches(id)

        fun ackJson(id: String): String = """{"type":"ack","data":{"id":"$id"}}"""
    }
}

class RecentIds(private val capacity: Int = 1024) {

    private val seen = object : LinkedHashMap<String, Boolean>(capacity, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > capacity
    }

    @Synchronized
    fun firstSighting(id: String): Boolean = seen.put(id, true) == null
}
