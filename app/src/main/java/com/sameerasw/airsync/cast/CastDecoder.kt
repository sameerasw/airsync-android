package com.sameerasw.airsync.cast

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import android.view.Surface

/**
 * H.264 (Annex B) decoder that draws straight onto a Surface. Low latency: if the decoder falls behind,
 * delta frames are dropped and a key frame is requested via [onNeedKey].
 */
class CastDecoder(private val onNeedKey: () -> Unit) {
    private val lock = Any()
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var w = 0
    private var h = 0
    private var isHevc = false
    private var waitKey = true
    private var lastKeyAsk = 0L
    @Volatile private var outThread: Thread? = null
    @Volatile private var running = false

    fun setSurface(s: Surface?) {
        synchronized(lock) {
            if (s == null) { releaseLocked(); surface = null; return }
            surface = s
        }
        onNeedKey()
    }

    /** Called with every frame; (re)creates the codec on the first key frame and whenever the size changes. */
    fun feed(data: ByteArray, off: Int, len: Int, key: Boolean, hevc: Boolean, fw: Int, fh: Int) {
        synchronized(lock) {
            val s = surface ?: return
            if (key && (codec == null || fw != w || fh != h || hevc != isHevc)) {
                releaseLocked()
                try {
                    val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
                    val f = MediaFormat.createVideoFormat(mime, fw, fh)
                    f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    f.setInteger(MediaFormat.KEY_PRIORITY, 0)
                    val c = MediaCodec.createDecoderByType(mime)
                    c.configure(f, s, null, 0)
                    c.start()
                    codec = c; w = fw; h = fh; isHevc = hevc; waitKey = false
                    startOutput(c)
                } catch (e: Exception) {
                    Log.e(TAG, "decoder start failed: ${e.message}")
                    releaseLocked(); return
                }
            }
            val c = codec
            if (c == null || waitKey && !key) { askKey(); return }
            try {
                val i = c.dequeueInputBuffer(8_000)
                if (i < 0) {                       // decoder is behind: drop and resync on the next key frame
                    waitKey = true; askKey(); return
                }
                val buf = c.getInputBuffer(i) ?: return
                buf.clear()
                if (len > buf.capacity()) { c.queueInputBuffer(i, 0, 0, 0, 0); waitKey = true; askKey(); return }
                buf.put(data, off, len)
                c.queueInputBuffer(i, 0, len, System.nanoTime() / 1000, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                if (key) waitKey = false
            } catch (e: Exception) {
                Log.e(TAG, "decode error: ${e.message}")
                releaseLocked()
                askKey()
            }
        }
    }

    private fun askKey() {
        val now = System.currentTimeMillis()
        if (now - lastKeyAsk >= 500) { lastKeyAsk = now; onNeedKey() }
    }

    private fun startOutput(c: MediaCodec) {
        running = true
        val t = Thread {
            val info = MediaCodec.BufferInfo()
            while (running) {
                try {
                    val o = c.dequeueOutputBuffer(info, 10_000)
                    if (o >= 0) c.releaseOutputBuffer(o, true)
                } catch (_: Exception) { break }
            }
        }
        t.isDaemon = true
        t.name = "cast-out"
        outThread = t
        t.start()
    }

    private fun releaseLocked() {
        running = false
        val c = codec
        codec = null; w = 0; h = 0; waitKey = true
        try { c?.stop() } catch (_: Exception) {}
        try { c?.release() } catch (_: Exception) {}
        outThread = null
    }

    fun release() = synchronized(lock) { releaseLocked() }

    companion object { private const val TAG = "CastDecoder" }
}
