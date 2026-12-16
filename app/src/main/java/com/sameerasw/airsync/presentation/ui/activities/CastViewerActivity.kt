package com.sameerasw.airsync.presentation.ui.activities

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.sameerasw.airsync.cast.CastManager
import com.sameerasw.airsync.cast.CastPrefs
import com.sameerasw.airsync.presentation.ui.screens.CastViewerScreen
import com.sameerasw.airsync.presentation.viewmodel.AirSyncViewModel
import com.sameerasw.airsync.ui.theme.AirSyncTheme
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/**
 * Host for [CastViewerScreen]: edge-to-edge, system bars hidden (swipe to peek), screen kept on.
 * Extra "mode" = "extend" asks the Mac for an extra display sized like this phone; otherwise it mirrors a Mac display.
 */
class CastViewerActivity : ComponentActivity() {

    private var extendMode = false
    private var extW = 0
    private var extH = 0
    private lateinit var castPrefs: CastPrefs

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).let {
            it.hide(WindowInsetsCompat.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val extend = intent.getStringExtra("mode") == "extend"
        // follow the phone's rotation (when the phone allows it); a rotation gives the Mac a new display, see onConfigurationChanged
        extendMode = extend
        if (extend) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER

        val prefs = CastPrefs(this)
        castPrefs = prefs
        if (extend) {
            val b0 = windowManager.currentWindowMetrics.bounds
            extW = min(3840, b0.width()); extH = min(3840, b0.height())
        }

        if (!CastManager.inProgress) {
            val b = windowManager.currentWindowMetrics.bounds
            if (extend) {
                CastManager.requestExtend(true, min(3840, b.width()), min(3840, b.height()), prefs.options())
            } else {
                val long = max(b.width(), b.height()); val short = min(b.width(), b.height())
                CastManager.request(true, long.coerceIn(1280, 3840), short.coerceIn(720, 2160), prefs.options())
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                CastManager.ended.collect { why ->
                    Toast.makeText(this@CastViewerActivity, endMessage(why), Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }

        setContent {
            val viewModel: AirSyncViewModel = androidx.lifecycle.viewmodel.compose.viewModel {
                AirSyncViewModel.create(this@CastViewerActivity)
            }
            val uiState by viewModel.uiState.collectAsState()

            AirSyncTheme(pitchBlackTheme = uiState.isPitchBlackThemeEnabled) {
                CastViewerScreen(extend = extend, prefs = prefs, onClose = { finish() })
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!extendMode || !CastManager.inProgress) return
        val b = windowManager.currentWindowMetrics.bounds
        val w = min(3840, b.width()); val h = min(3840, b.height())
        if (w == extW && h == extH) return          // e.g. landscape to the other landscape: same shape, nothing to do
        extW = w; extH = h
        CastManager.restartExtend(true, w, h, castPrefs.options())
    }

    override fun onDestroy() {
        if (isFinishing) CastManager.stop("phone")
        super.onDestroy()
    }

    private fun endMessage(why: String) = when (why) {
        "denied" -> "The Mac said no."
        "permission" -> "The Mac needs Screen Recording permission for AirSync."
        "busy" -> "A cast is already running."
        "bad-size" -> "The Mac could not make a display this size."
        "backend" -> "This macOS would not create an extra display (Apple changed something). Screen mirror still works."
        "timeout" -> "The extra display did not appear in time."
        "display-gone" -> "macOS removed the extra display."
        "no-display" -> "That display is not available any more."
        "mac" -> "Stopped on the Mac."
        "disconnected" -> "Connection lost."
        "phone" -> "Casting stopped."
        else -> "Casting ended ($why)."
    }
}
