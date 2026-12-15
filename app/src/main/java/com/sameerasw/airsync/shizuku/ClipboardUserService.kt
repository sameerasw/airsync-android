package com.sameerasw.airsync.shizuku

import android.content.ClipData
import android.content.IOnPrimaryClipChangedListener
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.util.Log
import java.lang.reflect.Method
import kotlin.system.exitProcess

// Runs in the Shizuku user service process (shell uid). Don't touch app singletons from here:
// there is no main looper and none of the app's state exists in this process.
class ClipboardUserService : IClipboardBridge.Stub() {

    private val clipboard: Any
    private val getPrimaryClip: Method
    private val addListener: Method
    private val removeListener: Method?

    @Volatile
    private var callback: IClipCallback? = null

    private val listener = object : IOnPrimaryClipChangedListener.Stub() {
        override fun dispatchPrimaryClipChanged() {
            onClipChanged()
        }
    }

    init {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, "clipboard") as IBinder
        clipboard = Class.forName("android.content.IClipboard\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)!!
        val methods = clipboard.javaClass.methods
        getPrimaryClip = methods.first { it.name == "getPrimaryClip" }
        addListener = methods.first { it.name == "addPrimaryClipChangedListener" }
        removeListener = methods.firstOrNull { it.name == "removePrimaryClipChangedListener" }

        addListener.invoke(clipboard, *buildArgs(addListener))
        Log.i(TAG, "Clipboard listener registered (uid=${Process.myUid()})")
    }

    // Hidden signatures gain attributionTag / deviceId arguments across releases, so fill by type
    private fun buildArgs(method: Method): Array<Any?> {
        var stringsSeen = 0
        return method.parameterTypes.map { type ->
            when {
                type == String::class.java -> if (stringsSeen++ == 0) SHELL_PACKAGE else null
                type == Int::class.javaPrimitiveType -> 0
                type.isAssignableFrom(listener.javaClass) -> listener
                else -> null
            }
        }.toTypedArray()
    }

    private fun onClipChanged() {
        try {
            val clip = getPrimaryClip.invoke(clipboard, *buildArgs(getPrimaryClip)) as? ClipData
                ?: return
            if (clip.itemCount == 0) return
            val item = clip.getItemAt(0)
            val text = (item.text ?: item.htmlText)?.toString()
            if (text.isNullOrBlank()) return
            val sensitive = try {
                clip.description?.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
            } catch (_: Exception) {
                false
            }
            callback?.onClip(text, sensitive)
        } catch (e: RemoteException) {
            Log.w(TAG, "Callback is gone", e)
            callback = null
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to read clipboard: ${e.javaClass.simpleName}")
        }
    }

    override fun setCallback(callback: IClipCallback?) {
        this.callback = callback
    }

    override fun destroy() {
        try {
            removeListener?.invoke(clipboard, *buildArgs(removeListener))
        } catch (_: Throwable) {
        }
        exitProcess(0)
    }

    companion object {
        private const val TAG = "AirSyncShizukuClip"
        private const val SHELL_PACKAGE = "com.android.shell"
        private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    }
}
