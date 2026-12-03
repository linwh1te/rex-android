package com.tinycraft.rexandroid.model

import android.util.Log
import com.tinycraft.rexandroid.keys.Binding
import com.tinycraft.rexandroid.keys.DefaultBindings
import com.tinycraft.rexandroid.keys.RexKey
import com.tinycraft.rexandroid.keys.UserKeymap
import com.tinycraft.rexandroid.protocol.ClientInfo
import com.tinycraft.rexandroid.protocol.ConnState
import com.tinycraft.rexandroid.protocol.ControlConnection
import com.tinycraft.rexandroid.protocol.DataStream
import com.tinycraft.rexandroid.protocol.RexEvent
import com.tinycraft.rexandroid.protocol.RexException
import com.tinycraft.rexandroid.protocol.ServerAddress
import com.tinycraft.rexandroid.protocol.arrAt
import com.tinycraft.rexandroid.protocol.bool
import com.tinycraft.rexandroid.protocol.int
import com.tinycraft.rexandroid.protocol.long
import com.tinycraft.rexandroid.protocol.obj
import com.tinycraft.rexandroid.protocol.objAt
import com.tinycraft.rexandroid.protocol.str
import com.tinycraft.rexandroid.protocol.strings
import com.tinycraft.rexandroid.terminal.TerminalSession
import com.tinycraft.rexandroid.ui.theme.TerminalTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/** A question an action asked with rex.ui, to show in the command palette. */
data class PromptRequest(
    val callId: String,
    val action: String?,
    val kind: String,
    val title: String,
    val placeholder: String,
    val value: String,
    val confirm: String?,
    val multiple: Boolean,
    val allowOther: Boolean,
    val items: List<PromptItem>,
    val deadline: Long,
)

data class PromptItem(val id: String, val title: String, val subtitle: String?, val icon: String?, val detail: String?, val selected: Boolean)

/** An action the server or a Lua config offers, for the command palette. */
data class ServerAction(val name: String, val kind: String, val title: String, val category: String?, val description: String?)

sealed class HostNotice {
    data class Bell(val blockId: String) : HostNotice()
    data class Notification(val blockId: String, val title: String, val body: String) : HostNotice()
    data class Clipboard(val text: String) : HostNotice()
    data class OpenUrl(val url: String) : HostNotice()
    data class Message(val text: String, val error: Boolean = false) : HostNotice()
    data class ClientActions(val actions: List<Pair<String, JsonObject?>>, val sessionId: String?) : HostNotice()
}

/** A request from another client (`rex do`) to perform one of this app's actions. */
data class PerformRequest(val action: String, val args: JsonObject?, val sessionId: String?, val blockId: String?)

/**
 * Everything this app knows about one Rex server: its sessions and their views,
 * block details, the keymap, and the terminal streams this app has open.
 */
class RexHost(
    val config: HostConfig,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    clientInfo: ClientInfo,
    private val settings: StateFlow<AppSettings>,
    private val userBindings: StateFlow<List<Binding>>,
    private val onUserBindings: (String, List<Binding>) -> Unit,
    private val actionDecls: () -> JsonArray,
    private val performer: suspend (PerformRequest) -> JsonElement?,
    private val tunnel: com.tinycraft.rexandroid.protocol.SshTunnel? = null,
    private val seenLedger: SeenLedger = SeenLedger.NONE,
) {
    val conn = ControlConnection(http, ServerAddress.candidates(config.address), clientInfo, scope)
    val state: StateFlow<ConnState> = conn.state

    private val _sessions = MutableStateFlow<List<SessionSummary>>(emptyList())
    val sessions: StateFlow<List<SessionSummary>> = _sessions

    private val _views = MutableStateFlow<Map<String, SessionView>>(emptyMap())
    val views: StateFlow<Map<String, SessionView>> = _views

    private val _meta = MutableStateFlow<Map<String, BlockMeta>>(emptyMap())
    val meta: StateFlow<Map<String, BlockMeta>> = _meta

    private var serverBindings: List<Binding> = DefaultBindings.local(settings.value.ctrlShiftShortcuts)
    private val _bindings = MutableStateFlow(UserKeymap.merge(userBindings.value, serverBindings))
    val bindings: StateFlow<List<Binding>> = _bindings

    private val _serverActions = MutableStateFlow<List<ServerAction>>(emptyList())
    val serverActions: StateFlow<List<ServerAction>> = _serverActions

    private val _prompts = MutableStateFlow<List<PromptRequest>>(emptyList())
    val prompts: StateFlow<List<PromptRequest>> = _prompts

    private val _notices = MutableSharedFlow<HostNotice>(extraBufferCapacity = 64)
    val notices: SharedFlow<HostNotice> = _notices

    @Volatile var hostId: String? = null; private set
    @Volatile var serverVersion: String? = null; private set
    @Volatile var configPath: String? = null; private set
    @Volatile var configExists: Boolean = false; private set
    @Volatile var keymapLoaded: Boolean = false; private set
    val clientId: String? get() = conn.clientId

    private val statusRecords = ConcurrentHashMap<String, MutableMap<String, JsonObject>>()
    /** Counts each block's program status events, to tell when a program_status reply may be stale. */
    private val statusEvents = ConcurrentHashMap<String, Int>()
    private val viewRefresh = ConcurrentHashMap<String, Job>()
    private val viewDirty = ConcurrentHashMap<String, Long>()
    private val lastSize = ConcurrentHashMap<String, Pair<Int, Int>>()
    private var lastThemeId: String? = null

    private class TermHandle(val session: TerminalSession, val stream: DataStream, var sessionId: String) {
        var refs = 0
        var release: Job? = null
    }

    private val terminals = ConcurrentHashMap<String, TermHandle>()

    fun start() {
        scope.launch { conn.connected.collect { onConnected() } }
        scope.launch { conn.events.collect { e -> try { onEvent(e) } catch (ex: Exception) { Log.w(TAG, "event ${e.type} failed", ex) } } }
        scope.launch { userBindings.collect { u -> if (!configExists) _bindings.value = UserKeymap.merge(u, serverBindings) } }
        conn.start()
    }

    fun stop() {
        conn.stop()
        terminals.values.forEach { it.stream.close() }
        terminals.clear()
        tunnel?.let { t -> Thread { t.close() }.start() }
    }

    val isSsh: Boolean get() = tunnel != null

    // ------------------------------------------------------------ connection

    private suspend fun onConnected() {
        try {
            val boot = conn.callObj("session.bootstrap", buildJsonObject {
                put("event_scope", "session")
                put("attach_session_ids", JsonArray(emptyList()))
            }) ?: return
            val status = boot.objAt("server_status")
            hostId = status.str("host_id")
            val list = boot.objAt("attach_all").arrAt("sessions").mapNotNull { it.obj()?.let(::summary) }
            _sessions.value = list
            _views.update { m -> m.filterKeys { k -> list.any { it.id == k } } }
            list.forEach { s -> scope.launch { attach(s.id) } }
            scope.launch {
                try { serverVersion = conn.callObj("server.version").str("rex_version") } catch (_: Exception) {}
            }
            fetchKeymap()
            terminals.values.forEach { it.stream.poke() }
        } catch (e: Exception) {
            Log.w(TAG, "bootstrap failed: ${e.message}")
        }
    }

    private fun summary(o: JsonObject): SessionSummary? = SessionSummary(o.str("session_id") ?: return null, o.str("label") ?: "")

    private suspend fun attach(sessionId: String) {
        try {
            val r = conn.callObj("session.attach", buildJsonObject { put("session_id", sessionId) }) ?: return
            val view = r.objAt("view")?.let(SessionView::parse) ?: return
            val known = _meta.value.keys
            applyView(view)
            // Events sent while this client had no connection are lost, so read the details of the
            // blocks we already knew again; applyView loads the new ones.
            for (w in view.windows) for (b in w.allBlocks) {
                if (b.isTerminal && b.id in known) scope.launch { loadMeta(sessionId, b.id) }
            }
        } catch (e: RexException) {
            if (e.code == "session_not_found") removeSession(sessionId)
            else Log.w(TAG, "attach $sessionId failed: ${e.message}")
        }
    }

    private fun applyView(v: SessionView) {
        var changed = false
        _views.update { m ->
            val old = m[v.sessionId]
            if (old != null && old.revision > v.revision) m else { changed = true; m + (v.sessionId to v) }
        }
        if (!changed) return
        // Keep the session's label in the list in step with its view.
        _sessions.update { l -> l.map { if (it.id == v.sessionId && v.label.isNotEmpty()) it.copy(label = v.label) else it } }
        for (w in v.windows) for (b in w.allBlocks) {
            if (b.isTerminal && !_meta.value.containsKey(b.id)) {
                _meta.update { it + (b.id to newMeta(b.id)) }
                scope.launch { loadMeta(v.sessionId, b.id) }
            }
            terminals[b.id]?.sessionId = v.sessionId
        }
    }

    private fun refreshView(sessionId: String, revision: Long) {
        val cur = _views.value[sessionId]?.revision ?: -1
        if (revision in 0..cur) return
        viewDirty[sessionId] = maxOf(viewDirty[sessionId] ?: -1, revision)
        if (viewRefresh[sessionId]?.isActive == true) return
        viewRefresh[sessionId] = scope.launch {
            while (true) {
                val want = viewDirty.remove(sessionId) ?: break
                try {
                    val v = conn.callObj("session.view", buildJsonObject { put("session_id", sessionId) }) ?: break
                    applyView(SessionView.parse(v))
                } catch (e: RexException) {
                    if (e.code == "session_not_found") { removeSession(sessionId); break }
                    if (e.code == "conflict") { attach(sessionId); break }
                    Log.w(TAG, "view refresh failed: ${e.message}")
                    break
                }
                if ((_views.value[sessionId]?.revision ?: -1) < want) viewDirty.putIfAbsent(sessionId, want)
                delay(16)
            }
        }
    }

    private fun removeSession(id: String) {
        _sessions.update { l -> l.filter { it.id != id } }
        _views.update { it - id }
    }

    private suspend fun loadMeta(sessionId: String, blockId: String) {
        suspend fun m(name: String): JsonObject? = try {
            conn.callObj("com.superlogical.terminal.$name", ControlConnection.blockArgs(sessionId, blockId))
        } catch (_: Exception) { null }
        val title = m("title")
        val pwd = m("pwd")
        val proc = m("process")
        // The reply replaces what we had. If a status event arrives while we wait, the reply may
        // be older than the event, so ask again.
        for (attempt in 0 until 3) {
            val before = statusEvents[blockId] ?: 0
            val status = m("program_status") ?: break
            if ((statusEvents[blockId] ?: 0) != before) continue
            val records = ConcurrentHashMap<String, JsonObject>()
            status.arrAt("records").forEach { r ->
                val rec = r.obj() ?: return@forEach
                records[rec.str("id") ?: ""] = rec
            }
            statusRecords[blockId] = records
            break
        }
        updateMeta(blockId) {
            it.copy(
                title = title.str("title") ?: it.title,
                pwd = pwd.str("pwd") ?: it.pwd,
                process = proc.objAt("foreground").str("name") ?: it.process,
            ).withActivity(statusRecords[blockId])
        }
    }

    private fun BlockMeta.withActivity(records: Map<String, JsonObject>?): BlockMeta {
        if (records.isNullOrEmpty()) return copy(activity = ActivityState.NONE, activityApp = "", activityMessage = "", progress = null, activityAt = 0)
        val order = listOf("blocked", "error", "working", "done", "idle")
        val best = records.values.minByOrNull { r -> order.indexOf(r.str("state")).let { if (it < 0) 99 else it } }
        // The newest report in the state shown, so a later "done" asks for attention again.
        val at = records.values.filter { it.str("state") == best.str("state") }.maxOfOrNull { reportedAt(it) } ?: 0L
        val st = when (best.str("state")) {
            "blocked" -> ActivityState.BLOCKED
            "error" -> ActivityState.ERROR
            "working" -> ActivityState.WORKING
            "done" -> ActivityState.DONE
            "idle" -> ActivityState.IDLE
            else -> ActivityState.NONE
        }
        return copy(
            activity = st,
            activityApp = best.str("effective_app") ?: best.str("app") ?: "",
            activityMessage = best.str("msg") ?: best.str("title") ?: "",
            progress = best.int("progress"),
            activityAt = at,
        )
    }

    /** A record's updated_at in microseconds, or now by this device's clock if it has none. */
    private fun reportedAt(rec: JsonObject): Long = rec.str("updated_at")?.let { s ->
        try { java.time.OffsetDateTime.parse(s).toInstant().let { it.epochSecond * 1_000_000 + it.nano / 1000 } } catch (_: Exception) { null }
    } ?: (System.currentTimeMillis() * 1000)

    private fun newMeta(blockId: String) = BlockMeta(seenAt = seenLedger.get(blockId))

    private fun updateMeta(blockId: String, f: (BlockMeta) -> BlockMeta) {
        _meta.update { m -> m + (blockId to f(m[blockId] ?: newMeta(blockId))) }
    }

    /** The user has looked at the block: clear its bell, and its done or error mark. */
    fun clearAttention(blockId: String) {
        val m = _meta.value[blockId] ?: return
        if (!m.bell && m.activityAt <= m.seenAt) return
        updateMeta(blockId) { it.copy(bell = false, seenAt = maxOf(it.seenAt, it.activityAt)) }
        if (m.activityAt > m.seenAt) seenLedger.put(blockId, m.activityAt)
    }

    suspend fun fetchKeymap() {
        try {
            val r = conn.callObj("client.keymap", buildJsonObject {
                put("actions", actionDecls())
                put("defaults", JsonArray(listOf(DefaultBindings.layer(settings.value.ctrlShiftShortcuts))))
            }) ?: return
            val cfg = r.objAt("config")
            configPath = cfg.str("path")
            val exists = cfg.bool("exists") == true
            val hash = cfg.str("hash") ?: ""
            configExists = exists
            val list = r.arrAt("bindings").mapNotNull { it.obj()?.let(Binding::parse) }
            if (list.isNotEmpty()) serverBindings = list
            _bindings.value = if (exists) {
                val custom = list.filter { it.source != null && it.source != "default" }
                onUserBindings(hash, custom)
                list
            } else {
                UserKeymap.merge(userBindings.value, serverBindings)
            }
            _serverActions.value = r.arrAt("actions").mapNotNull { e ->
                val a = e.obj() ?: return@mapNotNull null
                val title = a.str("title") ?: return@mapNotNull null // untitled block methods aren't for menus
                ServerAction(a.str("name") ?: return@mapNotNull null, a.str("kind") ?: "lua", title, a.str("category"), a.str("description"))
            }
            keymapLoaded = true
            r.arrAt("diagnostics").forEach { d ->
                val o = d.obj() ?: return@forEach
                if (o.str("severity") == "error") Log.w(TAG, "keymap: ${o.str("message")}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "keymap failed: ${e.message}")
        }
    }

    // ------------------------------------------------------------ events

    private suspend fun onEvent(e: RexEvent) {
        val p = e.payload
        when (e.type) {
            "session_created" -> {
                val s = p.objAt("session")?.let(::summary) ?: return
                _sessions.update { l -> if (l.any { it.id == s.id }) l else l + s }
                attach(s.id)
            }
            "session_destroyed" -> removeSession(p.str("session_id") ?: return)
            "session_moved" -> {
                try {
                    val r = conn.callObj("session.list")
                    val list = r.arrAt("sessions").mapNotNull { it.obj()?.let(::summary) }
                    if (list.isNotEmpty()) _sessions.value = list
                } catch (_: Exception) {}
            }
            "keymap_changed" -> fetchKeymap()
            "client_prompt_requested" -> addPrompt(p ?: return)
            "client_prompt_ended" -> {
                val id = p.str("call_id") ?: return
                _prompts.update { l -> l.filter { it.callId != id } }
            }
            "client_perform_requested" -> handlePerform(p ?: return)
            "client_call_requested" -> {
                val id = p.str("call_id") ?: return
                reply(id, null, "not_supported", "This client can't call other servers.")
            }
            "session_event" -> {
                val sid = p.str("session_id") ?: return
                val ev = p.objAt("event") ?: return
                onSessionEvent(sid, ev.str("type") ?: return, ev.objAt("payload"))
            }
        }
    }

    private suspend fun onSessionEvent(sessionId: String, type: String, p: JsonObject?) {
        when (type) {
            "session_view_changed" -> refreshView(sessionId, p.long("revision") ?: Long.MAX_VALUE)
            "session_label_changed" -> {
                val label = p.str("label") ?: return
                _sessions.update { l -> l.map { if (it.id == sessionId) it.copy(label = label) else it } }
            }
            "session_destroyed" -> removeSession(sessionId)
            "block_closed" -> {
                val id = p.str("block_id") ?: return
                terminals.remove(id)?.stream?.close()
                _meta.update { it - id }
                statusRecords.remove(id)
                statusEvents.remove(id)
            }
            "block_event" -> onBlockEvent(sessionId, p ?: return)
        }
    }

    private suspend fun onBlockEvent(sessionId: String, p: JsonObject) {
        val blockId = p.str("block_id") ?: return
        val data = p.objAt("payload")
        when (p.str("name")) {
            "title_changed" -> updateMeta(blockId) { it.copy(title = data.str("title") ?: "") }
            "pwd_changed" -> updateMeta(blockId) { it.copy(pwd = data.str("pwd") ?: "") }
            "process_changed" -> updateMeta(blockId) { it.copy(process = data.objAt("foreground").str("name") ?: "") }
            "program_status_changed" -> {
                statusEvents.merge(blockId, 1, Int::plus)
                val rec = data.objAt("record") ?: return
                statusRecords.getOrPut(blockId) { ConcurrentHashMap() }[data.str("id") ?: ""] = rec
                updateMeta(blockId) { it.withActivity(statusRecords[blockId]) }
            }
            "program_status_removed" -> {
                statusEvents.merge(blockId, 1, Int::plus)
                val recs = statusRecords[blockId]
                data.arrAt("ids").forEach { (it as? JsonPrimitive)?.content?.let { id -> recs?.remove(id) } }
                updateMeta(blockId) { it.withActivity(statusRecords[blockId]) }
            }
            "progress_report" -> updateMeta(blockId) {
                if (data.str("state") == "remove") it.copy(progress = null) else it.copy(progress = data.int("progress"))
            }
            "bell" -> {
                updateMeta(blockId) { it.copy(bell = true) }
                _notices.tryEmit(HostNotice.Bell(blockId))
            }
            "desktop_notification" -> _notices.tryEmit(HostNotice.Notification(blockId, data.str("title") ?: "", data.str("body") ?: ""))
            "child_exited" -> updateMeta(blockId) { it.copy(exited = true) }
            "url_clicked" -> data.str("url")?.let { _notices.tryEmit(HostNotice.OpenUrl(it)) }
            "clipboard_written" -> {
                val text = data.str("text") ?: data.long("id")?.let { id -> readParts("clipboard_read", sessionId, blockId, id) }
                if (text != null) _notices.tryEmit(HostNotice.Clipboard(text))
            }
            "selection_copied" -> {
                val text = data.str("text") ?: data.long("id")?.let { id -> readParts("blob_read", sessionId, blockId, id) }
                if (text != null) _notices.tryEmit(HostNotice.Clipboard(text))
            }
        }
    }

    /** Reads a large result in parts with blob_read or clipboard_read. */
    private suspend fun readParts(method: String, sessionId: String, blockId: String, id: Long): String? = try {
        val sb = StringBuilder()
        var offset = 0
        while (true) {
            val r = conn.callObj("com.superlogical.terminal.$method", ControlConnection.blockArgs(sessionId, blockId, buildJsonObject {
                put("id", id); put("offset", offset)
            })) ?: break
            val c = r.str("data") ?: break
            sb.append(c)
            offset += c.toByteArray().size
            if (r.bool("eof") != false || c.isEmpty() || sb.length > 8_000_000) break
        }
        sb.toString()
    } catch (_: Exception) { null }

    private fun addPrompt(p: JsonObject) {
        val pr = p.objAt("prompt") ?: return
        val callId = p.str("call_id") ?: return
        val kind = pr.str("kind") ?: "input"
        if (kind != "input" && kind != "pick") {
            scope.launch { reply(callId, null, "not_supported", "Unknown prompt kind $kind") }
            return
        }
        val req = PromptRequest(
            callId = callId,
            action = p.str("action"),
            kind = kind,
            title = pr.str("title") ?: "",
            placeholder = pr.str("placeholder") ?: "",
            value = pr.str("value") ?: "",
            confirm = pr.str("confirm"),
            multiple = pr.bool("multiple") == true,
            allowOther = pr.bool("allow_other") == true,
            items = pr.arrAt("items").mapNotNull { e ->
                val i = e.obj() ?: return@mapNotNull null
                PromptItem(i.str("id") ?: return@mapNotNull null, i.str("title") ?: i.str("id")!!, i.str("subtitle"), i.str("icon"), i.str("detail"), i.bool("selected") == true)
            },
            deadline = System.currentTimeMillis() + (p.long("timeout_ms") ?: 300_000),
        )
        _prompts.update { it + req }
    }

    fun answerPrompt(callId: String, result: JsonObject) {
        _prompts.update { l -> l.filter { it.callId != callId } }
        scope.launch { reply(callId, result, null, null) }
    }

    private suspend fun reply(callId: String, result: JsonElement?, code: String?, message: String?) {
        try {
            conn.call("client.reply", buildJsonObject {
                put("call_id", callId)
                if (code != null) put("error", buildJsonObject { put("code", code); put("message", message ?: code) })
                else put("result", result ?: JsonNull)
            })
        } catch (e: Exception) {
            Log.w(TAG, "client.reply failed: ${e.message}")
        }
    }

    private suspend fun handlePerform(p: JsonObject) {
        val callId = p.str("call_id") ?: return
        if (!settings.value.remoteControl) {
            reply(callId, null, "refused", "Remote control is off on this device.")
            return
        }
        val req = PerformRequest(p.str("action") ?: return, p.objAt("args"), p.str("session_id"), p.str("block_id"))
        try {
            reply(callId, performer(req), null, null)
        } catch (e: RexException) {
            reply(callId, null, e.code, e.message)
        } catch (e: Exception) {
            reply(callId, null, "internal", e.message ?: "failed")
        }
    }

    // ------------------------------------------------------------ terminals

    /** Opens (or reuses) the data stream for a terminal block. Pair with [releaseTerminal]. */
    fun acquireTerminal(sessionId: String, blockId: String): TerminalSession {
        val h = terminals.getOrPut(blockId) {
            val ts = TerminalSession(blockId, settings.value.scrollbackLines)
            lateinit var handle: TermHandle
            val stream = DataStream(
                http = http,
                baseUrl = { conn.baseUrl },
                subprotocol = DataStream.TERMINAL,
                ticket = {
                    val r = conn.callObj("data.connect", buildJsonObject {
                        put("session_id", handle.sessionId)
                        put("block_id", blockId)
                        put("data_ref_id", "terminal")
                        put("subprotocol", DataStream.TERMINAL)
                    })
                    r.str("ticket") ?: throw RexException("internal", "no ticket")
                },
                sink = ts,
                scope = scope,
                label = blockId.takeLast(6),
            )
            handle = TermHandle(ts, stream, sessionId)
            stream.start()
            handle
        }
        h.refs++
        h.release?.cancel()
        h.release = null
        return h.session
    }

    fun releaseTerminal(blockId: String) {
        val h = terminals[blockId] ?: return
        h.refs--
        if (h.refs > 0) return
        h.release = scope.launch {
            delay(45_000)
            if (h.refs <= 0) {
                terminals.remove(blockId, h)
                h.stream.close()
            }
        }
    }

    fun terminal(blockId: String): TerminalSession? = terminals[blockId]?.session

    /** Starts a terminal's stream over, with a fresh snapshot. */
    fun refreshTerminal(blockId: String) {
        terminals[blockId]?.stream?.restart()
    }

    // ------------------------------------------------------------ ownership and size

    fun owner(sessionId: String, blockId: String): String? =
        _views.value[sessionId]?.windowOfBlock(blockId)?.block(blockId)?.owner

    fun isOwned(sessionId: String, blockId: String): Boolean {
        val me = clientId ?: return false
        return owner(sessionId, blockId) == me
    }

    /** Takes ownership of blocks so they follow this device's size and colors. */
    suspend fun takeBlocks(sessionId: String, blockIds: List<String>) {
        val me = clientId ?: return
        val need = blockIds.filter { owner(sessionId, it) != me }
        if (need.isEmpty()) return
        try {
            conn.call("session.own_block", buildJsonObject {
                put("session_id", sessionId)
                put("block_ids", strings(need))
                put("mode", "take")
            })
            need.forEach { lastSize.remove(it) }
        } catch (e: Exception) {
            Log.w(TAG, "own_block failed: ${e.message}")
        }
    }

    /** Claims blocks that nobody owns yet, leaving other clients' blocks alone. */
    suspend fun requestBlocks(sessionId: String, blockIds: List<String>) {
        val need = blockIds.filter { owner(sessionId, it) == null }
        if (need.isEmpty() || clientId == null) return
        try {
            conn.call("session.own_block", buildJsonObject {
                put("session_id", sessionId)
                put("block_ids", strings(need))
                put("mode", "request")
            })
        } catch (e: Exception) {
            Log.w(TAG, "own_block request failed: ${e.message}")
        }
    }

    /** Asks the server for a terminal size. Repeated identical requests are skipped. */
    fun requestSize(sessionId: String, blockId: String, cols: Int, rows: Int, cellW: Int, cellH: Int) {
        if (cols < 2 || rows < 1) return
        val want = cols to rows
        if (lastSize[blockId] == want) return
        lastSize[blockId] = want
        conn.send("com.superlogical.terminal.resize", ControlConnection.blockArgs(sessionId, blockId, buildJsonObject {
            put("columns", cols)
            put("rows", rows)
            if (cellW in 1..65535 && cellH in 1..65535) { put("cell_width_px", cellW); put("cell_height_px", cellH) }
        }))
    }

    fun forgetSize(blockId: String) { lastSize.remove(blockId) }

    fun applyTheme(sessionId: String, blockIds: List<String>, theme: TerminalTheme) {
        for (b in blockIds) {
            conn.send("com.superlogical.terminal.set_theme", ControlConnection.blockArgs(sessionId, b, buildJsonObject {
                put("foreground", theme.hex(theme.foreground))
                put("background", theme.hex(theme.background))
                put("cursor", theme.hex(theme.cursor))
                put("palette", JsonArray((0 until 16).map { JsonPrimitive("$it=${theme.hex(theme.palette[it])}") }))
                put("scheme", if (theme.dark) "dark" else "light")
            }))
        }
        lastThemeId = theme.id
    }

    // ------------------------------------------------------------ input

    fun sendKey(sessionId: String, blockId: String?, key: RexKey, prefix: List<RexKey> = emptyList()) {
        conn.send("client.key", buildJsonObject {
            put("session_id", sessionId)
            if (blockId != null) put("block_id", blockId)
            put("key", key.toJson())
            if (prefix.isNotEmpty()) put("prefix", strings(prefix.map { it.toSpec() }))
        })
    }

    /** Sends a key straight to the block, bypassing key bindings. */
    fun sendRawKey(sessionId: String, blockId: String, key: RexKey) {
        blockEvent(sessionId, blockId, "key", key.toJson())
    }

    fun paste(sessionId: String, blockId: String, text: String) {
        blockEvent(sessionId, blockId, "paste", buildJsonObject { put("text", text) })
    }

    fun focusEvent(sessionId: String, blockId: String, focused: Boolean) {
        blockEvent(sessionId, blockId, "focus", buildJsonObject { put("action", if (focused) "in" else "out") })
    }

    fun blockEvent(sessionId: String, blockId: String, type: String, payload: JsonObject) {
        conn.send("block.event", buildJsonObject {
            put("session_id", sessionId)
            put("block_id", blockId)
            put("event", buildJsonObject { put("type", type); put("payload", payload) })
        })
    }

    fun write(sessionId: String, blockId: String, text: String) {
        conn.send("com.superlogical.terminal.write", ControlConnection.blockArgs(sessionId, blockId, buildJsonObject { put("data", text) }))
    }

    // ------------------------------------------------------------ session, window and block commands

    private fun shell(cwd: String? = null): JsonObject = buildJsonObject {
        put("block", buildJsonObject {
            put("flavor", "com.superlogical.terminal.shell")
            if (!cwd.isNullOrEmpty()) put("options", buildJsonObject { put("cwd", cwd) })
        })
    }

    suspend fun newSession(label: String? = null): String? {
        val r = conn.callObj("session.create", buildJsonObject {
            if (!label.isNullOrBlank()) put("label", label)
            put("initial_windows", JsonArray(listOf(buildJsonObject { put("layout", shell()) })))
        })
        val id = r.str("session_id") ?: return null
        if (_sessions.value.none { it.id == id }) _sessions.update { it + SessionSummary(id, label ?: "") }
        attach(id)
        return id
    }

    suspend fun newWindow(sessionId: String, cwd: String? = null): String? {
        val r = conn.callObj("session.new_window", buildJsonObject {
            put("session_id", sessionId)
            put("layout", shell(cwd))
            put("focus", true)
        })
        return r.str("window_id")
    }

    suspend fun split(sessionId: String, anchorBlockId: String?, horizontal: Boolean, after: Boolean, cwd: String? = null): String? {
        val r = conn.callObj("session.new_split", buildJsonObject {
            put("session_id", sessionId)
            if (anchorBlockId != null) put("anchor_id", anchorBlockId)
            put("direction", if (horizontal) "horizontal" else "vertical")
            put("side", if (after) "after" else "before")
            put("layout", shell(cwd))
            put("focus", true)
        })
        return r.arrAt("block_ids").firstOrNull()?.let { (it as? JsonPrimitive)?.content }
    }

    suspend fun newFloating(sessionId: String, windowId: String?) {
        conn.call("session.new_layer", buildJsonObject {
            put("session_id", sessionId)
            if (windowId != null) put("window_id", windowId)
            put("bounds", JsonArray(listOf(0.15, 0.12, 0.7, 0.7).map { JsonPrimitive(it) }))
            put("layout", shell())
            put("focus", true)
        })
    }

    suspend fun call(method: String, payload: JsonObject): JsonObject? = conn.callObj(method, payload)

    /** Set when the server refused `undoable`, for a server between the revisions we know. */
    @Volatile private var undoableRefused = false

    /**
     * Whether closes can be undone: servers at revision 9 have neither the `undoable`
     * argument nor client.undo_close, and reject arguments they don't know.
     */
    val canUndoClose: Boolean
        get() = !undoableRefused && ((state.value as? ConnState.Connected)?.apiRevision ?: 0) > 9

    /** Calls a close method, undoable when the server can undo it. */
    private suspend fun closeCall(method: String, args: JsonObject): JsonElement? {
        if (!canUndoClose) return conn.call(method, args)
        return try {
            conn.call(method, JsonObject(args + ("undoable" to JsonPrimitive(true))))
        } catch (e: RexException) {
            // A refused argument fails validation, so nothing closed: try again without it.
            if (e.code != "bad_request" || e.message?.contains("undoable") != true) throw e
            undoableRefused = true
            conn.call(method, args)
        }
    }

    suspend fun closeBlock(sessionId: String, blockId: String) = closeCall("block.close", buildJsonObject {
        put("session_id", sessionId); put("block_id", blockId)
    })

    suspend fun closeWindow(sessionId: String, windowId: String) = closeCall("session.close_window", buildJsonObject {
        put("session_id", sessionId); put("window_id", windowId)
    })

    suspend fun destroySession(sessionId: String) = closeCall("session.destroy", buildJsonObject {
        put("session_id", sessionId)
    })

    suspend fun undoClose(): JsonObject? = conn.callObj("client.undo_close", buildJsonObject {})

    fun focusBlock(sessionId: String, blockId: String) = conn.send("session.focus_block", buildJsonObject {
        put("session_id", sessionId); put("block_id", blockId)
    })

    fun focusWindow(sessionId: String, windowId: String) = conn.send("session.focus_window", buildJsonObject {
        put("session_id", sessionId); put("window_id", windowId)
    })

    fun focusDirection(sessionId: String, dir: String) = conn.send("session.focus_direction", buildJsonObject {
        put("session_id", sessionId); put("direction", dir); put("wrap", false)
    })

    fun focusNextPane(sessionId: String, forward: Boolean) =
        conn.send(if (forward) "session.focus_next_pane" else "session.focus_previous_pane", buildJsonObject { put("session_id", sessionId) })

    fun focusNextWindow(sessionId: String, forward: Boolean) =
        conn.send(if (forward) "session.focus_next_window" else "session.focus_previous_window", buildJsonObject { put("session_id", sessionId) })

    fun zoom(sessionId: String, blockId: String, on: Boolean?) = conn.send("session.zoom_block", buildJsonObject {
        put("session_id", sessionId); put("block_id", blockId)
        if (on != null) put("zoom", on)
    })

    fun renameSession(sessionId: String, label: String) = conn.send("session.set_label", buildJsonObject {
        put("session_id", sessionId); put("label", label)
    })

    fun renameWindow(sessionId: String, windowId: String, label: String) = conn.send("session.set_window_label", buildJsonObject {
        put("session_id", sessionId); put("window_id", windowId); put("label", label)
    })

    fun renameBlock(sessionId: String, blockId: String, label: String) = conn.send("session.set_block_label", buildJsonObject {
        put("session_id", sessionId); put("block_id", blockId); put("label", label)
    })

    /** Moves a window just before [beforeWindowId], or to the end when it is null. */
    fun moveWindow(sessionId: String, windowId: String, beforeWindowId: String?) = conn.send("session.move_window", buildJsonObject {
        put("session_id", sessionId); put("window_id", windowId)
        if (beforeWindowId != null) put("before_window_id", beforeWindowId)
    })

    fun resizePane(sessionId: String, horizontal: Boolean, before: String, after: String, ratio: Double) =
        conn.send("session.resize_pane", buildJsonObject {
            put("session_id", sessionId)
            put("direction", if (horizontal) "horizontal" else "vertical")
            put("before_block_id", before); put("after_block_id", after)
            put("ratio", ratio.coerceIn(0.05, 0.95))
        })

    fun swapBlocks(sessionId: String, a: String, b: String) = conn.send("session.swap_blocks", buildJsonObject {
        put("session_id", sessionId); put("block_id", a); put("other_block_id", b)
    })

    fun moveBlock(sessionId: String, blockId: String, anchor: String, horizontal: Boolean, after: Boolean) =
        conn.send("session.move_block", buildJsonObject {
            put("session_id", sessionId); put("block_id", blockId); put("anchor_block_id", anchor)
            put("direction", if (horizontal) "horizontal" else "vertical"); put("side", if (after) "after" else "before")
        })

    fun floatBlock(sessionId: String, blockId: String) = conn.send("session.float_block", buildJsonObject {
        put("session_id", sessionId); put("block_id", blockId)
        put("bounds", JsonArray(listOf(0.15, 0.12, 0.7, 0.7).map { JsonPrimitive(it) }))
    })

    fun resizeLayer(sessionId: String, layerId: String, f: Frac) = conn.send("session.resize_layer", buildJsonObject {
        put("session_id", sessionId); put("layer_id", layerId)
        put("bounds", JsonArray(listOf(f.x, f.y, f.w, f.h).map { JsonPrimitive(it) }))
    })

    fun setLayerState(sessionId: String, layerId: String, minimized: Boolean) = conn.send("session.set_layer_state", buildJsonObject {
        put("session_id", sessionId); put("layer_id", layerId); put("state", if (minimized) "minimized" else "normal")
        if (!minimized) put("focus", true)
    })

    /** Runs a server action (from the config file or a block). */
    suspend fun serverAction(name: String, args: JsonObject?, sessionId: String?, blockId: String?, origin: String) {
        val r = conn.callObj("client.action", buildJsonObject {
            put("action", name)
            if (args != null && !name.contains('.')) put("args", args) else if (args != null && args.isNotEmpty()) put("args", args)
            put("origin", origin)
            if (sessionId != null) put("session_id", sessionId)
            if (blockId != null && sessionId != null) put("block_id", blockId)
        })
        val queued = r.arrAt("client_actions").mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            (o.str("action") ?: return@mapNotNull null) to o.objAt("args")
        }
        if (queued.isNotEmpty()) _notices.tryEmit(HostNotice.ClientActions(queued, sessionId))
    }

    fun notify(text: String, error: Boolean = false) {
        _notices.tryEmit(HostNotice.Message(text, error))
    }

    companion object {
        private const val TAG = "RexHost"
    }
}
