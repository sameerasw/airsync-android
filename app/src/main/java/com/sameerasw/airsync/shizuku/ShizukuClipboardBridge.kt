package com.sameerasw.airsync.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.sameerasw.airsync.BuildConfig
import com.sameerasw.airsync.utils.ClipboardSyncManager
import rikka.shizuku.Shizuku

/**
 * Keeps a Shizuku [ClipboardUserService] bound for as long as the app process lives and feeds every
 * clipboard change into [ClipboardSyncManager], which applies the usual setting / echo checks and
 * sends it to the Mac. Without Shizuku running this is a no-op.
 */
object ShizukuClipboardBridge {
    private const val TAG = "ShizukuClipBridge"
    private const val PERMISSION_REQUEST_CODE = 4242

    private lateinit var appContext: Context
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var bridge: IClipboardBridge? = null

    @Volatile
    private var permissionRequested = false

    /** True while the shell-side listener is bound; the accessibility fallback stays idle then. */
    val isActive: Boolean get() = bridge?.asBinder()?.isBinderAlive == true

    private val serviceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, ClipboardUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("clipboard")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.SHIZUKU_SERVICE_VERSION)
    }

    private val callback = object : IClipCallback.Stub() {
        override fun onClip(text: String?) {
            if (text.isNullOrBlank()) return
            ClipboardSyncManager.onShizukuClipboard(appContext, text)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null || !service.pingBinder()) return
            val b = IClipboardBridge.Stub.asInterface(service)
            try {
                b.setCallback(callback)
                bridge = b
                Log.i(TAG, "Shizuku clipboard listener connected")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to attach clipboard callback", e)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bridge = null
            Log.w(TAG, "Shizuku clipboard listener disconnected")
            main.postDelayed(::tryBind, 2000)
        }
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { main.post(::tryBind) }
    private val binderDead = Shizuku.OnBinderDeadListener { bridge = null }
    private val permissionResult =
        Shizuku.OnRequestPermissionResultListener { code, result ->
            if (code == PERMISSION_REQUEST_CODE && result == PackageManager.PERMISSION_GRANTED) {
                main.post(::tryBind)
            }
        }

    fun init(context: Context) {
        appContext = context.applicationContext
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)
    }

    private fun tryBind() {
        if (isActive) return
        try {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11()) return
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                if (!permissionRequested && !Shizuku.shouldShowRequestPermissionRationale()) {
                    permissionRequested = true
                    Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
                }
                return
            }
            Shizuku.bindUserService(serviceArgs, connection)
        } catch (e: Throwable) {
            Log.e(TAG, "Unable to bind Shizuku clipboard service", e)
        }
    }
}
