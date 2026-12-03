package com.sameerasw.airsync.shizuku

import android.content.ClipData
import android.content.IOnPrimaryClipChangedListener
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import java.lang.reflect.Method
import kotlin.system.exitProcess

/**
 * Runs inside a Shizuku UserService process, i.e. with the shell uid.
 *
 * Since Android 10 only the focused app / default IME may read the clipboard. The shell uid holds
 * READ_CLIPBOARD_IN_BACKGROUND, so from here we can register a real clipboard change listener and
 * read the clip without any focus tricks. The text is forwarded to the app over [IClipCallback].
 *
 * Hidden framework APIs are reached by reflection; signatures are matched by parameter type so the
 * code tolerates the extra attributionTag / deviceId arguments added in newer Android releases.
 */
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
        Log.i(TAG, "Clipboard listener registered (uid=${android.os.Process.myUid()})")
    }

    /** Fill hidden-API arguments: listener, calling package, then nulls / zeros. */
    private fun buildArgs(method: Method): Array<Any?> {
        var stringsSeen = 0
        return method.parameterTypes.map { type ->
            when {
                type == String::class.java -> if (stringsSeen++ == 0) SHELL_PACKAGE else null
                type == Int::class.javaPrimitiveType -> 0 // userId 0, Context.DEVICE_ID_DEFAULT
                type.isAssignableFrom(listener.javaClass) -> listener
                else -> null
            }
        }.toTypedArray()
    }

    private fun currentText(): String? {
        val clip = getPrimaryClip.invoke(clipboard, *buildArgs(getPrimaryClip)) as? ClipData
            ?: return null
        if (clip.itemCount == 0) return null
        val item = clip.getItemAt(0)
        return (item.text ?: item.htmlText)?.toString()
    }

    private fun onClipChanged() {
        try {
            val text = currentText()
            if (text.isNullOrBlank()) return
            callback?.onClip(text)
        } catch (e: RemoteException) {
            Log.w(TAG, "Callback is gone", e)
            callback = null
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to read clipboard", e)
        }
    }

    override fun setCallback(callback: IClipCallback?) {
        this.callback = callback
    }

    override fun readClip(): String? = try {
        currentText()
    } catch (e: Throwable) {
        Log.e(TAG, "readClip failed", e)
        null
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
    }
}
