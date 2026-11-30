package com.tinycraft.rexandroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp

@Composable
fun RexApp(c: AppController) {
    val theme by c.theme.collectAsState()
    val settings by c.settings.collectAsState()
    val colors = remember(theme, settings.tintWithTheme) { rexColors(theme, settings.tintWithTheme) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { c.toasts.collect { snackbar.showSnackbar(it) } }
    val wide = LocalConfiguration.current.screenWidthDp >= 720
    val overlay by c.overlay.collectAsState()
    BackHandler(enabled = overlay != Overlay.NONE) { c.overlay.value = Overlay.NONE }

    RexTheme(colors) {
        Box(Modifier.fillMaxSize().background(colors.canvas).safeDrawingPadding()) {
            Row(Modifier.fillMaxSize()) {
                AnimatedVisibility(settings.showSidebar, enter = expandHorizontally(), exit = shrinkHorizontally()) {
                    Row {
                        Sidebar(c, Modifier.width(if (wide) 272.dp else 236.dp))
                        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.border))
                    }
                }
                Workspace(c, Modifier.weight(1f).fillMaxHeight())
            }
            PaletteOverlay(c)
            DialogHost(c)
            SettingsScreen(c)
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)) { data ->
                Snackbar(containerColor = colors.raised, contentColor = colors.text) { Text(data.visuals.message) }
            }
        }
    }
}
