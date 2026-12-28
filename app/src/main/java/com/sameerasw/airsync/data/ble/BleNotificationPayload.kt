package com.sameerasw.airsync.data.ble

object BleNotificationPayload {

    const val MAX_SEALED_BYTES = 500 - BleCipher.OVERHEAD

    fun plain(pkg: String, appName: String, title: String, text: String): String =
        listOf(pkg, appName, title, text).joinToString(BleConstants.DELIMITER)

    fun sealed(pkg: String, appName: String, title: String, text: String, id: String, maxBytes: Int = MAX_SEALED_BYTES): String {
        val fields = listOf(pkg, appName, title, text, id).map { it.replace(BleConstants.DELIMITER, " ") }
        val delimiterBytes = BleConstants.DELIMITER.toByteArray(Charsets.UTF_8).size * 4
        val fixed = bytes(fields[0]) + bytes(fields[1]) + bytes(fields[4]) + delimiterBytes
        val titleRoom = maxOf(0, maxBytes - fixed)
        val cutTitle = BleCipher.truncateUtf8(fields[2], titleRoom)
        val cutText = BleCipher.truncateUtf8(fields[3], maxOf(0, titleRoom - bytes(cutTitle)))
        return listOf(fields[0], fields[1], cutTitle, cutText, fields[4]).joinToString(BleConstants.DELIMITER)
    }

    private fun bytes(value: String) = value.toByteArray(Charsets.UTF_8).size
}
