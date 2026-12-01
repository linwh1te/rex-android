package com.tinycraft.rexandroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tinycraft.rexandroid.model.PromptRequest
import com.tinycraft.rexandroid.model.RexHost
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One row in the palette. */
private data class PaletteItem(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val detail: String? = null,
    val icon: ImageVector? = null,
    val group: String? = null,
    val keywords: String = "",
    val run: () -> Unit,
)

/** Subsequence match score; higher is better, null for no match. */
private fun score(query: String, text: String): Int? {
    if (query.isEmpty()) return 0
    val q = query.lowercase()
    val t = text.lowercase()
    val idx = t.indexOf(q)
    if (idx >= 0) return 1000 - idx * 2 - (t.length - q.length) / 4 + if (idx == 0 || t[idx - 1] == ' ') 200 else 0
    var ti = 0
    var s = 0
    var run = 0
    for (ch in q) {
        val f = t.indexOf(ch, ti)
        if (f < 0) return null
        run = if (f == ti) run + 1 else 0
        s += 10 + run * 5 - (f - ti)
        ti = f + 1
    }
    return s
}

@Composable
fun PaletteOverlay(c: AppController) {
    val overlay by c.overlay.collectAsState()
    val hosts by c.hosts.collectAsState()
    val host = c.host()
    val prompts by (host?.prompts ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList<PromptRequest>()) }).collectAsState()
    // Prompts from any host take priority over the palette.
    val prompt = prompts.firstOrNull() ?: hosts.values.firstNotNullOfOrNull { it.prompts.value.firstOrNull() }
    if (prompt != null) {
        val ph = hosts.values.firstOrNull { h -> h.prompts.value.any { it.callId == prompt.callId } } ?: host ?: return
        PromptPanel(c, ph, prompt)
        return
    }
    when (overlay) {
        Overlay.NONE -> {}
        Overlay.PALETTE -> CommandPalette(c)
        Overlay.SESSIONS -> SessionSwitcher(c)
        Overlay.TABS -> TabSwitcher(c)
    }
}

@Composable
private fun PaletteFrame(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val colors = Rex.colors
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.28f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.padding(top = 72.dp).widthIn(max = 620.dp).fillMaxWidth(0.9f)
                .shadow(24.dp, RoundedCornerShape(14.dp))
                .clip(RoundedCornerShape(14.dp))
                .background(colors.raised)
                .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) { content() }
    }
}

@Composable
private fun PaletteList(
    placeholder: String,
    items: List<PaletteItem>,
    onDismiss: () -> Unit,
    initial: String = "",
    header: String? = null,
    onSubmitText: ((String) -> Unit)? = null,
    submitLabel: ((String) -> String)? = null,
    trailing: (@Composable (PaletteItem) -> Unit)? = null,
) {
    val colors = Rex.colors
    var query by remember { mutableStateOf(initial) }
    var selected by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val filtered = remember(query, items) {
        if (query.isBlank()) items
        else items.mapNotNull { item ->
            // Fuzzy on the title; keywords and the group only count as plain substrings.
            val t = score(query, item.title)
            val k = if ((item.keywords + " " + (item.group ?: "")).contains(query, ignoreCase = true)) 300 else null
            val best = listOfNotNull(t, k).maxOrNull() ?: return@mapNotNull null
            item to best
        }.sortedByDescending { it.second }.map { it.first }
    }
    val rows = remember(filtered, query, onSubmitText) {
        if (onSubmitText != null && (query.isNotEmpty() || filtered.isEmpty())) {
            filtered + PaletteItem("__submit", submitLabel?.invoke(query) ?: "Use \"$query\"", icon = Icons.Outlined.Bolt) { onSubmitText(query) }
        } else filtered
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(query) { selected = 0 }
    LaunchedEffect(selected) { if (rows.isNotEmpty()) listState.animateScrollToItem(selected.coerceIn(0, rows.size - 1)) }

    PaletteFrame(onDismiss) {
        if (header != null) {
            Text(header, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.textSecondary, modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Search, null, tint = colors.textTertiary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text(placeholder, color = colors.textTertiary, fontSize = 15.sp)
                BasicTextField(
                    query, { query = it }, singleLine = true,
                    textStyle = TextStyle(color = colors.text, fontSize = 15.sp),
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { rows.getOrNull(selected)?.run?.invoke() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.DirectionDown -> { if (rows.isNotEmpty()) selected = (selected + 1) % rows.size; true }
                            Key.DirectionUp -> { if (rows.isNotEmpty()) selected = (selected - 1 + rows.size) % rows.size; true }
                            Key.Enter, Key.NumPadEnter -> { rows.getOrNull(selected)?.run?.invoke(); true }
                            Key.Escape -> { onDismiss(); true }
                            else -> false
                        }
                    },
                )
            }
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 0.dp).background(colors.border).size(1.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp).padding(vertical = 6.dp), state = listState) {
            itemsIndexed(rows, key = { i, it -> it.id + "#" + i }) { i, item ->
                val sel = i == selected
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp).clip(RoundedCornerShape(8.dp))
                        .background(if (sel) colors.accentDim else Color.Transparent)
                        .clickable { item.run() }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (item.icon != null) {
                        Icon(item.icon, null, tint = if (sel) colors.accent else colors.textSecondary, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(item.title, fontSize = 13.5.sp, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!item.subtitle.isNullOrEmpty()) Text(item.subtitle, fontSize = 11.5.sp, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (item.group != null) Text(item.group, fontSize = 11.sp, color = colors.textTertiary, modifier = Modifier.padding(start = 8.dp))
                    if (!item.detail.isNullOrEmpty()) {
                        Text(
                            item.detail, fontSize = 11.5.sp, color = colors.textSecondary,
                            modifier = Modifier.padding(start = 10.dp).clip(RoundedCornerShape(5.dp)).background(colors.control).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    trailing?.invoke(item)
                }
            }
            if (rows.isEmpty()) item { Text("No matches", fontSize = 13.sp, color = colors.textTertiary, modifier = Modifier.padding(16.dp)) }
        }
    }
}

@Composable
private fun CommandPalette(c: AppController) {
    val host = c.host()
    val serverActions by (host?.serverActions ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList()) }).collectAsState()
    val dismiss = { c.overlay.value = Overlay.NONE }
    val items = remember(serverActions) {
        val mine = c.actions.filter { !it.hidden }.map { a ->
            PaletteItem(a.name, a.title, group = a.category, detail = c.shortcutFor(a.name), keywords = a.keywords + " " + a.name, icon = iconForCategory(a.category)) {
                dismiss(); c.perform(a.name, null)
            }
        }
        val server = serverActions.map { a ->
            PaletteItem(a.name, a.title, subtitle = a.description, group = a.category ?: "Actions", detail = c.shortcutFor(a.name), keywords = a.name, icon = Icons.Outlined.Bolt) {
                dismiss(); c.perform(a.name, null)
            }
        }
        server + mine
    }
    PaletteList("Type a command…", items, dismiss)
}

private fun iconForCategory(cat: String): ImageVector = when (cat) {
    "Session" -> Icons.Outlined.Inventory2
    "Tab" -> Icons.Outlined.Tab
    "Pane" -> Icons.Outlined.Terminal
    "Host" -> Icons.Outlined.Dns
    "App" -> Icons.Outlined.Settings
    else -> Icons.Outlined.Bolt
}

@Composable
private fun SessionSwitcher(c: AppController) {
    val hosts by c.hosts.collectAsState()
    val configs by c.hostConfigs.collectAsState()
    val dismiss = { c.overlay.value = Overlay.NONE }
    val items = ArrayList<PaletteItem>()
    for (cfg in configs) {
        val h = hosts[cfg.id] ?: continue
        val views = h.views.value
        val meta = h.meta.value
        for (s in h.sessions.value) {
            val v = views[s.id]
            items.add(PaletteItem("s:" + s.id, s.label.ifEmpty { "session" }, subtitle = "${v?.windows?.size ?: 0} tabs", group = if (hosts.size > 1) h.config.label else null, icon = Icons.Outlined.Inventory2) {
                dismiss(); c.select(h.config.id, s.id)
            })
            v?.windows?.forEach { w ->
                items.add(PaletteItem("w:" + w.id, tabTitle(w, meta, c.settings.value.preferGeneratedTitles), subtitle = s.label, icon = Icons.Outlined.Terminal, keywords = s.label) {
                    dismiss(); c.select(h.config.id, s.id); c.selectWindow(w.id)
                })
            }
        }
    }
    items.add(PaletteItem("new", "New Session", icon = Icons.Outlined.Add) { dismiss(); c.newSession() })
    PaletteList("Go to session or tab…", items, dismiss)
}

@Composable
private fun TabSwitcher(c: AppController) {
    val dismiss = { c.overlay.value = Overlay.NONE }
    val h = c.host() ?: return
    val v = c.currentView() ?: return
    val items = v.windows.mapIndexed { i, w ->
        PaletteItem(w.id, tabTitle(w, h.meta.value, c.settings.value.preferGeneratedTitles), detail = if (i < 9) "${i + 1}" else null, icon = Icons.Outlined.Terminal) {
            dismiss(); c.selectWindow(w.id)
        }
    }
    PaletteList("Go to tab…", items, dismiss)
}

private fun promptIcon(name: String?): ImageVector = when (name) {
    "document" -> Icons.Outlined.Description
    "folder" -> Icons.Outlined.Folder
    "branch" -> Icons.Outlined.AccountTree
    "terminal" -> Icons.Outlined.Terminal
    "code" -> Icons.Outlined.Code
    "server" -> Icons.Outlined.Dns
    "database" -> Icons.Outlined.Storage
    "package" -> Icons.Outlined.Inventory2
    "globe" -> Icons.Outlined.Language
    "link" -> Icons.Outlined.Link
    "person" -> Icons.Outlined.Person
    "tag" -> Icons.Outlined.Sell
    "clock" -> Icons.Outlined.Schedule
    "star" -> Icons.Outlined.Star
    "gear" -> Icons.Outlined.Settings
    "plus" -> Icons.Outlined.Add
    else -> Icons.Outlined.Bolt
}

/** A question from a Lua action (rex.ui.input / rex.ui.pick). */
@Composable
private fun PromptPanel(c: AppController, host: RexHost, p: PromptRequest) {
    val cancel = { host.answerPrompt(p.callId, buildJsonObject { put("cancelled", true) }) }
    val header = p.title + (p.action?.let { "  ·  $it" } ?: "")
    if (p.kind == "input") {
        PaletteList(
            placeholder = p.placeholder.ifEmpty { p.title }, items = emptyList(), onDismiss = cancel, initial = p.value, header = header,
            onSubmitText = { text -> host.answerPrompt(p.callId, buildJsonObject { put("text", text) }) },
            submitLabel = { q -> p.confirm ?: "Use \"$q\"" },
        )
        return
    }
    val chosen = remember(p.callId) { mutableStateListOf<String>().apply { addAll(p.items.filter { it.selected }.map { it.id }) } }
    val colors = Rex.colors
    val items = p.items.map { i ->
        PaletteItem(i.id, i.title, subtitle = i.subtitle, detail = i.detail, icon = promptIcon(i.icon)) {
            if (p.multiple) { if (chosen.contains(i.id)) chosen.remove(i.id) else chosen.add(i.id) }
            else host.answerPrompt(p.callId, buildJsonObject { put("ids", JsonArray(listOf(JsonPrimitive(i.id)))) })
        }
    } + if (p.multiple) listOf(
        PaletteItem("__confirm", (p.confirm ?: "Confirm") + " (${chosen.size})", icon = Icons.Outlined.Bolt) {
            host.answerPrompt(p.callId, buildJsonObject { put("ids", JsonArray(p.items.filter { chosen.contains(it.id) }.map { JsonPrimitive(it.id) })) })
        },
    ) else emptyList()
    PaletteList(
        placeholder = p.placeholder.ifEmpty { "Filter" }, items = items, onDismiss = cancel, initial = p.value, header = header,
        onSubmitText = if (p.allowOther && !p.multiple) { text -> host.answerPrompt(p.callId, buildJsonObject { put("text", text) }) } else null,
        trailing = if (p.multiple) { item ->
            if (!item.id.startsWith("__")) Icon(
                if (chosen.contains(item.id)) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank, null,
                tint = if (chosen.contains(item.id)) colors.accent else colors.textTertiary, modifier = Modifier.padding(start = 8.dp).size(18.dp),
            )
        } else null,
    )
}
