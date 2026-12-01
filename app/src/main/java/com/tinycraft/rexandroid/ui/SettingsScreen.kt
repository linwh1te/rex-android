package com.tinycraft.rexandroid.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.automirrored.outlined.ViewQuilt
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.tinycraft.rexandroid.BuildConfigInfo
import com.tinycraft.rexandroid.protocol.ConnState
import com.tinycraft.rexandroid.ui.theme.TerminalTheme
import com.tinycraft.rexandroid.ui.theme.ThemeRepository
import kotlin.math.roundToInt

private enum class Section(val title: String, val icon: ImageVector) {
    GENERAL("General", Icons.Outlined.Tune),
    INTERFACE("Interface", Icons.AutoMirrored.Outlined.ViewQuilt),
    THEMES("Themes", Icons.Outlined.Palette),
    TERMINAL("Terminal", Icons.Outlined.Terminal),
    KEYBOARD("Keyboard", Icons.Outlined.Keyboard),
    HOSTS("Remote Hosts", Icons.Outlined.Dns),
    ABOUT("About", Icons.Outlined.Info),
}

@Composable
fun SettingsScreen(c: AppController) {
    val open by c.settingsOpen.collectAsState()
    if (!open) return
    val colors = Rex.colors
    var section by remember { mutableStateOf(Section.GENERAL) }
    Dialog(onDismissRequest = { c.settingsOpen.value = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 36.dp), contentAlignment = Alignment.Center) {
            Row(
                Modifier.widthIn(max = 980.dp).fillMaxSize().clip(RoundedCornerShape(16.dp)).background(colors.canvas)
                    .border(1.dp, colors.border, RoundedCornerShape(16.dp)),
            ) {
                Column(Modifier.width(220.dp).fillMaxHeight().background(colors.sidebar).padding(10.dp)) {
                    Text("Settings", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = colors.text, modifier = Modifier.padding(10.dp))
                    for (s in Section.entries) {
                        val sel = s == section
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (sel) colors.selected else Color.Transparent)
                                .clickable { section = s }.padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(s.icon, null, tint = if (sel) colors.accent else colors.textSecondary, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(s.title, fontSize = 13.5.sp, color = if (sel) colors.text else colors.textSecondary)
                        }
                    }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(colors.border))
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 10.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(section.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = colors.text, modifier = Modifier.weight(1f))
                        ToolButton(Icons.Outlined.Close, "Close") { c.settingsOpen.value = false }
                    }
                    val scrollState = rememberScrollState()
                    var viewport by remember { mutableStateOf(Rect.Zero) }
                    Column(
                        Modifier.fillMaxSize().onGloballyPositioned { viewport = it.boundsInWindow() }
                            .verticalScroll(scrollState).padding(horizontal = 24.dp, vertical = 12.dp),
                    ) {
                        when (section) {
                            Section.GENERAL -> GeneralSection(c)
                            Section.INTERFACE -> InterfaceSection(c)
                            Section.THEMES -> ThemesSection(c)
                            Section.TERMINAL -> TerminalSection(c)
                            Section.KEYBOARD -> KeyboardSection(c)
                            Section.HOSTS -> HostsSection(c, scrollState, viewport)
                            Section.ABOUT -> AboutSection(c)
                        }
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- building blocks

@Composable
private fun Group(title: String? = null, footer: String? = null, content: @Composable () -> Unit) {
    val colors = Rex.colors
    if (title != null) Text(title.uppercase(), style = SectionLabel, color = colors.textTertiary, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.raised).border(1.dp, colors.border, RoundedCornerShape(12.dp))) {
        content()
    }
    if (footer != null) Text(footer, fontSize = 11.5.sp, color = colors.textTertiary, modifier = Modifier.padding(start = 4.dp, top = 6.dp, end = 4.dp))
}

@Composable
private fun SettingRow(title: String, subtitle: String? = null, onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    val colors = Rex.colors
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = colors.text)
            if (subtitle != null) Text(subtitle, fontSize = 12.sp, color = colors.textSecondary)
        }
        trailing()
    }
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().padding(start = 14.dp).height(1.dp).background(Rex.colors.border))
}

@Composable
private fun Toggle(title: String, subtitle: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    val colors = Rex.colors
    SettingRow(title, subtitle, onClick = { onChange(!value) }) {
        Switch(
            value, onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = colors.accent, checkedThumbColor = colors.onAccent, uncheckedTrackColor = colors.control, uncheckedBorderColor = colors.borderStrong),
        )
    }
}

@Composable
private fun <T> Choice(title: String, subtitle: String?, options: List<Pair<T, String>>, value: T, onChange: (T) -> Unit) {
    val colors = Rex.colors
    SettingRow(title, subtitle) {
        Row(Modifier.clip(RoundedCornerShape(8.dp)).background(colors.control).padding(2.dp)) {
            for ((v, label) in options) {
                val sel = v == value
                Text(
                    label, fontSize = 12.5.sp, color = if (sel) colors.text else colors.textSecondary,
                    fontWeight = if (sel) FontWeight.Medium else FontWeight.Normal,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (sel) colors.raised else Color.Transparent)
                        .clickable { onChange(v) }.padding(horizontal = 11.dp, vertical = 5.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------- sections

@Composable
private fun GeneralSection(c: AppController) {
    val s by c.settings.collectAsState()
    var label by remember { mutableStateOf(TextFieldValue(s.clientLabel)) }
    Group("Client Info", "How this device appears to Rex servers and in rex client ls. Takes effect when it next connects.") {
        Column(Modifier.padding(14.dp)) {
            Text("Label", fontSize = 12.sp, color = Rex.colors.textSecondary, modifier = Modifier.padding(bottom = 4.dp))
            RexField(label, { label = it; c.store.update { st -> st.copy(clientLabel = it.text.take(64)) } }, "android")
        }
        Divider()
        Toggle("Remote Control", "Let Rex and other clients perform actions in this app, such as with rex do.", s.remoteControl) { v -> c.store.update { it.copy(remoteControl = v) } }
    }
    Group("Sizing") {
        Toggle(
            "Take Control Automatically",
            "When you open or type in a tab, its terminals follow this screen's size and colors.",
            s.takeControl,
        ) { v -> c.store.update { it.copy(takeControl = v) } }
    }
    Group("Notifications") {
        Toggle("Program Notifications", "Show notifications programs send with OSC 9 or OSC 777.", s.notifications) { v -> c.store.update { it.copy(notifications = v) } }
        Divider()
        Toggle("Vibrate on Bell", null, s.vibrateOnBell) { v -> c.store.update { it.copy(vibrateOnBell = v) } }
        Divider()
        Toggle("Keep Screen On", "While Rex is in the foreground.", s.keepScreenOn) { v -> c.store.update { it.copy(keepScreenOn = v) } }
    }
}

@Composable
private fun InterfaceSection(c: AppController) {
    val s by c.settings.collectAsState()
    Group("Appearance") {
        Choice("Color Scheme", null, listOf("auto" to "Auto", "light" to "Light", "dark" to "Dark"), s.colorScheme) { v -> c.store.update { it.copy(colorScheme = v) } }
        Divider()
        Toggle("Tint with Theme", "Match the interface to the terminal colors, or use neutral colors.", s.tintWithTheme) { v -> c.store.update { it.copy(tintWithTheme = v) } }
    }
    Group("Panes") {
        Toggle("Highlight Active Pane", "Outline the focused pane when a tab has several.", s.highlightActivePane) { v -> c.store.update { it.copy(highlightActivePane = v) } }
        Divider()
        Toggle("Show Sidebar", null, s.showSidebar) { v -> c.store.update { it.copy(showSidebar = v) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThemesSection(c: AppController) {
    val s by c.settings.collectAsState()
    val ctx = LocalContext.current
    val all = remember { ThemeRepository.all(ctx) }
    for (dark in listOf(false, true)) {
        val current = if (dark) s.darkTheme else s.lightTheme
        Text(
            (if (dark) "Dark Mode" else "Light Mode").uppercase(), style = SectionLabel, color = Rex.colors.textTertiary,
            modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 8.dp),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (t in all.filter { it.dark == dark }) {
                ThemeSwatch(t, t.id == current) {
                    c.store.update { if (dark) it.copy(darkTheme = t.id) else it.copy(lightTheme = t.id) }
                }
            }
        }
    }
}

@Composable
private fun ThemeSwatch(t: TerminalTheme, selected: Boolean, onClick: () -> Unit) {
    val colors = Rex.colors
    Column(
        Modifier.width(132.dp).clip(RoundedCornerShape(10.dp))
            .border(if (selected) 2.dp else 1.dp, if (selected) colors.accent else colors.border, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Canvas(Modifier.fillMaxWidth().height(64.dp)) {
            drawRect(Color(t.background))
            val w = size.width
            val lineH = size.height / 5
            // A few lines of "text" in the theme's colors.
            val palette = listOf(t.palette[2], t.palette[4], t.palette[1], t.palette[3], t.palette[5], t.foreground)
            for (i in 0 until 4) {
                val y = lineH * (i + 0.7f)
                var x = 8f
                for (j in 0 until 3) {
                    val len = w * (0.12f + ((i * 3 + j) % 4) * 0.06f)
                    drawRect(Color(palette[(i + j) % palette.size]), Offset(x, y), Size(len, lineH * 0.42f))
                    x += len + 6f
                    if (x > w - 10) break
                }
            }
            drawRect(Color(t.cursor), Offset(8f, lineH * 4.2f), Size(7f, lineH * 0.6f))
        }
        Text(
            t.name, fontSize = 11.5.sp, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().background(colors.raised).padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun TerminalSection(c: AppController) {
    val s by c.settings.collectAsState()
    val colors = Rex.colors
    Group("Typography") {
        Choice("Terminal Font", null, listOf("recmono" to "RecMonoSmCasual", "jetbrains" to "JetBrains Mono", "system" to "System"), s.fontFamily) { v -> c.store.update { it.copy(fontFamily = v) } }
        Divider()
        SettingRow("Font Size", "${s.fontSize.roundToInt()} pt") {
            Slider(
                s.fontSize, { v -> c.store.update { it.copy(fontSize = v.roundToInt().toFloat()) } }, valueRange = 8f..32f,
                modifier = Modifier.width(240.dp),
                colors = SliderDefaults.colors(thumbColor = colors.accent, activeTrackColor = colors.accent, inactiveTrackColor = colors.control),
            )
        }
    }
    Group("Cursor") {
        Choice(
            "Cursor Style", "Programs may change it unless forced.",
            listOf("default" to "Program", "block" to "Block", "bar" to "Bar", "underline" to "Underline"), s.cursorStyle,
        ) { v -> c.store.update { it.copy(cursorStyle = v) } }
        Divider()
        Toggle("Force Style", "Keep your cursor style when programs ask for another.", s.forceCursorStyle) { v -> c.store.update { it.copy(forceCursorStyle = v) } }
        Divider()
        Toggle("Blink", null, s.cursorBlink) { v -> c.store.update { it.copy(cursorBlink = v) } }
    }
    Group("History") {
        Choice("Scrollback on This Device", "Lines kept per terminal. The server keeps its own history.", listOf(2000 to "2k", 10_000 to "10k", 50_000 to "50k"), s.scrollbackLines) { v ->
            c.store.update { it.copy(scrollbackLines = v) }
        }
    }
    Group("Titles") {
        Toggle("Prefer Generated Titles", "Show the running program and its directory instead of shell titles.", s.preferGeneratedTitles) { v ->
            c.store.update { it.copy(preferGeneratedTitles = v) }
        }
    }
}

@Composable
private fun KeyboardSection(c: AppController) {
    val s by c.settings.collectAsState()
    val colors = Rex.colors
    Group("Hardware Keyboard", "Rex uses the Mac shortcuts with the Meta (⌘ / Windows / Search) key as Command. Your server's config file can rebind any of them.") {
        Toggle(
            "Ctrl+Shift Shortcuts",
            "Also accept Ctrl+Shift+T, Ctrl+Shift+W, Ctrl+Shift+P and others, for keyboards whose Meta key the system keeps.",
            s.ctrlShiftShortcuts,
        ) { v -> c.store.update { it.copy(ctrlShiftShortcuts = v) }; c.refreshKeymaps() }
    }
    Group("On-Screen Keyboard") {
        Toggle("Open Keyboard on Tap", "Show the keyboard when you tap a terminal.", s.openKeyboardOnTap) { v -> c.store.update { it.copy(openKeyboardOnTap = v) } }
        Divider()
        Choice("Key Bar", "Esc, Tab, Ctrl, Alt and arrows above the keyboard.", listOf("auto" to "With Keyboard", "always" to "Always", "never" to "Never"), s.keyBar) { v ->
            c.store.update { it.copy(keyBar = v) }
        }
    }
    val h = c.host()
    if (h != null) {
        val bindings by h.bindings.collectAsState()
        Group("Shortcuts from ${h.config.label}") {
            Column(Modifier.padding(14.dp)) {
                for (b in bindings.take(80)) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text(b.rawKeys.joinToString(" ") { AppController.prettyKey(it) }, fontSize = 12.5.sp, color = colors.text, modifier = Modifier.width(170.dp))
                        Text(b.action + (b.args?.let { " $it" } ?: ""), fontSize = 12.sp, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (bindings.size > 80) Text("…and ${bindings.size - 80} more", fontSize = 12.sp, color = colors.textTertiary)
            }
        }
    }
}

@Composable
private fun HostsSection(c: AppController, scrollState: ScrollState, viewport: Rect) {
    val configs by c.hostConfigs.collectAsState()
    val hosts by c.hosts.collectAsState()
    val colors = Rex.colors
    val reorder = remember { HostReorderState() }
    HostReorderAutoScroll(reorder, scrollState, viewport, c.store)

    Group("Hosts", "Each host is a Rex server this device connects to. Drag the handles to change their sidebar order.") {
        if (configs.isEmpty()) SettingRow("No hosts yet", "Add one to get started.")
        configs.forEachIndexed { i, cfg ->
            key(cfg.id) {
                DisposableEffect(cfg.id) { onDispose { reorder.bounds.remove(cfg.id) } }
                val st = hosts[cfg.id]?.state?.collectAsState()?.value
                val subtitle = cfg.address + "  ·  " + when (st) {
                    is ConnState.Connected -> "connected"
                    is ConnState.Connecting -> st.lastError ?: "connecting"
                    is ConnState.Failed -> st.error
                    else -> if (cfg.enabled) "offline" else "disabled"
                }
                val dragging = reorder.draggedId == cfg.id
                Box(
                    Modifier.fillMaxWidth().zIndex(if (dragging) 1f else 0f).onGloballyPositioned {
                        reorder.bounds[cfg.id] = HostRowBounds(it.positionInWindow().y, it.size.height.toFloat())
                    },
                ) {
                    Column(
                        Modifier.graphicsLayer { translationY = reorder.translation(cfg.id) }
                            .background(if (dragging) colors.selected else colors.raised),
                    ) {
                        if (i > 0) Divider()
                        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Row(
                                Modifier.weight(1f).clickable { c.dialog.value = Dialog.EditHost(cfg) }.padding(vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(cfg.label, fontSize = 14.sp, color = colors.text)
                                    Text(subtitle, fontSize = 12.sp, color = colors.textSecondary)
                                }
                                Text("Edit", fontSize = 13.sp, color = colors.accent, modifier = Modifier.padding(start = 8.dp))
                            }
                            if (configs.size > 1) {
                                var handlePosition by remember { mutableStateOf(Offset.Zero) }
                                Box(
                                    Modifier.size(48.dp).onGloballyPositioned { handlePosition = it.positionInWindow() }
                                        .semantics {
                                            contentDescription = "Reorder ${cfg.label}"
                                            customActions = buildList {
                                                if (i > 0) add(CustomAccessibilityAction("Move up") {
                                                    val list = c.store.hosts.value
                                                    val index = list.indexOfFirst { it.id == cfg.id }
                                                    index > 0 && c.store.moveHost(cfg.id, list[index - 1].id)
                                                })
                                                if (i < configs.lastIndex) add(CustomAccessibilityAction("Move down") {
                                                    val list = c.store.hosts.value
                                                    val index = list.indexOfFirst { it.id == cfg.id }
                                                    index >= 0 && index < list.lastIndex && c.store.moveHost(cfg.id, list[index + 1].id)
                                                })
                                            }
                                        }
                                        .pointerInput(reorder, cfg.id) {
                                            detectDragGestures(
                                                onDragStart = { reorder.start(cfg.id, handlePosition.y + it.y) },
                                                onDragEnd = { reorder.finish() },
                                                onDragCancel = { reorder.end() },
                                            ) { change, amount ->
                                                change.consume()
                                                reorder.dragBy(amount.y)
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Outlined.DragIndicator, null, tint = colors.textTertiary, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        Divider()
        SettingRow("Add Remote Host…", onClick = { c.dialog.value = Dialog.EditHost(null) }) {}
    }
}

@Composable
private fun AboutSection(c: AppController) {
    val colors = Rex.colors
    val h = c.host()
    Group {
        SettingRow("Rex Android", "Version ${BuildConfigInfo.VERSION}")
        Divider()
        SettingRow("Server", h?.let { "${it.config.label}: Rex ${it.serverVersion ?: "?"}" } ?: "Not connected")
        Divider()
        SettingRow("Protocol", "rex.control.v1 (API revision 24), rex.data.terminal.v1")
    }
    Group("Acknowledgements") {
        Column(Modifier.padding(14.dp)) {
            Text(
                "An independent client for the Rex protocol. Terminal snapshots use Ghostty's snapshot format (MIT). " +
                    "Includes JetBrains Mono (SIL Open Font License 1.1) and Symbols Nerd Font (MIT).",
                fontSize = 12.5.sp, color = colors.textSecondary,
            )
        }
    }
}
