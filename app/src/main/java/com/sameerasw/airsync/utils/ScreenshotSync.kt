package com.sameerasw.airsync.utils

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import com.sameerasw.airsync.data.local.DataStoreManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Sends every screenshot taken on this phone to the Mac clipboard (as an image).
 * Watches the media library for a new picture whose name or folder says "screenshot".
 * Needs the app to be allowed to read photos (All files access, or Photos and videos).
 */
object ScreenshotSync {
    private const val TAG = "ScreenshotSync"
    private const val MAX_SIDE = 4096
    private const val MAX_BYTES = 8_000_000      // the message grows about 1.8x on the wire (two base64 layers) and the socket queue holds 16 MB
    private const val MAX_AGE_S = 30L

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.IO)
    private var observer: ContentObserver? = null
    private var pending: Runnable? = null
    @Volatile private var lastId = -1L

    fun start(context: Context) {
        if (observer != null) return
        val app = context.applicationContext
        val obs = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                pending?.let { main.removeCallbacks(it) }
                val r = Runnable { scope.launch { check(app) } }
                pending = r
                main.postDelayed(r, 700)          // the file is still being written when the first change arrives
            }
        }
        try {
            app.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, obs)
            observer = obs
            scope.launch { latestScreenshotId(app)?.let { lastId = it } }     // screenshots that already exist are not sent
            Log.d(TAG, "watching for screenshots")
        } catch (e: Exception) {
            Log.e(TAG, "cannot watch the media library: ${e.message}")
        }
    }

    fun stop(context: Context) {
        observer?.let { try { context.applicationContext.contentResolver.unregisterContentObserver(it) } catch (_: Exception) {} }
        observer = null
    }

    private fun latestScreenshotId(app: Context): Long? {
        val proj = buildList {
            add(MediaStore.Images.Media._ID); add(MediaStore.Images.Media.DISPLAY_NAME); add(MediaStore.Images.Media.DATE_ADDED)
            if (Build.VERSION.SDK_INT >= 29) add(MediaStore.Images.Media.RELATIVE_PATH)
        }.toTypedArray()
        val since = System.currentTimeMillis() / 1000 - MAX_AGE_S
        return try {
            app.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj,
                "${MediaStore.Images.Media.DATE_ADDED} >= ?", arrayOf(since.toString()),
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { c ->
                var n = 0
                while (c.moveToNext() && n++ < 15) {
                    val name = c.getString(1) ?: ""
                    val path = if (Build.VERSION.SDK_INT >= 29) c.getString(3) ?: "" else ""
                    val tag = "$path/$name".lowercase()
                    if (tag.contains("screenshot") || tag.contains("screen_shot") || tag.contains("screen shot")) return c.getLong(0)
                }
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "cannot read the media library (allow AirSync to read photos): ${e.message}")
            null
        }
    }

    private suspend fun check(app: Context) {
        val id = latestScreenshotId(app) ?: return
        if (id == lastId) return
        lastId = id
        try {
            if (!DataStoreManager(app).getClipboardSyncEnabled().first()) return
            if (!WebSocketUtil.isConnected()) return
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            val bmp = decode(app, uri) ?: return
            val (bytes, mime) = encode(bmp) ?: run { Log.w(TAG, "screenshot too large to send"); return }
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val json = JSONObject().put("type", "clipboardUpdate")
                .put("data", JSONObject().put("image", b64).put("mime", mime)).toString()
            val ok = WebSocketUtil.sendMessage(json)
            Log.d(TAG, "screenshot sent to the Mac clipboard: ok=$ok, $mime, ${bytes.size / 1024} KB")
        } catch (e: Throwable) {          // includes OutOfMemoryError: a big screenshot must never crash the service
            Log.e(TAG, "sending the screenshot failed: ${e.message}")
        }
    }

    /** Full-quality PNG when it fits in MAX_BYTES; otherwise JPEG at falling quality, then a smaller picture, until it fits. */
    private fun encode(source: Bitmap): Pair<ByteArray, String>? {
        var bmp = source
        try {
            repeat(5) {
                val png = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                if (png.size <= MAX_BYTES) return png to "image/png"
                for (q in intArrayOf(95, 88, 80)) {
                    val jpg = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
                    if (jpg.size <= MAX_BYTES) return jpg to "image/jpeg"
                }
                val smaller = Bitmap.createScaledBitmap(bmp, (bmp.width * 3) / 4, (bmp.height * 3) / 4, true)
                if (bmp !== source) bmp.recycle()
                bmp = smaller
            }
            return null
        } finally {
            if (bmp !== source) bmp.recycle()
            source.recycle()
        }
    }

    private fun decode(app: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }
}
