package com.sameerasw.airsync.cast

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlin.math.max

/**
 * Plays the Mac's sound: s16le interleaved stereo at 48 kHz. Writes never block; whatever does not fit in the
 * ~200 ms buffer is dropped, so the delay can never grow past that.
 */
object CastAudio {
    private const val TAG = "CastAudio"
    private const val RATE = 48_000
    private var track: AudioTrack? = null

    @Synchronized
    fun start() {
        if (track != null) return
        try {
            val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val bytes = max(min, RATE * 4 / 5)   // ~200 ms of stereo s16
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bytes)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
            t.play()
            track = t
        } catch (e: Exception) {
            Log.e(TAG, "audio start failed: ${e.message}")
            track = null
        }
    }

    @Synchronized
    fun write(b: ByteArray, off: Int, len: Int) {
        val t = track ?: return
        try { t.write(b, off, len, AudioTrack.WRITE_NON_BLOCKING) } catch (_: Exception) {}
    }

    @Synchronized
    fun stop() {
        val t = track ?: return
        track = null
        try { t.stop() } catch (_: Exception) {}
        try { t.release() } catch (_: Exception) {}
    }
}
