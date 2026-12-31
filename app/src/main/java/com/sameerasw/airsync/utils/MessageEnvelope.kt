package com.sameerasw.airsync.utils

import java.util.UUID

object MessageEnvelope {

    const val VERSION = 2

    fun stamp(
        json: String,
        id: String = UUID.randomUUID().toString(),
        ts: Long = System.currentTimeMillis()
    ): String {
        val start = json.indexOfFirst { !it.isWhitespace() }
        val end = json.indexOfLast { !it.isWhitespace() }
        if (start < 0 || json[start] != '{' || json[end] != '}') return json

        val body = (start + 1..end).first { !json[it].isWhitespace() }
        if (json.startsWith("\"v\"", body)) return json

        val isEmpty = body == end
        val header = """"v":$VERSION,"id":"$id","ts":$ts"""
        return buildString(json.length + header.length + 1) {
            append('{')
            append(header)
            if (!isEmpty) append(',')
            append(json, start + 1, json.length)
        }
    }

    fun sequence(json: String, sid: String, seq: Long): String {
        val start = json.indexOfFirst { !it.isWhitespace() }
        val end = json.indexOfLast { !it.isWhitespace() }
        if (start < 0 || json[start] != '{' || json[end] != '}') return json

        val isEmpty = (start + 1..end).first { !json[it].isWhitespace() } == end
        val header = """"sid":"$sid","seq":$seq"""
        return buildString(json.length + header.length + 1) {
            append('{')
            append(header)
            if (!isEmpty) append(',')
            append(json, start + 1, json.length)
        }
    }
}
