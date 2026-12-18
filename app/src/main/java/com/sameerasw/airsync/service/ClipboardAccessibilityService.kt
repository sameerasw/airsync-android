/*
 * Adapted from ClipSync (https://github.com/WinShell-Bhanu/Clipsync)
 * Copyright (c) 2026 Bhanu
 * Licensed under the MIT License. See THIRD_PARTY_NOTICES.md for the full license text.
 */
package com.sameerasw.airsync.service

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ClipboardManager
import android.content.pm.ApplicationInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.sameerasw.airsync.R
import com.sameerasw.airsync.data.local.DataStoreManager
import com.sameerasw.airsync.presentation.ui.activities.ClipboardGhostActivity
import com.sameerasw.airsync.shizuku.ShizukuClipboardBridge
import com.sameerasw.airsync.utils.ClipboardSyncManager
import com.sameerasw.airsync.utils.ClipboardUtil
import com.sameerasw.airsync.utils.WebSocketUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/**
 * Notices copies made in other apps and sends them to the Mac, without Shizuku or adb.
 *
 * Copy panel (Android 13+): after every copy SystemUI shows its clipboard panel. To an
 * accessibility service it is a SystemUI window without a title, but its views carry the ids
 * `com.android.systemui:id/clipboard_*` (seen on Android 16 and 17). A new panel arrives as a
 * window state change; a further copy while it is still shown re-announces it through
 * `clipboard_announcement_live_region` (a content-description change), once per different clip.
 * Content changes are only subscribed to while the panel is up.
 *
 * Reading: only the focused app may read the clipboard. A 1x1 px accessibility overlay takes
 * focus for a moment and reads (20-50 ms on an Android 17 phone; the keyboard of the app
 * in front stays open). Only if the overlay cannot be added is [ClipboardGhostActivity] used.
 * Only a clip copied in the last [MAX_CLIP_AGE_MS] is sent, and each clip once (by timestamp):
 * the panel also changes when it minimises, which is not a new copy.
 *
 * Phones without the panel keep the previous word-based detection.
 */
class ClipboardAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastEventTime = 0L
    private var lastLaunchTime = 0L
    private var copyWords = emptyList<String>()
    private var copiedWords = emptyList<String>()

    private var baseEventTypes = 0
    private var panelWindowId = NO_WINDOW
    private var lastClipTimestamp = 0L
    private var reader: View? = null
    private var readerAddedAt = -MIN_READ_INTERVAL_MS
    private var announcedMacClip = 0L

    /** Clipboard sync switch: with it off nothing is read, so the app in front keeps its focus. */
    @Volatile
    private var clipboardSyncOn = true
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onServiceConnected() {
        super.onServiceConnected()
        copyWords = resources.getStringArray(R.array.clipboard_copy_words).map { it.lowercase() }
        copiedWords = resources.getStringArray(R.array.clipboard_copied_words).map { it.lowercase() }
        baseEventTypes = serviceInfo?.eventTypes ?: 0
        scope.coroutineContext.cancelChildren()
        scope.launch {
            DataStoreManager.getInstance(applicationContext).getClipboardSyncEnabled()
                .catch { emit(true) }
                .collect { clipboardSyncOn = it }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        scope.cancel()
        handler.removeCallbacksAndMessages(null)
        removeReader()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()
        try {
            when {
                event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED -> onWindowsChanged(event)
                pkg == SYSTEM_UI -> onSystemUiEvent(event)
                // Once this phone has shown the panel it is the reliable signal; word matching
                // would only add reads for taps that copied nothing.
                !copyPanelSeen && pkg != null -> onAppEvent(event, pkg)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling accessibility event", e)
        }
    }

    // --- Copy panel ------------------------------------------------------------------------

    private fun onSystemUiEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                lookForPanel(event.windowId)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (event.windowId != panelWindowId) return
                if (event.contentChangeTypes and
                    AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION == 0) return
                if (event.source?.viewIdResourceName != ANNOUNCEMENT_ID) return
                handler.removeCallbacks(fallbackRead)
                // Writing a clip from the Mac is announced too, once; a second announcement is a
                // copy made on the phone right after it
                val received = ClipboardSyncManager.receivedFromMacAt()
                if (ClipboardSyncManager.receivedFromMacRecently() && received != announcedMacClip) {
                    announcedMacClip = received
                    return
                }
                readSoon()
            }
        }
    }

    private fun onWindowsChanged(event: AccessibilityEvent) {
        val changes = event.windowChanges
        if (changes and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) {
            if (panelWindowId != NO_WINDOW && event.windowId == panelWindowId) onPanelGone()
        } else if (changes and AccessibilityEvent.WINDOWS_CHANGE_ADDED != 0) {
            // Second way to see the panel, in case its own window state change does not come
            val added = windows.firstOrNull { it.id == event.windowId }
            if (added?.type == AccessibilityWindowInfo.TYPE_SYSTEM) lookForPanel(event.windowId)
        }
    }

    /** A new window may not expose its views yet, so it is looked at again a little later. */
    private fun lookForPanel(windowId: Int, attempt: Int = 0) {
        if (windowId == NO_WINDOW || windowId == panelWindowId) return
        if (isCopyPanel(windowId)) {
            onPanelShown(windowId)
            // The announcement normally follows within ~350 ms and triggers the read; read anyway
            // if it does not come (or came before the panel was recognised)
            handler.removeCallbacks(fallbackRead)
            handler.postDelayed(fallbackRead, ANNOUNCEMENT_WAIT_MS)
        } else if (attempt < PANEL_LOOK_DELAYS_MS.size) {
            handler.postDelayed({ lookForPanel(windowId, attempt + 1) }, PANEL_LOOK_DELAYS_MS[attempt])
        }
    }

    private fun onPanelShown(windowId: Int) {
        copyPanelSeen = true
        panelWindowId = windowId
        watchContent(true)
        handler.removeCallbacks(panelTimeout)
        handler.postDelayed(panelTimeout, PANEL_WATCH_MS)
    }

    private fun onPanelGone() {
        panelWindowId = NO_WINDOW
        handler.removeCallbacks(panelTimeout)
        handler.removeCallbacks(fallbackRead)
        watchContent(false)
    }

    /** The panel stays for as long as it is used: stop watching only when it is really gone. */
    private val panelTimeout = object : Runnable {
        override fun run() {
            val shown = try {
                windows.any { it.id == panelWindowId }
            } catch (_: Exception) {
                false
            }
            if (shown) handler.postDelayed(this, PANEL_WATCH_MS) else onPanelGone()
        }
    }

    // The panel without an announcement: our own write of a clip from the Mac also brings it up
    private val fallbackRead = Runnable {
        if (!ClipboardSyncManager.receivedFromMacRecently()) readSoon()
    }

    /** Content changes from every app are only wanted while the panel is shown. */
    private fun watchContent(on: Boolean) {
        val info = serviceInfo ?: return
        val wanted = if (on) baseEventTypes or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        else baseEventTypes
        if (info.eventTypes != wanted) {
            info.eventTypes = wanted
            serviceInfo = info
        }
    }

    private fun isCopyPanel(windowId: Int): Boolean {
        val root = try {
            windows.firstOrNull { it.id == windowId }?.root
        } catch (_: Exception) {
            null
        } ?: return false
        return root.packageName?.toString() == SYSTEM_UI && hasClipboardId(root)
    }

    private fun hasClipboardId(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_PANEL_NODES) {
            val node = queue.removeFirst()
            seen++
            if (node.viewIdResourceName?.startsWith(CLIPBOARD_ID_PREFIX) == true) return true
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return false
    }

    private fun readSoon() {
        // Also while the connection is being re-established: ClipboardSyncManager waits for it (30 s).
        // Skipped here, a copy made then was lost without a trace.
        if (!WebSocketUtil.recentlyConnected()) return
        if (ShizukuClipboardBridge.isActive) return
        if (!clipboardSyncOn) return
        if (getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true) return
        handler.removeCallbacks(readThroughOverlay)
        // Taking focus at most once per MIN_READ_INTERVAL_MS; a trigger inside it is deferred
        val sinceLast = SystemClock.elapsedRealtime() - readerAddedAt
        val wait = if (sinceLast < MIN_READ_INTERVAL_MS) MIN_READ_INTERVAL_MS - sinceLast else READ_DELAY_MS
        handler.postDelayed(readThroughOverlay, wait)
    }

    private val readThroughOverlay = Runnable {
        if (reader != null) return@Runnable
        val view = object : View(this) {
            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (hasWindowFocus) handler.post(::readAndRemove)
            }
        }
        val params = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // ALT_FOCUSABLE_IM: the keyboard of the app in front stays where it is
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
            title = "AirSyncClipboardReader"
        }
        try {
            getSystemService(WindowManager::class.java).addView(view, params)
            reader = view
            readerAddedAt = SystemClock.elapsedRealtime()
            handler.postDelayed(focusTimeout, FOCUS_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.w(TAG, "Clipboard reader overlay not added (${e.javaClass.simpleName}); using the activity")
            launchReader()
        }
    }

    private val focusTimeout = Runnable {
        if (reader == null) return@Runnable
        // No activity fallback here: if the overlay cannot get focus, an activity start would be a
        // visible focus change on every copy. The copy is skipped (share sheet / tile still work).
        Log.w(TAG, "Clipboard reader got no focus in $FOCUS_TIMEOUT_MS ms; copy not sent")
        removeReader()
    }

    private fun readAndRemove() {
        handler.removeCallbacks(focusTimeout)
        try {
            val clip = getSystemService(ClipboardManager::class.java)?.primaryClip ?: return
            val timestamp = clip.description?.timestamp ?: 0L
            val age = System.currentTimeMillis() - timestamp
            if (timestamp == lastClipTimestamp) return
            if (timestamp > 0L && age > MAX_CLIP_AGE_MS) return // the panel changed, not a new copy
            lastClipTimestamp = timestamp
            // Text only, like the Shizuku listener: coerceToText would turn an image or file clip
            // (also the Mac's own file push) into a content:// string or read a text/* stream on
            // the main thread
            val item = clip.takeIf { it.itemCount > 0 }?.getItemAt(0) ?: return
            val text = (item.text ?: item.htmlText)?.toString()
            if (text.isNullOrBlank()) return
            val sensitive = ClipboardUtil.isSensitive(clip.description)
            Log.i(TAG, "Copy on the phone (read in ${SystemClock.elapsedRealtime() - readerAddedAt} ms)")
            ClipboardSyncManager.onShizukuClipboard(applicationContext, text, sensitive)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read clipboard", e)
        } finally {
            removeReader()
        }
    }

    private fun removeReader() {
        val view = reader ?: return
        reader = null
        try {
            getSystemService(WindowManager::class.java)?.removeViewImmediate(view)
        } catch (_: Exception) {
        }
    }

    // --- Phones without the copy panel: word-based detection (unchanged) ---------------------

    private fun onAppEvent(event: AccessibilityEvent, pkg: String) {
        if (pkg == packageName || isGameApp(pkg)) return
        if (!clipboardSyncOn) return
        if (!WebSocketUtil.recentlyConnected()) return
        if (ShizukuClipboardBridge.isActive) return
        if (event.eventTime - lastEventTime < EVENT_DEBOUNCE_MS) return

        val detected = when (event.eventType) {
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED ->
                event.className == "android.widget.Toast" &&
                        matches(event.text.joinToString(" "), copiedWords)

            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val text = "${event.contentDescription ?: ""} ${event.text.joinToString(" ")}"
                !isCopyright(text) && isCopyClick(event, text)
            }

            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val text = "${event.contentDescription ?: ""} ${event.text.joinToString(" ")}"
                !isCopyright(text) && matches(text, copiedWords)
            }

            else -> false
        }

        if (detected) {
            lastEventTime = event.eventTime
            handler.postDelayed(::launchReader, READ_DELAY_MS)
        }
    }

    private fun isCopyClick(event: AccessibilityEvent, text: String): Boolean {
        val source = event.source ?: return matches(text, copyWords)
        return try {
            // A tap into a text field is not a copy, although the field may offer ACTION_COPY
            // while it holds text and its click event may carry that text
            !source.isEditable &&
                    (source.actionList.any { it.id == AccessibilityNodeInfo.ACTION_COPY } || matches(text, copyWords))
        } finally {
            if (Build.VERSION.SDK_INT < 34) {
                @Suppress("DEPRECATION")
                source.recycle()
            }
        }
    }

    private fun launchReader() {
        val now = System.currentTimeMillis()
        if (now - lastLaunchTime < LAUNCH_DEBOUNCE_MS) return
        lastLaunchTime = now
        ClipboardGhostActivity.read(this)
    }

    private fun matches(text: String, words: List<String>): Boolean {
        if (text.isBlank()) return false
        val lower = text.lowercase()
        return words.any { lower.contains(it) }
    }

    private fun isCopyright(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("copyright") || lower.contains("©")
    }

    private fun isGameApp(pkg: String): Boolean = try {
        packageManager.getApplicationInfo(pkg, 0).category == ApplicationInfo.CATEGORY_GAME
    } catch (_: Exception) {
        false
    }

    companion object {
        private const val TAG = "ClipboardA11yService"
        private const val SYSTEM_UI = "com.android.systemui"
        private const val CLIPBOARD_ID_PREFIX = "com.android.systemui:id/clipboard_"
        private const val ANNOUNCEMENT_ID = "com.android.systemui:id/clipboard_announcement_live_region"
        private const val NO_WINDOW = -1
        private const val MAX_PANEL_NODES = 60
        private val PANEL_LOOK_DELAYS_MS = longArrayOf(100L, 250L)
        private const val PANEL_WATCH_MS = 15_000L
        private const val MAX_CLIP_AGE_MS = 3_000L
        private const val FOCUS_TIMEOUT_MS = 400L
        private const val ANNOUNCEMENT_WAIT_MS = 800L
        private const val MIN_READ_INTERVAL_MS = 1_000L
        private const val EVENT_DEBOUNCE_MS = 1000L
        private const val LAUNCH_DEBOUNCE_MS = 700L
        private const val READ_DELAY_MS = 50L

        /** This phone has shown SystemUI's copy panel (kept for the process lifetime). */
        @Volatile
        private var copyPanelSeen = false
    }
}
