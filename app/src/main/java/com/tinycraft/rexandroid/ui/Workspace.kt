package com.tinycraft.rexandroid.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardCommandKey
import androidx.compose.material.icons.outlined.Minimize
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.outlined.ViewColumn
import androidx.compose.material.icons.automirrored.outlined.ViewSidebar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.tinycraft.rexandroid.model.BlockInfo
import com.tinycraft.rexandroid.model.Frac
import com.tinycraft.rexandroid.model.Layer
import com.tinycraft.rexandroid.model.LayoutNode
import com.tinycraft.rexandroid.model.RexHost
import com.tinycraft.rexandroid.model.SessionView
import com.tinycraft.rexandroid.model.WindowView
import com.tinycraft.rexandroid.protocol.ConnState
import com.tinycraft.rexandroid.terminal.CursorShape
import com.tinycraft.rexandroid.ui.terminal.TerminalView
import kotlin.math.roundToInt

@Composable
fun Workspace(c: AppController, modifier: Modifier = Modifier) {
    val hosts by c.hosts.collectAsState()
    val hostId by c.currentHostId.collectAsState()
    val sessionId by c.currentSessionId.collectAsState()
    val host = hostId?.let { hosts[it] }
    val views by (host?.views ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyMap<String, SessionView>()) }).collectAsState()
    val view = sessionId?.let { views[it] }
    val colors = Rex.colors

    Column(modifier.background(colors.canvas)) {
        Toolbar(c, host, view)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val w = view?.activeWindow
            when {
                host == null -> WelcomeState(c)
                view == null -> ConnectingState(c, host)
                w == null -> NoWindowState(c)
                else -> key(view.sessionId, w.id) { WindowArea(c, host, view.sessionId, w) }
            }
        }
        KeyBar(c)
    }
}

// ---------------------------------------------------------------- toolbar

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Toolbar(c: AppController, host: RexHost?, view: SessionView?) {
    val colors = Rex.colors
    val settings by c.settings.collectAsState()
    val pending by c.pendingKeys.collectAsState()
    val metaFlow = host?.meta ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyMap()) }
    val meta by metaFlow.collectAsState()
    Row(
        Modifier.fillMaxWidth().height(44.dp).background(colors.canvas).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolButton(Icons.AutoMirrored.Outlined.ViewSidebar, "Toggle Sidebar") { c.perform("client.sidebar.toggle", null) }
        if (view != null) {
            Text(
                view.label.ifEmpty { "session" }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.text,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp).clip(RoundedCornerShape(6.dp))
                    .clickable { c.overlay.value = Overlay.SESSIONS }.padding(horizontal = 8.dp, vertical = 6.dp),
            )
            Box(Modifier.width(1.dp).height(18.dp).background(colors.border))
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                view.windows.forEachIndexed { i, w ->
                    TabChip(c, view, w, i, tabTitle(w, meta, settings.preferGeneratedTitles), meta)
                }
                ToolButton(Icons.Outlined.Add, "New Tab") { c.newTab() }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (pending.isNotEmpty()) {
            Text(
                pending, fontSize = 12.sp, color = colors.accent,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(colors.accentDimSubtle).padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        if (view != null) {
            ToolButton(Icons.Outlined.ViewColumn, "Split Right") { c.split("right") }
            ToolButton(Icons.Outlined.ViewAgenda, "Split Down") { c.split("down") }
        }
        ToolButton(Icons.Outlined.Keyboard, "Keyboard") {
            val v = c.focusedView()
            if (c.softKeyboardVisible.value) v?.hideKeyboard() else v?.showKeyboard()
        }
        ToolButton(Icons.Outlined.KeyboardCommandKey, "Command Palette") { c.overlay.value = Overlay.PALETTE }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.border))
}

@Composable
fun ToolButton(icon: ImageVector, label: String, tint: Color = Rex.colors.textSecondary, size: Dp = 18.dp, onClick: () -> Unit) {
    Box(
        Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(size))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabChip(c: AppController, view: SessionView, w: WindowView, index: Int, title: String, meta: Map<String, com.tinycraft.rexandroid.model.BlockMeta>) {
    val colors = Rex.colors
    val active = view.activeWindowId == w.id
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.padding(horizontal = 2.dp).height(30.dp).widthIn(min = 90.dp, max = 220.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (active) colors.raised else Color.Transparent)
                .then(if (active) Modifier.border(1.dp, colors.border, RoundedCornerShape(8.dp)) else Modifier)
                .combinedClickable(onClick = { c.selectWindow(w.id) }, onLongClick = { menu = true })
                .padding(start = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val metas = w.allBlocks.mapNotNull { meta[it.id] }
            val st = listOf(
                com.tinycraft.rexandroid.model.ActivityState.BLOCKED, com.tinycraft.rexandroid.model.ActivityState.ERROR,
                com.tinycraft.rexandroid.model.ActivityState.WORKING, com.tinycraft.rexandroid.model.ActivityState.DONE,
            ).firstOrNull { s -> metas.any { it.activity == s } }
            if (st != null || metas.any { it.bell }) ActivityIcon(st ?: com.tinycraft.rexandroid.model.ActivityState.NONE, metas.any { it.bell })
            Text(
                title, fontSize = 12.5.sp, color = if (active) colors.text else colors.textSecondary,
                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(2.dp))
            if (index < 9) Text("${index + 1}", fontSize = 10.sp, color = colors.textTertiary, modifier = Modifier.padding(horizontal = 3.dp))
            Box(
                Modifier.size(20.dp).clip(CircleShape).clickable { c.closeTab(w.id) },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.Close, "Close Tab", tint = colors.textTertiary, modifier = Modifier.size(13.dp)) }
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Rename Tab…") }, { menu = false; c.renameTab(w.id) })
            DropdownMenuItem({ Text("Move Left") }, { menu = false; c.selectWindow(w.id); c.moveTab(false) })
            DropdownMenuItem({ Text("Move Right") }, { menu = false; c.selectWindow(w.id); c.moveTab(true) })
            DropdownMenuItem({ Text("Close Tab", color = colors.danger) }, { menu = false; c.closeTab(w.id) })
        }
    }
}

// ---------------------------------------------------------------- window and panes

@Composable
private fun WindowArea(c: AppController, host: RexHost, sessionId: String, w: WindowView) {
    val colors = Rex.colors
    val theme by c.theme.collectAsState()
    val connState by host.state.collectAsState()
    val terminalIds = w.allBlocks.filter { it.isTerminal }.map { it.id }
    // Claim blocks nobody owns so they take this screen's size; others' blocks stay theirs.
    LaunchedEffect(w.id, terminalIds, connState is ConnState.Connected) {
        if (connState is ConnState.Connected) {
            host.requestBlocks(sessionId, terminalIds)
            val me = host.clientId
            val mine = terminalIds.filter { host.owner(sessionId, it) == null || host.owner(sessionId, it) == me }
            if (mine.isNotEmpty()) host.applyTheme(sessionId, mine, theme)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(theme.background))) {
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val tiled = w.tiled
        val multi = w.allBlocks.size > 1
        val focused = w.focusedBlockId ?: w.allBlocks.firstOrNull()?.id

        if (w.tiledZoomedBlockId != null) {
            w.block(w.tiledZoomedBlockId)?.let { b ->
                PaneAt(c, host, sessionId, b, Frac.FULL, wPx, hPx, focused == b.id, multi = false, zoomed = true)
            }
        } else if (tiled?.layout != null) {
            val leaves = ArrayList<Pair<String, Frac>>()
            fun walk(n: LayoutNode) {
                n.blockId?.let { leaves.add(it to n.rect) }
                n.split?.let { walk(it.before); walk(it.after) }
            }
            walk(tiled.layout)
            for ((id, rect) in leaves) {
                val b = tiled.blocks.firstOrNull { it.id == id } ?: continue
                key(id) { PaneAt(c, host, sessionId, b, rect, wPx, hPx, focused == id && multi, multi, zoomed = false) }
            }
            // Split borders, which can be dragged to resize.
            for (s in tiled.layout.splits()) key(s.id) { SplitHandle(c, host, sessionId, s, wPx, hPx) }
        }

        // Floating layers, back to front.
        for (layer in w.layers.filter { it.floating && !it.minimized }) {
            key(layer.id) { FloatingLayer(c, host, sessionId, layer, wPx, hPx, focused) }
        }
        // A zoomed floating block covers everything.
        if (w.zoomedBlockId != null && w.zoomedBlockId != w.tiledZoomedBlockId) {
            w.block(w.zoomedBlockId)?.let { b -> PaneAt(c, host, sessionId, b, Frac.FULL, wPx, hPx, true, multi = false, zoomed = true) }
        }
        // Minimized floating layers.
        val minimized = w.layers.filter { it.floating && it.minimized }
        if (minimized.isNotEmpty()) {
            Row(Modifier.align(Alignment.BottomStart).padding(8.dp)) {
                for (l in minimized) {
                    val title = l.blocks.firstOrNull()?.let { host.meta.value[it.id]?.displayTitle(true) }.orEmpty().ifEmpty { "Floating pane" }
                    Row(
                        Modifier.padding(end = 6.dp).shadow(4.dp, RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp))
                            .background(colors.raised).clickable { host.setLayerState(sessionId, l.id, false) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Terminal, null, tint = colors.textSecondary, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(title, fontSize = 12.sp, color = colors.text, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun PaneAt(
    c: AppController, host: RexHost, sessionId: String, block: BlockInfo, rect: Frac,
    wPx: Float, hPx: Float, highlight: Boolean, multi: Boolean, zoomed: Boolean,
    topInsetPx: Float = 0f,
) {
    val density = LocalDensity.current
    val x = (rect.x * wPx).roundToInt()
    val y = (rect.y * hPx).roundToInt() + topInsetPx.roundToInt()
    val right = ((rect.x + rect.w) * wPx).roundToInt()
    val bottom = ((rect.y + rect.h) * hPx).roundToInt()
    val gap = if (multi && !zoomed) 1 else 0
    with(density) {
        Box(
            Modifier.offset { IntOffset(x, y) }
                .size((right - x - gap).coerceAtLeast(1).toDp(), (bottom - y - gap - topInsetPx.roundToInt()).coerceAtLeast(1).toDp()),
        ) {
            Pane(c, host, sessionId, block, highlight, multi)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Pane(c: AppController, host: RexHost, sessionId: String, block: BlockInfo, highlight: Boolean, multi: Boolean) {
    val colors = Rex.colors
    val settings by c.settings.collectAsState()
    val theme by c.theme.collectAsState()
    val density = LocalDensity.current
    if (!block.isTerminal) {
        Box(Modifier.fillMaxSize().background(colors.pane), contentAlignment = Alignment.Center) {
            Text("${block.creator.substringAfterLast('.')} block", color = colors.textSecondary, fontSize = 12.sp)
        }
        return
    }
    val session = remember(block.id) { host.acquireTerminal(sessionId, block.id) }
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(block.id) {
        var lastReady = session.ready
        var lastEnded = session.ended
        val l: () -> Unit = {
            if (session.ready != lastReady || session.ended != lastEnded) {
                lastReady = session.ready; lastEnded = session.ended
                android.os.Handler(android.os.Looper.getMainLooper()).post { tick++ }
            }
        }
        session.addListener(l)
        onDispose {
            session.removeListener(l)
            host.releaseTerminal(block.id)
        }
    }
    val me = host.clientId
    val owned = block.owner != null && block.owner == me
    val fontPx = with(density) { settings.fontSize.sp.toPx() }
    val ref = PaneRef(host.config.id, sessionId, block.id)
    val focusedNow = c.currentWindow()?.focusedBlockId == block.id

    Box(
        Modifier.fillMaxSize()
            .then(if (highlight && settings.highlightActivePane) Modifier.border(1.5.dp, colors.accent.copy(alpha = 0.55f)) else Modifier),
    ) {
        AndroidView(
            factory = { ctx ->
                TerminalView(ctx).also { v ->
                    v.client = c.viewClient(ref)
                    c.registerView(block.id, v)
                }
            },
            update = { v ->
                v.bind(session)
                v.theme = theme
                v.setFont(settings.fontFamily, fontPx)
                v.owned = owned
                v.cursorBlink = settings.cursorBlink
                v.openKeyboardOnTap = settings.openKeyboardOnTap
                v.cursorOverride = if (settings.forceCursorStyle || (settings.cursorStyle != "default" && session.terminal.cursorIsDefault)) {
                    when (settings.cursorStyle) { "bar" -> CursorShape.BAR; "underline" -> CursorShape.UNDERLINE; "block" -> CursorShape.BLOCK; else -> null }
                } else null
                if (focusedNow && !v.isFocused) v.post { v.requestFocus() }
            },
            onRelease = { v ->
                c.unregisterView(block.id, v)
                v.bind(null)
            },
            modifier = Modifier.fillMaxSize().padding(if (highlight && settings.highlightActivePane) 1.5.dp else 0.dp),
        )
        val ready = tick >= 0 && session.ready
        if (!ready && session.ended == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(22.dp), strokeWidth = 2.dp, color = colors.textTertiary)
        }
        session.ended?.let { why ->
            if (why != "stream ended") Text(
                "Terminal unavailable: $why", color = colors.textSecondary, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(8.dp)).background(colors.raised).padding(10.dp),
            )
        }
        // Another device sizes this terminal: offer to take it over.
        if (!owned && block.owner != null) {
            Row(
                Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(8.dp))
                    .background(colors.raised.copy(alpha = 0.92f)).border(1.dp, colors.border, RoundedCornerShape(8.dp))
                    .clickable { c.takeControlOfWindow(host, sessionId, host.views.value[sessionId]?.windowOfBlock(block.id)) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.OpenInFull, null, tint = colors.accent, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(6.dp))
                Text("Sized by another device — Fit here", fontSize = 11.5.sp, color = colors.text)
            }
        }
        if (multi) PaneMenu(c, block, Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun PaneMenu(c: AppController, block: BlockInfo, modifier: Modifier) {
    val colors = Rex.colors
    var open by remember { mutableStateOf(false) }
    Box(modifier.padding(4.dp)) {
        Box(
            Modifier.size(22.dp).clip(CircleShape).background(colors.raised.copy(alpha = 0.55f)).clickable { c.focusPane(block.id); open = true },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Outlined.MoreVert, "Pane menu", tint = colors.textSecondary, modifier = Modifier.size(14.dp)) }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Split Right") }, { open = false; c.split("right") })
            DropdownMenuItem({ Text("Split Down") }, { open = false; c.split("down") })
            DropdownMenuItem({ Text("Zoom Pane") }, { open = false; c.zoomPane() })
            DropdownMenuItem({ Text("Float Pane") }, { open = false; c.perform("pane.float", null) })
            DropdownMenuItem({ Text("Move to New Tab") }, { open = false; c.moveToNewTab() })
            DropdownMenuItem({ Text("Rename Pane…") }, { open = false; c.renamePane(block.id) })
            DropdownMenuItem({ Text("Reload Terminal") }, { open = false; c.refreshTerminal() })
            DropdownMenuItem({ Text("Close Pane", color = colors.danger) }, { open = false; c.closePane(block.id) })
        }
    }
}

@Composable
private fun SplitHandle(c: AppController, host: RexHost, sessionId: String, s: com.tinycraft.rexandroid.model.SplitNode, wPx: Float, hPx: Float) {
    val colors = Rex.colors
    val density = LocalDensity.current
    val node = Frac(
        minOf(s.before.rect.x, s.after.rect.x), minOf(s.before.rect.y, s.after.rect.y),
        if (s.horizontal) s.before.rect.w + s.after.rect.w else s.before.rect.w,
        if (s.horizontal) s.before.rect.h else s.before.rect.h + s.after.rect.h,
    )
    var drag by remember(s.id, s.ratio) { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val touch = with(density) { 12.dp.toPx() }
    val linePos = if (s.horizontal) (s.before.rect.x + s.before.rect.w) * wPx else (s.before.rect.y + s.before.rect.h) * hPx
    val pos = linePos + drag
    with(density) {
        val mod = if (s.horizontal) {
            Modifier.offset { IntOffset((pos - touch / 2).roundToInt(), (node.y * hPx).roundToInt()) }
                .size(touch.toDp(), (node.h * hPx).toFloat().toDp())
        } else {
            Modifier.offset { IntOffset((node.x * wPx).roundToInt(), (pos - touch / 2).roundToInt()) }
                .size((node.w * wPx).toFloat().toDp(), touch.toDp())
        }
        Box(
            mod.pointerInput(s.id) {
                detectDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = {
                        dragging = false
                        val total = if (s.horizontal) node.w * wPx else node.h * hPx
                        val start = if (s.horizontal) node.x * wPx else node.y * hPx
                        val ratio = ((linePos + drag - start) / total).toDouble()
                        host.resizePane(sessionId, s.horizontal, s.before.blocks().first(), s.after.blocks().first(), ratio)
                    },
                    onDragCancel = { dragging = false; drag = 0f },
                ) { change, amount ->
                    change.consume()
                    drag += if (s.horizontal) amount.x else amount.y
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            if (dragging) {
                Box(
                    if (s.horizontal) Modifier.width(2.dp).fillMaxSize() else Modifier.height(2.dp).fillMaxSize(),
                ) { Box(Modifier.fillMaxSize().background(colors.accent)) }
            }
        }
    }
}

@Composable
private fun FloatingLayer(c: AppController, host: RexHost, sessionId: String, layer: Layer, wPx: Float, hPx: Float, focused: String?) {
    val colors = Rex.colors
    val density = LocalDensity.current
    val headerPx = with(density) { 26.dp.toPx() }
    var dx by remember(layer.id, layer.bounds) { mutableFloatStateOf(0f) }
    var dy by remember(layer.id, layer.bounds) { mutableFloatStateOf(0f) }
    val b = layer.bounds
    val x = b.x * wPx + dx
    val y = b.y * hPx + dy
    with(density) {
        Box(
            Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .size((b.w * wPx).toFloat().toDp(), (b.h * hPx).toFloat().toDp())
                .shadow(14.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(colors.raised)
                .border(1.dp, colors.border, RoundedCornerShape(10.dp)),
        ) {
            val title = layer.blocks.firstOrNull()?.let { host.meta.value[it.id]?.displayTitle(true) }.orEmpty().ifEmpty { "Floating pane" }
            Row(
                Modifier.fillMaxWidth().height(26.dp).pointerInput(layer.id) {
                    detectDragGestures(
                        onDragEnd = {
                            val nx = ((b.x * wPx + dx) / wPx).coerceIn(0.0, 1.0 - b.w)
                            val ny = ((b.y * hPx + dy) / hPx).coerceIn(0.0, 1.0 - b.h)
                            host.resizeLayer(sessionId, layer.id, Frac(nx, ny, b.w, b.h))
                        },
                    ) { change, amount -> change.consume(); dx += amount.x; dy += amount.y }
                }.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, fontSize = 12.sp, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Box(Modifier.size(20.dp).clip(CircleShape).clickable { host.setLayerState(sessionId, layer.id, true) }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Minimize, "Minimize", tint = colors.textTertiary, modifier = Modifier.size(13.dp))
                }
                Box(Modifier.size(20.dp).clip(CircleShape).clickable { layer.blocks.forEach { c.closePane(it.id) } }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Close, "Close", tint = colors.textTertiary, modifier = Modifier.size(13.dp))
                }
            }
            // The layer's layout uses window fractions; place blocks relative to the layer.
            val lw = b.w * wPx
            val lh = b.h * hPx - headerPx
            val leaves = ArrayList<Pair<String, Frac>>()
            fun walk(n: LayoutNode) {
                n.blockId?.let { leaves.add(it to n.rect) }
                n.split?.let { walk(it.before); walk(it.after) }
            }
            layer.layout?.let { walk(it) }
            for ((id, r) in leaves) {
                val blk = layer.blocks.firstOrNull { it.id == id } ?: continue
                val rel = Frac((r.x - b.x) / b.w, (r.y - b.y) / b.h, r.w / b.w, r.h / b.h)
                key(id) { PaneAt(c, host, sessionId, blk, rel, lw.toFloat(), lh.toFloat(), focused == id, leaves.size > 1, false, topInsetPx = headerPx) }
            }
        }
    }
}

// ---------------------------------------------------------------- empty states

@Composable
private fun CenterCard(content: @Composable () -> Unit) {
    val colors = Rex.colors
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 460.dp).clip(RoundedCornerShape(14.dp)).background(colors.raised)
                .border(1.dp, colors.border, RoundedCornerShape(14.dp)).padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    }
}

@Composable
private fun PrimaryButton(text: String, onClick: () -> Unit) {
    val colors = Rex.colors
    Text(
        text, color = colors.onAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(colors.accent).clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    )
}

@Composable
private fun WelcomeState(c: AppController) {
    val colors = Rex.colors
    CenterCard {
        Icon(Icons.Outlined.Dns, null, tint = colors.accent, modifier = Modifier.size(34.dp))
        Spacer(Modifier.height(12.dp))
        Text("Connect to a Rex server", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = colors.text)
        Spacer(Modifier.height(8.dp))
        Text(
            "Rex keeps your terminals running on a server. Add the address of one this device can reach, " +
                "such as ssh://you@host, its Tailscale name (rex.example.ts.net) or host:7297.",
            fontSize = 13.sp, color = colors.textSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        PrimaryButton("Add Host…") { c.dialog.value = Dialog.EditHost(null) }
    }
}

@Composable
private fun ConnectingState(c: AppController, host: RexHost) {
    val colors = Rex.colors
    val state by host.state.collectAsState()
    val sessions by host.sessions.collectAsState()
    CenterCard {
        when (val s = state) {
            is ConnState.Connected -> {
                if (sessions.isEmpty()) {
                    Text("No sessions on ${host.config.label}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.text)
                    Spacer(Modifier.height(14.dp))
                    PrimaryButton("New Session") { c.newSession() }
                } else {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp, color = colors.accent)
                    Spacer(Modifier.height(10.dp))
                    Text("Loading session…", fontSize = 13.sp, color = colors.textSecondary)
                }
            }
            is ConnState.Connecting -> {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp, color = colors.accent)
                Spacer(Modifier.height(12.dp))
                Text("Connecting to ${host.config.label}…", fontSize = 15.sp, color = colors.text)
                s.lastError?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, fontSize = 12.sp, color = colors.danger, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                Spacer(Modifier.height(14.dp))
                Text("Retry now", color = colors.accent, fontSize = 13.sp, modifier = Modifier.clickable { host.conn.reconnectNow() }.padding(6.dp))
            }
            else -> Text(c.connectionSummary(host), fontSize = 13.sp, color = colors.textSecondary)
        }
    }
}

@Composable
private fun NoWindowState(c: AppController) {
    val colors = Rex.colors
    CenterCard {
        Text("This session has no tabs", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.text)
        Spacer(Modifier.height(14.dp))
        PrimaryButton("New Tab") { c.newTab() }
    }
}
