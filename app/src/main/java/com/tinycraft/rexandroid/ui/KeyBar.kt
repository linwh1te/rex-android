package com.tinycraft.rexandroid.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tinycraft.rexandroid.keys.Mods

private data class BarKey(val label: String, val spec: String? = null, val sticky: Int = 0, val text: String? = null, val repeat: Boolean = false)

private val KEYS = listOf(
    BarKey("esc", "escape"),
    BarKey("tab", "tab"),
    BarKey("ctrl", sticky = Mods.CTRL),
    BarKey("alt", sticky = Mods.ALT),
    BarKey("⌘", sticky = Mods.SUPER),
    BarKey("←", "left", repeat = true),
    BarKey("↓", "down", repeat = true),
    BarKey("↑", "up", repeat = true),
    BarKey("→", "right", repeat = true),
    BarKey("home", "home"),
    BarKey("end", "end"),
    BarKey("pgup", "pageup"),
    BarKey("pgdn", "pagedown"),
    BarKey("|", text = "|"),
    BarKey("~", text = "~"),
    BarKey("/", text = "/"),
    BarKey("-", text = "-"),
    BarKey("`", text = "`"),
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun KeyBar(c: AppController) {
    val settings by c.settings.collectAsState()
    val ime = WindowInsets.isImeVisible
    LaunchedEffect(ime) { c.softKeyboardVisible.value = ime }
    val show = when (settings.keyBar) { "always" -> true; "never" -> false; else -> ime }
    if (!show) return
    val colors = Rex.colors
    val sticky by c.stickyMods.collectAsState()
    val haptic = LocalHapticFeedback.current
    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.border))
    Row(
        Modifier.fillMaxWidth().background(colors.sidebar).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (k in KEYS) {
            val on = k.sticky != 0 && sticky and k.sticky != 0
            Box(
                Modifier.padding(horizontal = 3.dp).height(34.dp).widthIn(min = 42.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (on) colors.accent else colors.raised)
                    .border(1.dp, colors.border, RoundedCornerShape(7.dp))
                    .combinedClickable(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            when {
                                k.sticky != 0 -> c.toggleSticky(k.sticky)
                                k.spec != null -> c.sendKeySpec(k.spec)
                                k.text != null -> c.focusedRef()?.let { c.handleText(it, k.text) }
                            }
                        },
                    )
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    k.label, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    color = if (on) colors.onAccent else colors.text,
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier.height(34.dp).clip(RoundedCornerShape(7.dp)).background(Color.Transparent)
                .combinedClickable(onClick = { c.pasteInto() }).padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) { Text("Paste", fontSize = 13.sp, color = colors.accent) }
    }
}
