package com.sameerasw.airsync.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.sameerasw.airsync.BuildConfig
import com.sameerasw.airsync.data.local.DataStoreManager
import com.sameerasw.airsync.utils.ClipboardSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

// Binds only when the user agreed in the disclosure dialog, granted AirSync in Shizuku and has
// clipboard sync on. Anything else leaves the shell-side listener unbound.
object ShizukuClipboardBridge {
    private const val TAG = "ShizukuClipBridge"
    private const val RETRY_DELAY_MS = 2000L

    private lateinit var appContext: Context
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var bridge: IClipboardBridge? = null

    @Volatile
    private var bound = false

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
        override fun onClip(text: String?, sensitive: Boolean) {
            if (text.isNullOrBlank()) return
            ClipboardSyncManager.onShizukuClipboard(appContext, text, sensitive)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null || !service.pingBinder()) return
            val remote = IClipboardBridge.Stub.asInterface(service)
            try {
                remote.setCallback(callback)
                bridge = remote
                Log.i(TAG, "Shizuku clipboard listener connected")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to attach clipboard callback", e)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bridge = null
            bound = false
            Log.w(TAG, "Shizuku clipboard listener disconnected")
            main.postDelayed({ evaluate() }, RETRY_DELAY_MS)
        }
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { evaluate() }
    private val binderDead = Shizuku.OnBinderDeadListener {
        bridge = null
        bound = false
    }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { code, _ ->
        if (code == ShizukuHelper.PERMISSION_REQUEST_CODE) evaluate()
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)
    }

    fun onUserConsented() {
        scope.launch {
            DataStoreManager(appContext).setShizukuClipboardConsent(true)
            evaluate()
        }
    }

    // syncEnabled lets callers pass a setting they just changed, ahead of the DataStore write
    fun evaluate(syncEnabled: Boolean? = null) {
        if (!::appContext.isInitialized) return
        scope.launch {
            val store = DataStoreManager(appContext)
            val wanted = (syncEnabled ?: store.getClipboardSyncEnabled().first()) &&
                    store.getShizukuClipboardConsent().first() &&
                    ShizukuHelper.hasPermission()
            main.post { if (wanted) bind() else unbind() }
        }
    }

    private fun bind() {
        if (bound || isActive) return
        try {
            bound = true
            Shizuku.bindUserService(serviceArgs, connection)
        } catch (e: Throwable) {
            bound = false
            Log.e(TAG, "Unable to bind Shizuku clipboard service", e)
        }
    }

    private fun unbind() {
        if (!bound && bridge == null) return
        try {
            bridge?.setCallback(null)
            Shizuku.unbindUserService(serviceArgs, connection, true)
        } catch (e: Throwable) {
            Log.w(TAG, "Unable to unbind Shizuku clipboard service", e)
        }
        bridge = null
        bound = false
    }
}
