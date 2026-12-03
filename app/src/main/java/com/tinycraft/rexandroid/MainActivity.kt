package com.tinycraft.rexandroid

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinycraft.rexandroid.ui.AppController
import com.tinycraft.rexandroid.ui.Overlay
import com.tinycraft.rexandroid.ui.RexApp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val controller: AppController by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        controller.systemDark.value = isDark(resources.configuration)
        setContent { RexApp(controller) }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.theme.collect { t ->
                    // System bar icons and the window behind them follow the theme.
                    val bars = WindowCompat.getInsetsController(window, window.decorView)
                    bars.isAppearanceLightStatusBars = !t.dark
                    bars.isAppearanceLightNavigationBars = !t.dark
                    window.setBackgroundDrawable(ColorDrawable(t.ui.canvas))
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.settings.collect { s ->
                    if (s.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onStart() {
        super.onStart()
        controller.appVisible.value = true
    }

    override fun onStop() {
        controller.appVisible.value = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Coming back from the background: don't wait out a reconnect backoff.
        controller.reconnectAll()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controller.systemDark.value = isDark(newConfig)
    }

    private fun isDark(c: Configuration) = (c.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Escape closes overlays before anything else sees it.
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.action == KeyEvent.ACTION_DOWN && controller.overlay.value != Overlay.NONE) {
            controller.overlay.value = Overlay.NONE
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
