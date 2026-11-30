package com.tinycraft.rexandroid.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tinycraft.rexandroid.model.ActivityState
import com.tinycraft.rexandroid.model.BlockMeta
import com.tinycraft.rexandroid.model.RexHost
import com.tinycraft.rexandroid.model.WindowView
import com.tinycraft.rexandroid.protocol.ConnState

@Composable
fun Sidebar(c: AppController, modifier: Modifier = Modifier) {
    val colors = Rex.colors
    val hosts by c.hosts.collectAsState()
    val configs by c.hostConfigs.collectAsState()
    var filter by remember { mutableStateOf("") }

    Column(modifier.fillMaxHeight().background(colors.sidebar)) {
        // Filter field, like the Mac app's tab filter.
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 6.dp)
                .clip(RoundedCornerShape(8.dp)).background(colors.control).padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, null, tint = colors.textTertiary, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
            Box(Modifier.weight(1f)) {
                if (filter.isEmpty()) Text("Filter tabs", color = colors.textTertiary, fontSize = 13.sp)
                BasicTextField(
                    filter, { filter = it }, singleLine = true,
                    textStyle = TextStyle(color = colors.text, fontSize = 13.sp),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            if (configs.isEmpty()) {
                item {
                    Text(
                        "No servers yet. Add one to see its sessions.",
                        color = colors.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(16.dp),
                    )
                }
            }
            for (cfg in configs) {
                val host = hosts[cfg.id]
                item(key = "host-" + cfg.id) { HostHeader(c, cfg.label, host, multiple = configs.size > 1) }
                if (host != null) item(key = "sessions-" + cfg.id) { HostSessions(c, host, filter) }
            }
        }

        // Footer.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SidebarButton(Icons.Outlined.Settings, "Settings") { c.settingsOpen.value = true }
            Spacer(Modifier.weight(1f))
            SidebarButton(Icons.Outlined.Dns, "Add Host") { c.dialog.value = Dialog.EditHost(null) }
            SidebarButton(Icons.Outlined.Add, "New Session") { c.newSession() }
        }
    }
}

@Composable
private fun SidebarButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    val colors = Rex.colors
    Box(
        Modifier.clip(RoundedCornerShape(7.dp)).combinedClickable(onClick = onClick).padding(7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun HostHeader(c: AppController, label: String, host: RexHost?, multiple: Boolean) {
    val colors = Rex.colors
    val state by (host?.state ?: remember { kotlinx.coroutines.flow.MutableStateFlow(ConnState.Idle) }).collectAsState()
    val dot = when (state) {
        is ConnState.Connected -> colors.success
        is ConnState.Connecting -> colors.warning
        is ConnState.Failed -> colors.danger
        ConnState.Idle -> colors.textTertiary
    }
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(7.dp))
            Text(
                if (multiple) label.uppercase() else "SESSIONS", style = SectionLabel, color = colors.textTertiary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (!multiple) Text(label, fontSize = 11.sp, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val s = state
        if (s is ConnState.Connecting && s.lastError != null) {
            Text(s.lastError, fontSize = 11.sp, color = colors.danger, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
        }
        if (host != null && s !is ConnState.Connected && s !is ConnState.Connecting) {
            Text(c.connectionSummary(host), fontSize = 11.sp, color = colors.textSecondary)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HostSessions(c: AppController, host: RexHost, filter: String) {
    val colors = Rex.colors
    val sessions by host.sessions.collectAsState()
    val views by host.views.collectAsState()
    val meta by host.meta.collectAsState()
    val curHost by c.currentHostId.collectAsState()
    val curSession by c.currentSessionId.collectAsState()
    val settings by c.settings.collectAsState()
    val collapsed = remember { mutableStateMapOf<String, Boolean>() }

    Column(Modifier.fillMaxWidth()) {
        for (s in sessions) {
            val view = views[s.id]
            val selectedSession = curHost == host.config.id && curSession == s.id
            val windows = view?.windows.orEmpty().filter { w ->
                filter.isBlank() || tabTitle(w, meta, settings.preferGeneratedTitles).contains(filter, true) || s.label.contains(filter, true)
            }
            if (filter.isNotBlank() && windows.isEmpty()) continue
            val isCollapsed = collapsed[s.id] == true && filter.isBlank()
            var menu by remember { mutableStateOf(false) }
            // Session row.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp).clip(RoundedCornerShape(7.dp))
                    .combinedClickable(
                        onClick = { c.select(host.config.id, s.id) },
                        onLongClick = { menu = true },
                        onDoubleClick = { collapsed[s.id] = !(collapsed[s.id] ?: false) },
                    )
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (isCollapsed) Icons.Outlined.ChevronRight else Icons.Outlined.ExpandMore, null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(16.dp).clip(CircleShape).combinedClickable(onClick = { collapsed[s.id] = !isCollapsed }),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    s.label.ifEmpty { "session" }, fontSize = 13.sp,
                    fontWeight = if (selectedSession) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selectedSession) colors.text else colors.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                SessionActivity(view?.windows.orEmpty(), meta)
                Box {
                    Icon(
                        Icons.Outlined.MoreHoriz, "Session menu", tint = colors.textTertiary,
                        modifier = Modifier.size(20.dp).clip(CircleShape).combinedClickable(onClick = { menu = true }).padding(2.dp),
                    )
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("New Tab") }, { menu = false; c.select(host.config.id, s.id); c.newTab() })
                        DropdownMenuItem({ Text("Rename…") }, { menu = false; c.select(host.config.id, s.id); c.renameSession(s.id) })
                        DropdownMenuItem({ Text("Close Session", color = colors.danger) }, { menu = false; c.select(host.config.id, s.id); c.closeSession(s.id) })
                    }
                }
            }
            if (!isCollapsed) {
                for (w in windows) {
                    val active = selectedSession && view?.activeWindowId == w.id
                    TabRow(c, host, s.id, w, meta, active, settings.preferGeneratedTitles)
                }
            }
            Spacer(Modifier.height(2.dp))
        }
        if (sessions.isEmpty() && host.state.value is ConnState.Connected) {
            Text("No sessions", fontSize = 12.sp, color = colors.textTertiary, modifier = Modifier.padding(start = 30.dp, top = 4.dp, bottom = 8.dp))
        }
    }
}

fun tabTitle(w: WindowView, meta: Map<String, BlockMeta>, preferGenerated: Boolean): String {
    if (!w.hasDefaultLabel) return w.label
    val focused = w.focusedBlockId ?: w.allBlocks.firstOrNull()?.id
    val m = focused?.let { meta[it] }
    val t = m?.displayTitle(preferGenerated).orEmpty()
    if (t.isNotEmpty()) return t
    val b = w.block(focused)
    return b?.label?.takeIf { it.isNotEmpty() && it != "shell" } ?: "Terminal"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabRow(
    c: AppController, host: RexHost, sessionId: String, w: WindowView, meta: Map<String, BlockMeta>,
    active: Boolean, preferGenerated: Boolean,
) {
    val colors = Rex.colors
    var menu by remember { mutableStateOf(false) }
    val title = tabTitle(w, meta, preferGenerated)
    val blocks = w.allBlocks
    val focusedMeta = (w.focusedBlockId ?: blocks.firstOrNull()?.id)?.let { meta[it] }
    val subtitle = focusedMeta?.let { m ->
        if (m.activityMessage.isNotEmpty()) m.activityMessage else if (blocks.size > 1) "${blocks.size} panes" else ""
    }.orEmpty()
    Box {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 1.dp, bottom = 1.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(if (active) colors.selected else androidx.compose.ui.graphics.Color.Transparent)
                .combinedClickable(
                    onClick = {
                        c.select(host.config.id, sessionId)
                        c.selectWindow(w.id)
                        blocks.forEach { host.clearAttention(it.id) }
                    },
                    onLongClick = { menu = true },
                )
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Terminal, null, tint = if (active) colors.accent else colors.textTertiary, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title, fontSize = 13.sp, color = if (active) colors.text else colors.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotEmpty()) Text(subtitle, fontSize = 11.sp, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            WindowActivity(blocks.mapNotNull { meta[it.id] })
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Rename Tab…") }, { menu = false; c.select(host.config.id, sessionId); c.renameTab(w.id) })
            DropdownMenuItem({ Text("Close Tab", color = colors.danger) }, { menu = false; c.select(host.config.id, sessionId); c.closeTab(w.id) })
        }
    }
}

@Composable
private fun SessionActivity(windows: List<WindowView>, meta: Map<String, BlockMeta>) {
    val all = windows.flatMap { it.allBlocks }.mapNotNull { meta[it.id] }
    if (all.any { it.activity == ActivityState.BLOCKED }) ActivityIcon(ActivityState.BLOCKED, false)
}

@Composable
private fun WindowActivity(metas: List<BlockMeta>) {
    val order = listOf(ActivityState.BLOCKED, ActivityState.ERROR, ActivityState.WORKING, ActivityState.DONE)
    val st = order.firstOrNull { s -> metas.any { it.activity == s } }
    val bell = metas.any { it.bell }
    if (st != null) ActivityIcon(st, bell) else if (bell) ActivityIcon(ActivityState.NONE, true)
}

@Composable
fun ActivityIcon(state: ActivityState, bell: Boolean) {
    val colors = Rex.colors
    Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
        when (state) {
            ActivityState.WORKING -> CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.6.dp, color = colors.accent)
            ActivityState.BLOCKED -> Icon(Icons.Outlined.PauseCircle, "Waiting for you", tint = colors.warning, modifier = Modifier.size(15.dp))
            ActivityState.DONE -> Icon(Icons.Outlined.CheckCircle, "Done", tint = colors.success, modifier = Modifier.size(14.dp))
            ActivityState.ERROR -> Icon(Icons.Outlined.ErrorOutline, "Error", tint = colors.danger, modifier = Modifier.size(15.dp))
            else -> if (bell) Icon(Icons.Outlined.NotificationsActive, "Bell", tint = colors.accent, modifier = Modifier.size(14.dp))
        }
    }
}
