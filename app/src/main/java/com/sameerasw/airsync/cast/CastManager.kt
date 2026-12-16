package com.sameerasw.airsync.cast

import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import com.sameerasw.airsync.utils.WebSocketUtil
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class CastSource(val id: Int, val name: String, val w: Int, val h: Int, val main: Boolean)

data class CastState(
    val live: Boolean = false,              // false = request sent, waiting for the Mac (it asks the person at the Mac first)
    val mode: String = "share",             // share | extend
    val videoW: Int = 0,
    val videoH: Int = 0,
    val srcW: Int = 0,
    val srcH: Int = 0,
    val fps: Int = 30,
    val codec: String = "h264",
    val control: Boolean = false,
    val controlWhy: String? = null,         // "accessibility": the Mac could not grant control
    val sharp: Boolean = false,             // extended display really runs at 2x pixels
    val locked: Boolean = false,            // the Mac's lock screen is up
    val audioSupported: Boolean = false,
    val audioOn: Boolean = false,
    val sources: List<CastSource> = emptyList(),
    val display: Int = 0,
    val quality: String = "balanced",
)

data class CastStats(val fps: Int = 0, val kbps: Int = 0)

/**
 * Phone side of "Mac screen on the phone". The Mac does the capture and the encoding; this object turns the
 * castStart / castState / castNote / castStop messages and the binary frames into observable state and sends
 * requests, live settings and touch / key input back.
 */
object CastManager {
    private const val TAG = "CastManager"
    private val main = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(CastState())
    val state: StateFlow<CastState> = _state.asStateFlow()

    private val _ended = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Emits the reason once when the cast is over (from the Mac, the phone or a lost connection). */
    val ended: SharedFlow<String> = _ended.asSharedFlow()

    private val _stats = MutableStateFlow(CastStats())
    val stats: StateFlow<CastStats> = _stats.asStateFlow()

    @Volatile var active = false; private set
    @Volatile private var requested = false          // a request is out (or the cast runs)
    /** A request is out or the cast is running (so a re-created viewer must not ask again). */
    val inProgress: Boolean get() = active || requested
    @Volatile var control = false; private set

    val decoder = CastDecoder { send("castKey", JSONObject()) }

    private var wantAudio = false
    private var wantQuality = "balanced"
    private val rxFrames = AtomicInteger()
    private val rxBytes = AtomicLong()
    private val statsTick = object : Runnable {
        override fun run() {
            if (!active) return
            _stats.value = CastStats(rxFrames.getAndSet(0), (rxBytes.getAndSet(0) * 8 / 1000).toInt())
            main.postDelayed(this, 1000)
        }
    }

    // ---- requests

    /** Ask the Mac to start mirroring a display. The person at the Mac must allow it. */
    fun request(wantControl: Boolean, maxW: Int, maxH: Int, o: CastOptions, display: Int? = null) {
        begin("share", o)
        val j = JSONObject().put("codecs", codecs()).put("mode", "share").put("control", wantControl)
            .put("maxW", maxW).put("maxH", maxH).put("fps", o.fps).put("quality", o.quality).put("audio", o.audio)
        if (display != null) j.put("display", display)
        send("castRequest", j)
    }

    /**
     * Ask the Mac to add an extra display for this phone's screen (pxW x pxH real pixels) and stream it here.
     * With sharp text the Mac makes a 2x display: it lays out in half the points and still streams pxW x pxH pixels.
     */
    fun requestExtend(wantControl: Boolean, pxW: Int, pxH: Int, o: CastOptions) {
        begin("extend", o)
        val w = if (o.sharp) (pxW / 2) and 1.inv() else pxW and 1.inv()
        val h = if (o.sharp) (pxH / 2) and 1.inv() else pxH and 1.inv()
        send(
            "castRequest",
            JSONObject().put("codecs", codecs()).put("mode", "extend").put("control", wantControl).put("w", w).put("h", h)
                .put("hidpi", o.sharp).put("maxW", pxW).put("maxH", pxH).put("fps", o.fps).put("quality", o.quality).put("audio", o.audio)
        )
    }

    /**
     * The phone was rotated: the Mac display must take the new shape. Stops the Mac's display and asks for a new one
     * (the Mac no longer asks the person first), without ending the viewer.
     */
    fun restartExtend(wantControl: Boolean, pxW: Int, pxH: Int, o: CastOptions) {
        if (!(active || requested)) return
        send("castStop", JSONObject().put("why", "resize"))
        active = false; control = false
        main.removeCallbacks(statsTick)
        decoder.release()
        CastAudio.stop()
        _stats.value = CastStats()
        _state.value = CastState(mode = "extend", fps = o.fps, quality = o.quality)    // not live: the viewer shows "waiting" until the new display is up
        main.postDelayed({ if (requested) requestExtend(wantControl, pxW, pxH, o) }, 700)
    }

    /** A lost connection ends the cast (the Mac stops too). */
    private val connListener: (Boolean) -> Unit = { up -> if (!up && requested) endLocal("disconnected", true) }

    private fun begin(mode: String, o: CastOptions) {
        wantAudio = o.audio; wantQuality = o.quality
        requested = true
        WebSocketUtil.unregisterConnectionStatusListener(connListener)
        WebSocketUtil.registerConnectionStatusListener(connListener)
        _state.value = CastState(mode = mode, fps = o.fps, quality = o.quality)
    }

    fun stop(why: String = "phone") {
        if (active || requested) send("castStop", JSONObject().put("why", why))
        endLocal(why, false)
    }

    // ---- live settings (no restart)

    fun setQuality(q: String) { wantQuality = q; _state.update { it.copy(quality = q) }; config(JSONObject().put("quality", q)) }
    fun setFps(f: Int) { _state.update { it.copy(fps = f) }; config(JSONObject().put("fps", f)) }

    fun setAudio(on: Boolean) {
        if (on && !_state.value.audioSupported) return
        wantAudio = on
        if (on) CastAudio.start() else CastAudio.stop()
        _state.update { it.copy(audioOn = on) }
        config(JSONObject().put("audio", on))
    }

    fun switchDisplay(id: Int) = config(JSONObject().put("display", id))
    fun requestSources() { if (active) send("castSources", JSONObject()) }
    fun requestKeyFrame() = send("castKey", JSONObject())

    private fun config(d: JSONObject) { if (active) send("castConfig", d) }

    // ---- input

    fun sendInput(d: JSONObject) { if (active && control) send("castInput", d) }

    /** Text from AirSync's keyboard sheet. With Ctrl / Option / Command held it becomes a key combo on the Mac. */
    fun sendType(text: String, mods: List<String>) {
        if (!active || !control || text.isEmpty()) return
        val combo = mods.any { it == "ctrl" || it == "option" || it == "command" || it == "fn" }
        if (combo && text.length == 1) {
            val kc = com.sameerasw.airsync.presentation.ui.components.MacKeycodes.getKeyCode(text[0])
            if (kc != null) { sendKeyCode(kc, mods); return }
        }
        sendInput(JSONObject().put("k", "t").put("text", text.take(200)))
    }

    fun sendKeyCode(kc: Int, mods: List<String>) {
        sendInput(JSONObject().put("k", "kc").put("kc", kc).put("mods", JSONArray(mods)))
    }

    // ---- from the Mac

    /** Called from the WebSocket thread for every cast* message. */
    fun onMessage(type: String, data: JSONObject) {
        when (type) {
            "castStart" -> {
                control = data.optBoolean("control")
                active = true
                val audioOk = data.optBoolean("audio")
                val on = wantAudio && audioOk
                if (on) CastAudio.start()
                rxFrames.set(0); rxBytes.set(0)
                _state.update {
                    it.copy(
                        live = true, mode = data.optString("mode", it.mode),
                        videoW = data.optInt("w"), videoH = data.optInt("h"), srcW = data.optInt("srcW"), srcH = data.optInt("srcH"),
                        fps = data.optInt("fps", it.fps), codec = data.optString("codec", "h264"),
                        control = control, controlWhy = data.optString("why").ifEmpty { null },
                        sharp = data.optBoolean("sharp"), locked = data.optBoolean("locked"),
                        audioSupported = audioOk, audioOn = on,
                    )
                }
                main.removeCallbacks(statsTick); main.postDelayed(statsTick, 1000)
            }
            "castState" -> {
                control = data.optBoolean("control")
                _state.update { it.copy(control = control, controlWhy = data.optString("why").ifEmpty { null }) }
            }
            "castNote" -> onNote(data)
            "castStop" -> endLocal(data.optString("why", "mac"), true)
        }
    }

    private fun onNote(d: JSONObject) {
        _state.update { s ->
            var n = s
            if (d.has("locked")) n = n.copy(locked = d.optBoolean("locked"))
            if (d.has("srcW") && d.has("srcH")) n = n.copy(srcW = d.optInt("srcW"), srcH = d.optInt("srcH"))
            if (d.has("w") && d.has("h")) n = n.copy(videoW = d.optInt("w"), videoH = d.optInt("h"))
            if (d.has("fps")) n = n.copy(fps = d.optInt("fps"))
            if (d.has("display")) n = n.copy(display = d.optInt("display"))
            if (d.has("current")) n = n.copy(display = d.optInt("current"))
            d.optJSONArray("sources")?.let { a ->
                n = n.copy(sources = (0 until a.length()).mapNotNull { i ->
                    a.optJSONObject(i)?.let { o -> CastSource(o.optInt("id"), o.optString("name", "Display"), o.optInt("w"), o.optInt("h"), o.optBoolean("main")) }
                })
            }
            n
        }
    }

    /** Binary message (already decrypted): video [0x56][flags: bit0 key, bit1 H.265][u16 w][u16 h][Annex B], or audio [0x41][s16le]. */
    fun onBinaryFrame(b: ByteArray) {
        if (!active || b.isEmpty()) return
        if (b[0] == 0x41.toByte()) {
            if (_state.value.audioOn) CastAudio.write(b, 1, b.size - 1)
            return
        }
        if (b.size < 7 || b[0] != 0x56.toByte()) return
        val flags = b[1].toInt()
        val w = ((b[2].toInt() and 0xff) shl 8) or (b[3].toInt() and 0xff)
        val h = ((b[4].toInt() and 0xff) shl 8) or (b[5].toInt() and 0xff)
        rxFrames.incrementAndGet(); rxBytes.addAndGet(b.size.toLong())
        decoder.feed(b, 6, b.size - 6, flags and 1 != 0, flags and 2 != 0, w, h)
    }

    /** Codecs this phone can decode in HARDWARE, best first. */
    private fun codecs(): JSONArray {
        val out = JSONArray()
        try {
            val hw = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any { i ->
                !i.isEncoder && i.isHardwareAccelerated && i.supportedTypes.any { it.equals("video/hevc", true) }
            }
            if (hw) out.put("h265")
        } catch (_: Exception) {}
        out.put("h264")
        return out
    }

    /** castFrame as JSON (old path, unused by the current Mac build). */
    fun onFrame(data: JSONObject) {
        if (!active) return
        try {
            val bytes = Base64.decode(data.getString("d"), Base64.NO_WRAP)
            decoder.feed(bytes, 0, bytes.size, data.optInt("k") == 1, false, data.optInt("w", _state.value.videoW), data.optInt("h", _state.value.videoH))
        } catch (e: Exception) {
            Log.e(TAG, "bad frame: ${e.message}")
        }
    }

    private fun endLocal(why: String, fromMac: Boolean) {
        val was = active || requested
        active = false; control = false; requested = false
        WebSocketUtil.unregisterConnectionStatusListener(connListener)
        main.removeCallbacks(statsTick)
        decoder.release()
        CastAudio.stop()
        _stats.value = CastStats()
        _state.value = CastState()
        if (was || fromMac) _ended.tryEmit(why)
    }

    private fun send(type: String, data: JSONObject) {
        try {
            WebSocketUtil.sendMessage(JSONObject().put("type", type).put("data", data).toString())
        } catch (e: Exception) {
            Log.e(TAG, "send $type failed: ${e.message}")
        }
    }
}
