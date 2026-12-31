package com.sameerasw.airsync.utils

import java.io.ByteArrayOutputStream

data class PairingLink(
    val ips: List<String>,
    val port: Int,
    val name: String?,
    val isPlus: Boolean,
    val key: String
) {
    val ip: String get() = ips.joinToString(",")

    companion object {
        private const val SCHEME = "airsync://"

        fun parse(link: String?): PairingLink? {
            val text = link?.trim() ?: return null
            if (!text.startsWith(SCHEME, ignoreCase = true)) return null
            val rest = text.substring(SCHEME.length)
            return if (rest.startsWith("pair?", ignoreCase = true) || rest.startsWith("pair/?", ignoreCase = true)) {
                parseV2(rest.substringAfter('?'))
            } else {
                parseLegacy(rest)
            }
        }

        private fun parseV2(query: String): PairingLink? {
            val params = query.split('&').mapNotNull { part ->
                val name = part.substringBefore('=', "")
                if (name.isEmpty()) null else name to (decode(part.substringAfter('=', "")) ?: return null)
            }.toMap()
            if (params["v"] != "2") return null
            return build(params["ip"], params["port"], params["name"], params["plus"], params["key"])
        }

        private fun parseLegacy(rest: String): PairingLink? {
            val authority = rest.substringBefore('?')
            val params = rest.substringAfter('?', "").split('?').associate {
                it.substringBefore('=', "") to it.substringAfter('=', "")
            }
            if (!authority.contains(':')) return null
            val name = params["name"]?.let { decode(it.replace("+", "%20")) ?: return null }
            return build(authority.substringBeforeLast(':'), authority.substringAfterLast(':'), name, params["plus"], params["key"])
        }

        private fun build(ip: String?, port: String?, name: String?, plus: String?, key: String?): PairingLink? {
            val ips = ip?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val portNumber = port?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val validKey = key?.takeIf { CryptoUtil.parseKey(it) != null } ?: return null
            if (ips.isEmpty()) return null
            return PairingLink(ips, portNumber, name?.takeIf { it.isNotEmpty() }, plus.toBoolean(), validKey)
        }

        private fun decode(value: String): String? {
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '%') {
                    if (i + 2 >= value.length) return null
                    val byte = value.substring(i + 1, i + 3).toIntOrNull(16) ?: return null
                    out.write(byte)
                    i += 3
                } else {
                    out.write(c.toString().toByteArray(Charsets.UTF_8))
                    i++
                }
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        }

        fun encode(value: String): String = buildString {
            value.toByteArray(Charsets.UTF_8).forEach { b ->
                val c = b.toInt().toChar()
                if (c.isLetterOrDigit() && c.code < 128 || c in "-._~") append(c)
                else append('%').append("%02X".format(b.toInt() and 0xFF))
            }
        }

        fun toV2(link: PairingLink): String =
            "${SCHEME}pair?v=2&ip=${encode(link.ip)}&port=${link.port}" +
                    (link.name?.let { "&name=${encode(it)}" } ?: "") +
                    "&plus=${link.isPlus}&key=${encode(link.key)}"
    }
}
