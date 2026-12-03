package com.tinycraft.rexandroid.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tinycraft.rexandroid.BuildConfigInfo
import com.tinycraft.rexandroid.keys.AndroidKeys
import com.tinycraft.rexandroid.keys.Binding
import com.tinycraft.rexandroid.keys.KeyCodes
import com.tinycraft.rexandroid.keys.KeyMatch
import com.tinycraft.rexandroid.keys.KeyMatcher
import com.tinycraft.rexandroid.keys.KeySpec
import com.tinycraft.rexandroid.keys.Mods
import com.tinycraft.rexandroid.keys.RexKey
import com.tinycraft.rexandroid.model.AppSettings
import com.tinycraft.rexandroid.model.HostConfig
import com.tinycraft.rexandroid.model.HostNotice
import com.tinycraft.rexandroid.model.LayoutNode
import com.tinycraft.rexandroid.model.PerformRequest
import com.tinycraft.rexandroid.model.PrefsSeenLedger
import com.tinycraft.rexandroid.model.RexHost
import com.tinycraft.rexandroid.model.SessionView
import com.tinycraft.rexandroid.model.SettingsStore
import com.tinycraft.rexandroid.model.SplitNode
import com.tinycraft.rexandroid.model.WindowView
import com.tinycraft.rexandroid.protocol.ClientInfo
import com.tinycraft.rexandroid.protocol.ConnState
import com.tinycraft.rexandroid.protocol.RexException
import com.tinycraft.rexandroid.protocol.SecretBox
import com.tinycraft.rexandroid.protocol.SshKeys
import com.tinycraft.rexandroid.protocol.SshTarget
import com.tinycraft.rexandroid.protocol.SshTunnel
import com.tinycraft.rexandroid.protocol.int
import com.tinycraft.rexandroid.protocol.str
import com.tinycraft.rexandroid.terminal.MouseTracking
import com.tinycraft.rexandroid.ui.terminal.TerminalView
import com.tinycraft.rexandroid.ui.terminal.TerminalViewClient
import com.tinycraft.rexandroid.ui.theme.TerminalTheme
import com.tinycraft.rexandroid.ui.theme.ThemeRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit

/** One action this app performs itself, shown in the command palette and bindable by name. */
class ClientAction(
    val name: String,
    val title: String,
    val category: String,
    val keywords: String = "",
    val hidden: Boolean = false,
    val run: AppController.(args: JsonObject?) -> Unit,
)

/** Where a terminal view sits: which host, session and block it shows. */
data class PaneRef(val hostId: String, val sessionId: String, val blockId: String)

sealed class Dialog {
    data class EditHost(val host: HostConfig?) : Dialog()
    data class Rename(val title: String, val initial: String, val onDone: (String) -> Unit) : Dialog()
    data class Confirm(val title: String, val message: String, val confirm: String, val onConfirm: () -> Unit) : Dialog()
}

enum class Overlay { NONE, PALETTE, SESSIONS, TABS }

class AppController(app: Application) : AndroidViewModel(app) {
    val store = SettingsStore(app)
    val settings: StateFlow<AppSettings> = store.settings
    val hostConfigs: StateFlow<List<HostConfig>> = store.hosts

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val _hosts = MutableStateFlow<Map<String, RexHost>>(emptyMap())
    val hosts: StateFlow<Map<String, RexHost>> = _hosts

    val currentHostId = MutableStateFlow<String?>(settings.value.lastHostId)
    val currentSessionId = MutableStateFlow<String?>(settings.value.lastSessionId)

    val overlay = MutableStateFlow(Overlay.NONE)
    val settingsOpen = MutableStateFlow(false)
    val dialog = MutableStateFlow<Dialog?>(null)
    val stickyMods = MutableStateFlow(0)
    val pendingKeys = MutableStateFlow("")
    val softKeyboardVisible = MutableStateFlow(false)

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val toasts: SharedFlow<String> = _toasts

    val systemDark = MutableStateFlow(true)

    /** Whether the app is on screen, so the window it shows counts as seen. */
    val appVisible = MutableStateFlow(false)

    val theme: StateFlow<TerminalTheme> = combine(settings, systemDark) { s, sys ->
        val dark = when (s.colorScheme) { "light" -> false; "dark" -> true; else -> sys }
        ThemeRepository.find(app, if (dark) s.darkTheme else s.lightTheme, dark)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ThemeRepository.find(app, settings.value.darkTheme, true))

    private val views = HashMap<String, WeakReference<TerminalView>>()
    private var matcherHost: RexHost? = null
    private var matcherBindings: List<Binding>? = null
    private var matcher: KeyMatcher? = null

    private val clientInfo = ClientInfo(
        name = "Rex Android",
        version = BuildConfigInfo.VERSION,
        label = settings.value.clientLabel,
        kind = "app",
        platform = "other",
    )

    // ------------------------------------------------------------ hosts

    private fun syncHosts(configs: List<HostConfig>) {
        val cur = _hosts.value.toMutableMap()
        for (id in cur.keys.toList()) {
            val cfg = configs.firstOrNull { it.id == id }
            if (cfg == null || !cfg.enabled || cfg.address != cur[id]!!.config.address || cfg.secret != cur[id]!!.config.secret) {
                cur.remove(id)?.stop()
            }
        }
        for (cfg in configs) {
            if (!cfg.enabled || cur.containsKey(cfg.id)) continue
            val host = try {
                val target = SshTarget.parse(cfg.address)
                val tunnel = target?.let { t -> SshTunnel(t, sshKeys) { cfg.secret?.let { SecretBox.open(it) } } }
                val client = if (tunnel != null) sshClient(tunnel) else http
                RexHost(cfg, client, viewModelScope, clientInfo, settings, store.userBindings, store::updateSyncedKeymap, ::actionDecls, ::performRemote, tunnel, seenLedger)
            } catch (e: Exception) {
                Log.e(TAG, "can't set up host ${cfg.label}", e)
                toast("${cfg.label}: ${e.message}")
                continue
            }
            cur[cfg.id] = host
            host.start()
            viewModelScope.launch { host.notices.collect { onNotice(host, it) } }
            viewModelScope.launch {
                host.sessions.collect { list ->
                    // Pick a session to show once the first host has some.
                    if (currentSessionId.value == null || (currentHostId.value == host.config.id && list.none { it.id == currentSessionId.value })) {
                        if (currentHostId.value == null || currentHostId.value == host.config.id) {
                            list.firstOrNull()?.let { select(host.config.id, it.id) }
                        }
                    }
                }
            }
        }
        _hosts.value = cur
        if (currentHostId.value == null || !cur.containsKey(currentHostId.value)) {
            currentHostId.value = cur.keys.firstOrNull()
        }
    }

    fun host(id: String? = currentHostId.value): RexHost? = id?.let { _hosts.value[it] }

    // Lazy: hosts restored during init need it before this line would run.
    val sshKeys by lazy { SshKeys(getApplication()) }
    private val seenLedger by lazy { PrefsSeenLedger(getApplication()) }

    /** An HTTP client whose connections are SSH channels to the host's Rex server. */
    fun sshClient(tunnel: SshTunnel): OkHttpClient = http.newBuilder()
        .socketFactory(tunnel.socketFactory)
        .dns(object : okhttp3.Dns { override fun lookup(hostname: String) = listOf(java.net.InetAddress.getLoopbackAddress()) })
        .proxy(java.net.Proxy.NO_PROXY)
        .build()

    fun saveHost(h: HostConfig) {
        store.upsertHost(h)
        if (currentHostId.value == null) currentHostId.value = h.id
    }

    fun removeHost(id: String) {
        store.removeHost(id)
        if (currentHostId.value == id) { currentHostId.value = null; currentSessionId.value = null }
    }

    fun reconnectAll() = _hosts.value.values.forEach { it.conn.reconnectNow() }

    fun refreshKeymaps() = _hosts.value.values.forEach { h -> viewModelScope.launch { h.fetchKeymap() } }

    // ------------------------------------------------------------ selection

    fun select(hostId: String, sessionId: String?) {
        if (currentHostId.value != hostId || currentSessionId.value != sessionId) {
            matcher?.reset()
            pendingKeys.value = ""
        }
        currentHostId.value = hostId
        currentSessionId.value = sessionId
        store.update { it.copy(lastHostId = hostId, lastSessionId = sessionId) }
    }

    fun currentView(): SessionView? {
        val h = host() ?: return null
        return h.views.value[currentSessionId.value ?: return null]
    }

    fun currentWindow(): WindowView? = currentView()?.activeWindow

    fun focusedBlockId(): String? = currentWindow()?.let { w -> w.focusedBlockId ?: w.allBlocks.firstOrNull()?.id }

    fun focusedView(): TerminalView? = focusedBlockId()?.let { views[it]?.get() }

    fun registerView(blockId: String, v: TerminalView) { views[blockId] = WeakReference(v) }
    fun unregisterView(blockId: String, v: TerminalView) { if (views[blockId]?.get() === v) views.remove(blockId) }

    fun selectWindow(windowId: String) {
        val h = host() ?: return
        val sid = currentSessionId.value ?: return
        matcher?.reset()
        pendingKeys.value = ""
        h.focusWindow(sid, windowId)
        takeControlOfWindow(h, sid, currentView()?.window(windowId))
    }

    fun focusPane(blockId: String) {
        val h = host() ?: return
        val sid = currentSessionId.value ?: return
        if (focusedBlockId() != blockId) h.focusBlock(sid, blockId)
        h.clearAttention(blockId)
    }

    // ------------------------------------------------------------ ownership

    private val tookAt = HashMap<String, Long>()

    /** Takes the window's blocks so they size to this screen, if the setting allows. */
    fun takeControlOfWindow(h: RexHost, sessionId: String, w: WindowView?) {
        if (!settings.value.takeControl || w == null) return
        val me = h.clientId ?: return
        val ids = w.allBlocks.filter { it.isTerminal && it.owner != me }.map { it.id }
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        if (ids.all { now - (tookAt[it] ?: 0) < 1500 }) return
        ids.forEach { tookAt[it] = now }
        viewModelScope.launch {
            h.takeBlocks(sessionId, ids)
            h.applyTheme(sessionId, ids, theme.value)
            ids.forEach { id -> views[id]?.get()?.let { v -> h.forgetSize(id); v.reportGrid() } }
        }
    }

    private fun reapplyTheme() {
        for (h in _hosts.value.values) {
            val me = h.clientId ?: continue
            for ((sid, v) in h.views.value) {
                val owned = v.windows.flatMap { it.allBlocks }.filter { it.isTerminal && it.owner == me }.map { it.id }
                if (owned.isNotEmpty()) h.applyTheme(sid, owned, theme.value)
            }
        }
    }

    // ------------------------------------------------------------ keyboard

    private fun matcherFor(h: RexHost): KeyMatcher {
        val b = h.bindings.value
        if (matcher == null || matcherHost !== h || matcherBindings !== b) {
            matcherHost = h
            matcherBindings = b
            matcher = KeyMatcher(b) { name -> canPerform(h, name) }
        }
        return matcher!!
    }

    private fun canPerform(h: RexHost, name: String): Boolean =
        name == "client.key.forward" || actionsByName.containsKey(name) ||
            h.serverActions.value.any { it.name == name } || name.startsWith("com.superlogical.") ||
            (!h.keymapLoaded && !name.contains('.'))

    fun handleKey(ref: PaneRef, view: TerminalView, event: KeyEvent, action: String): Boolean {
        val h = host(ref.hostId) ?: return false
        var key = AndroidKeys.convert(event, action)
        val sticky = stickyMods.value
        if (sticky != 0 && action != "release" && !key.isModifierOnly) {
            key = applySticky(key, sticky)
            stickyMods.value = 0
        }
        val term = view.session?.terminal
        val kitty = term?.kittyKeyboardFlags ?: 0
        if (action == "release") {
            // Releases only matter to programs that asked for them (Kitty keyboard flag 2).
            if (kitty and 2 != 0) h.sendKey(ref.sessionId, ref.blockId, key)
            return true
        }
        if (key.isModifierOnly) {
            if (kitty and 8 != 0) h.sendKey(ref.sessionId, ref.blockId, key)
            return true
        }
        if (action == "press") ensureControl(ref)
        val m = matcherFor(h)
        val r0 = m.offer(key)
        if (Log.isLoggable(KEY_TAG, Log.DEBUG)) Log.d(KEY_TAG, "key ${key.toSpec()} code=${key.code} mods=${key.mods} text='${key.text}' -> $r0")
        return when (val r = r0) {
            is KeyMatch.Run -> {
                pendingKeys.value = ""
                val b = r.binding
                if (b.action == "client.key.forward") h.sendKey(ref.sessionId, ref.blockId, key, r.prefix)
                else perform(b.action, b.args, origin = "key")
                true
            }
            KeyMatch.Pending -> {
                pendingKeys.value = m.pendingKeys.joinToString(" ") { it.toSpec() } + " …"
                true
            }
            KeyMatch.Abandoned -> {
                pendingKeys.value = ""
                h.sendKey(ref.sessionId, ref.blockId, key)
                true
            }
            KeyMatch.None -> {
                if (key.code == "unidentified" && key.text.isEmpty()) return false
                h.sendKey(ref.sessionId, ref.blockId, key)
                true
            }
        }
    }

    private fun applySticky(key: RexKey, sticky: Int): RexKey {
        val text = if (sticky and (Mods.CTRL or Mods.ALT or Mods.SUPER) != 0) "" else key.text
        return key.copy(mods = key.mods or sticky, text = text, consumedMods = key.consumedMods and sticky.inv())
    }

    /** Text from the on-screen keyboard or an input method. */
    fun handleText(ref: PaneRef, text: String) {
        val h = host(ref.hostId) ?: return
        ensureControl(ref)
        val single = text.codePointCount(0, text.length) == 1
        if (Log.isLoggable(KEY_TAG, Log.DEBUG)) Log.d(KEY_TAG, "text '$text' pending=${matcherFor(h).pendingKeys.size}")
        val sticky = stickyMods.value
        val m = matcherFor(h)
        // A single character may finish a key sequence (ctrl+a then %) or carry sticky modifiers.
        if (single && (sticky != 0 || m.pendingKeys.isNotEmpty() || h.bindings.value.any { it.keys.size == 1 && it.keys[0].mods == 0 })) {
            stickyMods.value = 0
            val key = KeyCodes.keyForTypedChar(text.codePointAt(0), sticky)
            when (val r = m.offer(key)) {
                is KeyMatch.Run -> {
                    pendingKeys.value = ""
                    if (r.binding.action == "client.key.forward") h.sendKey(ref.sessionId, ref.blockId, key, r.prefix)
                    else perform(r.binding.action, r.binding.args, "key")
                }
                KeyMatch.Pending -> pendingKeys.value = m.pendingKeys.joinToString(" ") { it.toSpec() } + " …"
                else -> {
                    pendingKeys.value = ""
                    h.sendKey(ref.sessionId, ref.blockId, if (sticky != 0) key else RexKey("unidentified", 0, 0, text, 0))
                }
            }
            return
        }
        if (text.length > 256) {
            h.write(ref.sessionId, ref.blockId, text)
            return
        }
        h.sendKey(ref.sessionId, ref.blockId, RexKey("unidentified", 0, 0, text, 0))
    }

    fun handleSoftKey(ref: PaneRef, keyCode: Int) {
        val h = host(ref.hostId) ?: return
        val code = when (keyCode) {
            KeyEvent.KEYCODE_DEL -> "backspace"
            KeyEvent.KEYCODE_FORWARD_DEL -> "delete"
            KeyEvent.KEYCODE_ENTER -> "enter"
            else -> return
        }
        val sticky = stickyMods.value
        stickyMods.value = 0
        h.sendKey(ref.sessionId, ref.blockId, RexKey(code, sticky))
    }

    /** Sends a key described like a binding key, such as "ctrl+c" or "escape", to the focused pane. */
    fun sendKeySpec(spec: String) {
        val ref = focusedRef() ?: return
        val h = host(ref.hostId) ?: return
        val k = KeySpec.parse(spec)?.toKey() ?: return
        val sticky = stickyMods.value
        stickyMods.value = 0
        h.sendRawKey(ref.sessionId, ref.blockId, if (sticky != 0) k.copy(mods = k.mods or sticky, text = if (sticky and (Mods.CTRL or Mods.ALT) != 0) "" else k.text) else k)
    }

    fun toggleSticky(mod: Int) { stickyMods.value = stickyMods.value xor mod }

    fun focusedRef(): PaneRef? {
        val hid = currentHostId.value ?: return null
        val sid = currentSessionId.value ?: return null
        val bid = focusedBlockId() ?: return null
        return PaneRef(hid, sid, bid)
    }

    private fun ensureControl(ref: PaneRef) {
        val h = host(ref.hostId) ?: return
        if (!settings.value.takeControl) return
        val me = h.clientId ?: return
        val w = h.views.value[ref.sessionId]?.windowOfBlock(ref.blockId) ?: return
        if (w.allBlocks.any { it.isTerminal && it.owner != me }) takeControlOfWindow(h, ref.sessionId, w)
    }

    // ------------------------------------------------------------ terminal view callbacks

    fun viewClient(ref: PaneRef): TerminalViewClient = object : TerminalViewClient {
        override fun onKey(view: TerminalView, event: KeyEvent, action: String) = handleKey(ref, view, event, action)
        override fun onText(view: TerminalView, text: String) = handleText(ref, text)
        override fun onSoftKey(view: TerminalView, keyCode: Int) = handleSoftKey(ref, keyCode)

        override fun onGridSize(view: TerminalView, cols: Int, rows: Int, cellW: Int, cellH: Int) {
            val h = host(ref.hostId) ?: return
            if (h.isOwned(ref.sessionId, ref.blockId)) h.requestSize(ref.sessionId, ref.blockId, cols, rows, cellW, cellH)
        }

        override fun onTapped(view: TerminalView) {
            focusPane(ref.blockId)
            ensureControl(ref)
        }

        override fun onMouse(view: TerminalView, action: String, button: String?, buttons: Set<String>, col: Int, row: Int, px: Int, py: Int, mods: Int) {
            val h = host(ref.hostId) ?: return
            if (view.session?.terminal?.mouseTracking == MouseTracking.NONE) return
            h.blockEvent(ref.sessionId, ref.blockId, "mouse", buildJsonObject {
                put("action", action)
                if (button != null) put("button", button)
                if (buttons.isNotEmpty()) put("buttons", buildJsonObject { buttons.forEach { put(it, true) } }) else put("buttons", JsonNull)
                put("x", col); put("y", row)
                put("pixel", buildJsonObject { put("x", px); put("y", py) })
                put("mods", Mods.toWire(mods))
            })
        }

        override fun onWheel(view: TerminalView, dx: Double, dy: Double, mode: String, col: Int, row: Int, mods: Int) {
            val h = host(ref.hostId) ?: return
            h.blockEvent(ref.sessionId, ref.blockId, "wheel", buildJsonObject {
                put("delta_x", dx); put("delta_y", dy); put("delta_z", 0.0); put("delta_mode", mode)
                put("x", col); put("y", row)
                put("mods", Mods.toWire(mods))
            })
        }

        override fun onCopy(view: TerminalView, text: String) = copyToClipboard(text)
        override fun onPasteRequest(view: TerminalView) = pasteInto(ref)

        override fun onFocusChanged(view: TerminalView, focused: Boolean) {
            val h = host(ref.hostId) ?: return
            if (view.session?.terminal?.isMode(com.tinycraft.rexandroid.terminal.Mode.FOCUS_EVENT) == true) {
                h.focusEvent(ref.sessionId, ref.blockId, focused)
            }
        }

        override fun onFontScale(view: TerminalView, factor: Float) {
            store.update { it.copy(fontSize = (it.fontSize * factor).coerceIn(7f, 40f)) }
        }
    }

    // ------------------------------------------------------------ clipboard

    fun copyToClipboard(text: String) {
        val cm = getApplication<Application>().getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Rex", text))
    }

    fun clipboardText(): String? {
        val cm = getApplication<Application>().getSystemService(ClipboardManager::class.java) ?: return null
        return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(getApplication())?.toString()
    }

    fun pasteInto(ref: PaneRef? = focusedRef()) {
        val r = ref ?: return
        val text = clipboardText() ?: return
        if (text.isEmpty()) return
        ensureControl(r)
        host(r.hostId)?.paste(r.sessionId, r.blockId, text)
    }

    // ------------------------------------------------------------ notices

    private fun onNotice(h: RexHost, n: HostNotice) {
        val ctx = getApplication<Application>()
        when (n) {
            is HostNotice.Bell -> if (settings.value.vibrateOnBell && n.blockId == focusedBlockId()) {
                ctx.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            }
            is HostNotice.Notification -> if (settings.value.notifications) Notifier.show(ctx, h, n)
            is HostNotice.Clipboard -> copyToClipboard(n.text)
            is HostNotice.OpenUrl -> openUrl(n.url)
            is HostNotice.Message -> toast(n.text)
            is HostNotice.ClientActions -> n.actions.forEach { (a, args) -> perform(a, args, "api") }
        }
    }

    fun openUrl(url: String) {
        try {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            getApplication<Application>().startActivity(i)
        } catch (e: Exception) {
            toast("Can't open $url")
        }
    }

    fun toast(text: String) {
        if (!_toasts.tryEmit(text)) Toast.makeText(getApplication(), text, Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------ actions

    private fun launchCall(what: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try { block() } catch (e: RexException) {
                toast("$what: ${e.message}")
            } catch (e: Exception) {
                Log.w(TAG, "$what failed", e)
                toast("$what: ${e.message}")
            }
        }
    }

    private fun withSession(f: (RexHost, String) -> Unit) {
        val h = host() ?: return toast("No server connected. Add one in Settings.")
        val sid = currentSessionId.value ?: return toast("No session selected.")
        f(h, sid)
    }

    private fun withPane(f: (RexHost, String, String) -> Unit) {
        withSession { h, sid -> focusedBlockId()?.let { f(h, sid, it) } }
    }

    fun newSession() {
        val h = host() ?: return toast("No server connected. Add one in Settings.")
        launchCall("New session") {
            val id = h.newSession()
            if (id != null) select(h.config.id, id)
        }
    }

    fun newTab() = withSession { h, sid ->
        val cwd = focusedBlockId()?.let { h.meta.value[it]?.pwd }?.let(::pathOf)
        launchCall("New tab") { h.newWindow(sid, cwd) }
    }

    private fun pathOf(pwd: String): String? {
        if (pwd.isEmpty()) return null
        if (!pwd.startsWith("file://")) return pwd
        val rest = pwd.removePrefix("file://")
        val p = rest.substring(rest.indexOf('/').coerceAtLeast(0))
        return try { java.net.URLDecoder.decode(p, "UTF-8") } catch (_: Exception) { p }
    }

    fun split(direction: String) = withPane { h, sid, bid ->
        val horizontal = direction == "left" || direction == "right"
        val after = direction == "right" || direction == "down"
        val cwd = h.meta.value[bid]?.pwd?.let(::pathOf)
        launchCall("Split") { h.split(sid, bid, horizontal, after, cwd) }
    }

    fun splitAuto() {
        val v = focusedView()
        val wide = v == null || v.width >= v.height * 1.2
        split(if (wide) "right" else "down")
    }

    fun closePane(blockId: String? = null) = withSession { h, sid ->
        val bid = blockId ?: focusedBlockId() ?: return@withSession
        launchCall("Close pane") { h.closeBlock(sid, bid) }
    }

    fun closeTab(windowId: String? = null) = withSession { h, sid ->
        val wid = windowId ?: currentWindow()?.id ?: return@withSession
        launchCall("Close tab") { h.closeWindow(sid, wid) }
    }

    fun closeSession(sessionId: String? = null) {
        val h = host() ?: return
        val sid = sessionId ?: currentSessionId.value ?: return
        val label = h.sessions.value.firstOrNull { it.id == sid }?.label ?: "this session"
        dialog.value = Dialog.Confirm("Close Session", "Close \"$label\" and every terminal in it?", "Close") {
            launchCall("Close session") {
                h.destroySession(sid)
                if (currentSessionId.value == sid) {
                    currentSessionId.value = h.sessions.value.firstOrNull { it.id != sid }?.id
                }
            }
        }
    }

    fun renameSession(sessionId: String? = null) {
        val h = host() ?: return
        val sid = sessionId ?: currentSessionId.value ?: return
        val cur = h.sessions.value.firstOrNull { it.id == sid }?.label ?: ""
        dialog.value = Dialog.Rename("Rename Session", cur) { h.renameSession(sid, it) }
    }

    fun renameTab(windowId: String? = null) = withSession { h, sid ->
        val w = currentView()?.window(windowId ?: currentWindow()?.id) ?: return@withSession
        dialog.value = Dialog.Rename("Rename Tab", if (w.hasDefaultLabel) "" else w.label) { h.renameWindow(sid, w.id, it) }
    }

    fun renamePane(blockId: String? = null) = withSession { h, sid ->
        val bid = blockId ?: focusedBlockId() ?: return@withSession
        val b = currentView()?.windowOfBlock(bid)?.block(bid) ?: return@withSession
        dialog.value = Dialog.Rename("Rename Pane", b.label) { h.renameBlock(sid, bid, it) }
    }

    fun gotoTab(index: Int) {
        val v = currentView() ?: return
        val w = if (index >= 9 && v.windows.size > 9) v.windows.last() else v.windows.getOrNull(index - 1) ?: return
        selectWindow(w.id)
    }

    fun cycleTab(forward: Boolean) = withSession { h, sid -> h.focusNextWindow(sid, forward) }

    fun moveTab(forward: Boolean) = withSession { h, sid ->
        val v = currentView() ?: return@withSession
        val w = v.activeWindow ?: return@withSession
        val i = v.windows.indexOf(w)
        if (forward) {
            if (i >= v.windows.size - 1) return@withSession
            h.moveWindow(sid, w.id, v.windows.getOrNull(i + 2)?.id)
        } else {
            if (i <= 0) return@withSession
            h.moveWindow(sid, w.id, v.windows[i - 1].id)
        }
    }

    fun cycleSession(forward: Boolean) {
        val h = host() ?: return
        val list = h.sessions.value
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.id == currentSessionId.value }
        val n = if (i < 0) 0 else (i + if (forward) 1 else -1 + list.size) % list.size
        select(h.config.id, list[n].id)
    }

    fun zoomPane() = withPane { h, sid, bid -> h.zoom(sid, bid, null) }

    fun focusDirection(dir: String) = withSession { h, sid -> h.focusDirection(sid, dir) }

    fun movePane(dir: String) = withPane { h, sid, bid ->
        val w = currentWindow() ?: return@withPane
        val target = neighbor(w, bid, dir) ?: return@withPane
        h.swapBlocks(sid, bid, target)
    }

    /** The nearest block from [blockId] in a direction, by layout geometry. */
    private fun neighbor(w: WindowView, blockId: String, dir: String): String? {
        val layout = w.tiled?.layout ?: return null
        val rects = HashMap<String, com.tinycraft.rexandroid.model.Frac>()
        fun walk(n: LayoutNode) { n.blockId?.let { rects[it] = n.rect }; n.split?.let { walk(it.before); walk(it.after) } }
        walk(layout)
        val r = rects[blockId] ?: return null
        val cx = r.x + r.w / 2; val cy = r.y + r.h / 2
        return rects.filter { it.key != blockId }.filter { (_, o) ->
            when (dir) {
                "left" -> o.x + o.w <= r.x + 1e-6
                "right" -> o.x >= r.x + r.w - 1e-6
                "up" -> o.y + o.h <= r.y + 1e-6
                else -> o.y >= r.y + r.h - 1e-6
            }
        }.minByOrNull { (_, o) -> val ox = o.x + o.w / 2 - cx; val oy = o.y + o.h / 2 - cy; ox * ox + oy * oy }?.key
    }

    /** Moves the border of the focused pane's innermost split in [dir] by [amount] cells. */
    fun resizePane(dir: String, amount: Int) = withPane { h, sid, bid ->
        val layout = currentWindow()?.tiled?.layout ?: return@withPane
        val horizontal = dir == "left" || dir == "right"
        val s = innermostSplit(layout, bid, horizontal) ?: return@withPane
        val rect = rectOf(layout, bid) ?: return@withPane
        val v = views[bid]?.get()
        val cellPx = (if (horizontal) v?.renderer?.cellWidth else v?.renderer?.cellHeight) ?: return@withPane
        val panePx = (if (horizontal) v?.width else v?.height)?.toDouble()?.takeIf { it > 0 } ?: return@withPane
        val windowPx = panePx / (if (horizontal) rect.w else rect.h).coerceAtLeast(0.01)
        val splitPx = windowPx * (if (horizontal) s.before.rect.w + s.after.rect.w else s.before.rect.h + s.after.rect.h)
        val delta = (amount * cellPx / splitPx.coerceAtLeast(1.0)).coerceAtMost(0.5)
        val ratio = s.ratio + if (dir == "right" || dir == "down") delta else -delta
        h.resizePane(sid, horizontal, s.before.blocks().first(), s.after.blocks().first(), ratio)
    }

    private fun innermostSplit(n: LayoutNode, bid: String, horizontal: Boolean): SplitNode? {
        val s = n.split ?: return null
        val side = if (s.before.blocks().contains(bid)) s.before else if (s.after.blocks().contains(bid)) s.after else return null
        return innermostSplit(side, bid, horizontal) ?: if (s.horizontal == horizontal) s else null
    }

    private fun rectOf(n: LayoutNode, bid: String): com.tinycraft.rexandroid.model.Frac? {
        if (n.blockId == bid) return n.rect
        val s = n.split ?: return null
        return rectOf(s.before, bid) ?: rectOf(s.after, bid)
    }

    fun balance() = withSession { h, sid ->
        val layout = currentWindow()?.tiled?.layout ?: return@withSession
        fun count(n: LayoutNode, horizontal: Boolean): Int =
            n.split?.let { if (it.horizontal == horizontal) count(it.before, horizontal) + count(it.after, horizontal) else 1 } ?: 1
        for (s in layout.splits()) {
            val a = count(s.before, s.horizontal).toDouble()
            val b = count(s.after, s.horizontal).toDouble()
            h.resizePane(sid, s.horizontal, s.before.blocks().first(), s.after.blocks().first(), a / (a + b))
        }
    }

    fun closeOtherPanes() = withPane { h, sid, bid ->
        val others = currentWindow()?.allBlocks?.map { it.id }?.filter { it != bid } ?: return@withPane
        launchCall("Close panes") { others.forEach { h.closeBlock(sid, it) } }
    }

    fun closeOtherTabs() = withSession { h, sid ->
        val v = currentView() ?: return@withSession
        val keep = v.activeWindow?.id
        launchCall("Close tabs") { v.windows.filter { it.id != keep }.forEach { h.closeWindow(sid, it.id) } }
    }

    fun moveToNewTab() = withPane { h, sid, bid ->
        launchCall("Move pane") {
            val wid = h.newWindow(sid) ?: return@launchCall
            val v = h.views.value[sid]
            val placeholder = v?.window(wid)?.allBlocks?.firstOrNull()?.id
            if (placeholder != null) {
                h.moveBlock(sid, bid, placeholder, true, true)
                h.closeBlock(sid, placeholder)
            }
        }
    }

    fun undoClose() {
        val h = host() ?: return
        if (!h.canUndoClose) return toast("Undo Close needs a newer Rex on ${h.config.label}.")
        launchCall("Undo close") {
            val r = h.undoClose() ?: return@launchCall
            r.str("session_id")?.let { select(h.config.id, it) }
        }
    }

    fun copySelection() {
        val v = focusedView() ?: return
        v.selectedText()?.let { copyToClipboard(it); v.clearSelection() }
    }

    fun refreshTerminal() = withPane { h, _, bid -> h.refreshTerminal(bid) }

    fun runServerAction(name: String, args: JsonObject?, origin: String) {
        val h = host() ?: return
        val sid = currentSessionId.value
        launchCall(name) { h.serverAction(name, args, sid, if (name.startsWith("com.")) focusedBlockId() else null, origin) }
    }

    fun changeFont(delta: Float?) {
        store.update { it.copy(fontSize = if (delta == null) 14f else (it.fontSize + delta).coerceIn(7f, 40f)) }
    }

    val actions: List<ClientAction> = listOf(
        ClientAction("client.palette.toggle", "Command Palette…", "App", "commands") { overlay.value = if (overlay.value == Overlay.PALETTE) Overlay.NONE else Overlay.PALETTE },
        ClientAction("client.settings", "Settings…", "App", "preferences") { settingsOpen.value = true },
        ClientAction("client.version.copy", "Copy Version Info", "App") {
            copyToClipboard("Rex Android ${BuildConfigInfo.VERSION}; server ${host()?.serverVersion ?: "?"}"); toast("Copied version info")
        },
        ClientAction("client.url.open", "Open URL", "App", hidden = true) { a -> a.str("url")?.let { openUrl(it) } },
        ClientAction("client.sidebar.toggle", "Toggle Sidebar", "View") { store.update { it.copy(showSidebar = !it.showSidebar) } },
        ClientAction("client.sidebar.activity.toggle", "Toggle Activity", "View") { store.update { it.copy(showSidebar = true) } },
        ClientAction("client.font.increase", "Increase Font Size", "View", "zoom bigger") { changeFont(1f) },
        ClientAction("client.font.decrease", "Decrease Font Size", "View", "zoom smaller") { changeFont(-1f) },
        ClientAction("client.font.reset", "Reset Font Size", "View") { changeFont(null) },
        ClientAction("client.theme.change", "Change Theme…", "View", "colors palette") { settingsOpen.value = true },
        ClientAction("client.appearance.switch_mode", "Switch Appearance Mode", "View", "dark light") {
            store.update { s -> s.copy(colorScheme = when (s.colorScheme) { "auto" -> if (systemDark.value) "light" else "dark"; "dark" -> "light"; else -> "dark" }) }
        },
        ClientAction("client.keyboard.show", "Show Keyboard", "View") { focusedView()?.showKeyboard() },
        ClientAction("client.keyboard.hide", "Hide Keyboard", "View") { focusedView()?.hideKeyboard() },
        ClientAction("client.window.new", "New Window", "Window", hidden = true) { newSession() },
        ClientAction("client.window.close", "Close Window", "Window", hidden = true) { currentSessionId.value = null },
        ClientAction("client.close", "Close", "Window", "close pane tab") {
            val w = currentWindow()
            if (w != null && w.allBlocks.size > 1) closePane() else if (w != null) closeTab() else Unit
        },
        ClientAction("session.new", "New Session", "Session") { newSession() },
        ClientAction("session.select", "Go to Session", "Session", hidden = true) { a ->
            val h = host(); val id = a.str("session_id")
            if (h != null && id != null) select(h.config.id, id)
        },
        ClientAction("session.next", "Next Session", "Session") { cycleSession(true) },
        ClientAction("session.previous", "Previous Session", "Session") { cycleSession(false) },
        ClientAction("session.rename", "Rename Session", "Session") { renameSession() },
        ClientAction("session.close", "Close Session", "Session") { closeSession() },
        ClientAction("session.refresh", "Refresh Sessions", "Session", "reconnect") { reconnectAll() },
        ClientAction("session.switch", "Change Session…", "Session", "switch go") { overlay.value = Overlay.SESSIONS },
        ClientAction("session.undo_close", "Undo Close", "Session", "reopen") { undoClose() },
        ClientAction("client.host.add", "Add Remote Host…", "Host", "server connect") { dialog.value = Dialog.EditHost(null) },
        ClientAction("client.tab.new", "New Tab", "Tab") { newTab() },
        ClientAction("client.tab.previous", "Show Previous Tab", "Tab") { cycleTab(false) },
        ClientAction("client.tab.next", "Show Next Tab", "Tab") { cycleTab(true) },
        ClientAction("client.tab.goto", "Go to Tab", "Tab", hidden = true) { a -> gotoTab(a.int("index") ?: 1) },
        ClientAction("client.tab.move.backward", "Move Tab Backward", "Tab") { moveTab(false) },
        ClientAction("client.tab.move.forward", "Move Tab Forward", "Tab") { moveTab(true) },
        ClientAction("client.tab.rename", "Rename Tab", "Tab") { renameTab() },
        ClientAction("client.tab.close", "Close Tab", "Tab") { closeTab() },
        ClientAction("client.tab.close_others", "Close Other Tabs", "Tab") { closeOtherTabs() },
        ClientAction("client.tab.switch", "Go to Tab…", "Tab", hidden = false) { overlay.value = Overlay.TABS },
        ClientAction("pane.split", "Split Pane", "Pane", hidden = true) { a -> split(a.str("direction") ?: "right") },
        ClientAction("pane.split.left", "Split Pane Left", "Pane") { split("left") },
        ClientAction("pane.split.right", "Split Pane Right", "Pane") { split("right") },
        ClientAction("pane.split.up", "Split Pane Up", "Pane") { split("up") },
        ClientAction("pane.split.down", "Split Pane Down", "Pane") { split("down") },
        ClientAction("pane.split.auto", "Split Pane Best Fit", "Pane") { splitAuto() },
        ClientAction("pane.focus_previous", "Focus Previous Pane", "Pane") { withSession { h, sid -> h.focusNextPane(sid, false) } },
        ClientAction("pane.focus_next", "Focus Next Pane", "Pane") { withSession { h, sid -> h.focusNextPane(sid, true) } },
        ClientAction("pane.focus", "Focus Pane", "Pane", hidden = true) { a -> focusDirection(a.str("direction") ?: "right") },
        ClientAction("pane.focus.left", "Focus Pane Left", "Pane") { focusDirection("left") },
        ClientAction("pane.focus.right", "Focus Pane Right", "Pane") { focusDirection("right") },
        ClientAction("pane.focus.up", "Focus Pane Up", "Pane") { focusDirection("up") },
        ClientAction("pane.focus.down", "Focus Pane Down", "Pane") { focusDirection("down") },
        ClientAction("pane.move", "Move Pane", "Pane", hidden = true) { a -> movePane(a.str("direction") ?: "right") },
        ClientAction("pane.move.left", "Move Pane Left", "Pane") { movePane("left") },
        ClientAction("pane.move.right", "Move Pane Right", "Pane") { movePane("right") },
        ClientAction("pane.move.up", "Move Pane Up", "Pane") { movePane("up") },
        ClientAction("pane.move.down", "Move Pane Down", "Pane") { movePane("down") },
        ClientAction("pane.zoom", "Zoom Pane", "Pane", "maximize") { zoomPane() },
        ClientAction("pane.move_to_new_tab", "Move Pane to New Tab", "Pane") { moveToNewTab() },
        ClientAction("pane.close", "Close Pane", "Pane") { closePane() },
        ClientAction("pane.close_others", "Close Other Panes", "Pane") { closeOtherPanes() },
        ClientAction("pane.rename", "Rename Pane", "Pane") { renamePane() },
        ClientAction("pane.balance", "Balance Splits", "Pane", "even equalize") { balance() },
        ClientAction("pane.resize", "Resize Pane", "Pane", hidden = true) { a -> resizePane(a.str("direction") ?: "right", a.int("amount") ?: 5) },
        ClientAction("pane.float", "Float Pane", "Pane") { withPane { h, sid, bid -> h.floatBlock(sid, bid) } },
        ClientAction("pane.new_floating", "New Floating Pane", "Pane") { withSession { h, sid -> launchCall("New floating pane") { h.newFloating(sid, currentWindow()?.id) } } },
        ClientAction("pane.minimize_floating", "Minimize Floating Window", "Pane") {
            withPane { h, sid, bid -> currentWindow()?.layerOf(bid)?.takeIf { it.floating }?.let { h.setLayerState(sid, it.id, true) } }
        },
        ClientAction("pane.paste", "Paste into Pane", "Pane") { pasteInto() },
        ClientAction("pane.copy", "Copy from Pane", "Pane") { copySelection() },
        ClientAction("pane.select_all", "Select All in Pane", "Pane") { focusedView()?.selectAll() },
        ClientAction("pane.send_key", "Send Key", "Pane", hidden = true) { a -> a.str("key")?.let { sendKeySpec(it) } },
        ClientAction("pane.copy_id", "Copy Block ID", "Pane") { focusedBlockId()?.let { copyToClipboard(it); toast("Copied $it") } },
        ClientAction("pane.refresh", "Reload Terminal", "Pane", "resync redraw snapshot") { refreshTerminal() },
        ClientAction("client.prompt.previous", "Jump to Previous Prompt", "Pane") { focusedView()?.jumpToPrompt(true) },
        ClientAction("client.prompt.next", "Jump to Next Prompt", "Pane") { focusedView()?.jumpToPrompt(false) },
        ClientAction("client.scroll.page_up", "Scroll Page Up", "Pane") { focusedView()?.scrollPage(true) },
        ClientAction("client.scroll.page_down", "Scroll Page Down", "Pane") { focusedView()?.scrollPage(false) },
        ClientAction("client.scroll.lines", "Scroll by Lines", "Pane", hidden = true) { a -> focusedView()?.scrollLines(-(a.int("lines") ?: a.int("amount") ?: 1)) },
        ClientAction("client.scroll.pages", "Scroll by Pages", "Pane", hidden = true) { a ->
            val p = (a?.get("pages") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toFloatOrNull() ?: 1f
            focusedView()?.scrollPage(p < 0, kotlin.math.abs(p))
        },
        ClientAction("client.scroll.top", "Scroll to Top", "Pane") { focusedView()?.scrollToTop() },
        ClientAction("client.scroll.bottom", "Scroll to Bottom", "Pane") { focusedView()?.scrollToBottom() },
        ClientAction("client.config.reload", "Reload Configuration", "App", hidden = true) {
            launchCall("Reload config") {
                val cur = host()
                cur?.call("server.config_reload", buildJsonObject {})
                for (other in _hosts.value.values) {
                    if (other !== cur && other.configExists) {
                        runCatching { other.call("server.config_reload", buildJsonObject {}) }
                    }
                }
                refreshKeymaps()
            }
        },
    )

    private val actionsByName: Map<String, ClientAction> = actions.associateBy { it.name }

    /** Performs an action by name: one of ours, or a server action. */
    fun perform(name: String, args: JsonObject?, origin: String = "palette") {
        val a = actionsByName[name]
        if (a != null) {
            try { a.run(this, args) } catch (e: Exception) { Log.w(TAG, "action $name failed", e) }
            return
        }
        runServerAction(name, args, origin)
    }

    private fun actionDecls(): JsonArray = JsonArray(actions.map { a ->
        buildJsonObject {
            put("name", a.name); put("kind", "client"); put("title", a.title); put("category", a.category)
            if (a.keywords.isNotEmpty()) put("keywords", a.keywords)
        }
    })

    private suspend fun performRemote(req: PerformRequest): JsonElement? {
        val a = actionsByName[req.action] ?: throw RexException("not_supported", "Unknown action ${req.action}")
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            if (req.sessionId != null) {
                val h = _hosts.value.values.firstOrNull { it.sessions.value.any { s -> s.id == req.sessionId } }
                if (h != null && req.action != "session.select") select(h.config.id, req.sessionId)
            }
            a.run(this@AppController, req.args)
        }
        return null
    }

    /** Key bindings, for showing next to actions in the palette. */
    fun shortcutFor(name: String): String? {
        val h = host() ?: return null
        val alias = when {
            name.startsWith("pane.split.") -> "pane.split" to name.removePrefix("pane.split.")
            name.startsWith("pane.focus.") -> "pane.focus" to name.removePrefix("pane.focus.")
            name.startsWith("pane.move.") -> "pane.move" to name.removePrefix("pane.move.")
            else -> null
        }
        val all = h.bindings.value.filter { b ->
            b.mode == null && (
                (b.action == name && b.args == null) ||
                    (alias != null && b.action == alias.first && b.args.str("direction") == alias.second)
                )
        }
        // The user's own bindings first, then the Mac-style Command ones, then anything else.
        val b = all.firstOrNull { it.source != null && it.source != "default" }
            ?: all.firstOrNull { it.rawKeys.size == 1 && it.rawKeys[0].contains("cmd") }
            ?: all.firstOrNull() ?: return null
        return b.rawKeys.joinToString(" ") { prettyKey(it) }
    }

    fun connectionSummary(h: RexHost): String = when (val s = h.state.value) {
        is ConnState.Connected -> "Connected"
        is ConnState.Connecting -> if (s.lastError != null) "Reconnecting — ${s.lastError}" else "Connecting…"
        is ConnState.Failed -> s.error
        ConnState.Idle -> "Offline"
    }

    // Declared after every property: the first collection runs right away (Main.immediate)
    // and creates hosts, which use sshKeys, actions and the rest.
    init {
        viewModelScope.launch { hostConfigs.collect { syncHosts(it) } }
        watchShownWindow()
        viewModelScope.launch {
            var lastTheme: String? = null
            theme.collect { t ->
                if (lastTheme != null && lastTheme != t.id) reapplyTheme()
                lastTheme = t.id
            }
        }
    }

    /** Clears the done, error, and bell marks of the blocks on screen, as they change. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun watchShownWindow() {
        viewModelScope.launch {
            combine(_hosts, currentHostId, currentSessionId, appVisible) { hosts, hostId, sessionId, visible ->
                if (visible && sessionId != null) hostId?.let { hosts[it] }?.let { it to sessionId } else null
            }.flatMapLatest { shown ->
                val (h, sid) = shown ?: return@flatMapLatest flowOf(null)
                combine(h.views, h.meta) { views, meta -> Triple(h, views[sid]?.activeWindow, meta) }
            }.collect { shown ->
                val (h, w, meta) = shown ?: return@collect
                w ?: return@collect
                val onScreen = w.tiledZoomedBlockId?.let { listOf(it) } ?: w.allBlocks.map { it.id }
                for (id in onScreen) {
                    val m = meta[id] ?: continue
                    if (m.bell || m.activityAt > m.seenAt) h.clearAttention(id)
                }
            }
        }
    }

    override fun onCleared() {
        _hosts.value.values.forEach { it.stop() }
        super.onCleared()
    }

    companion object {
        private const val TAG = "RexApp"
        private const val KEY_TAG = "RexKeys"

        fun prettyKey(spec: String): String {
            val parts = if (spec.endsWith("++")) spec.dropLast(2).split('+').filter { it.isNotEmpty() } + "+" else spec.split('+')
            return parts.joinToString("") { p ->
                when (p.lowercase()) {
                    "cmd", "super", "command", "meta" -> "⌘"
                    "ctrl", "control" -> "⌃"
                    "alt", "opt", "option" -> "⌥"
                    "shift" -> "⇧"
                    "enter" -> "↩"
                    "escape" -> "⎋"
                    "tab" -> "⇥"
                    "backspace" -> "⌫"
                    "left", "[arrowleft]" -> "←"
                    "right", "[arrowright]" -> "→"
                    "up", "[arrowup]" -> "↑"
                    "down", "[arrowdown]" -> "↓"
                    "pageup" -> "⇞"
                    "pagedown" -> "⇟"
                    "[bracketleft]" -> "["
                    "[bracketright]" -> "]"
                    "[comma]" -> ","
                    "[period]" -> "."
                    "[quote]" -> "'"
                    "[semicolon]" -> ";"
                    "[backslash]" -> "\\"
                    "[slash]" -> "/"
                    "[minus]" -> "-"
                    "[equal]" -> "="
                    else -> if (p.startsWith("[Digit") && p.endsWith("]")) p.removePrefix("[Digit").removeSuffix("]")
                    else if (p.startsWith("[Key") && p.endsWith("]")) p.removePrefix("[Key").removeSuffix("]")
                    else if (p.length == 1) p.uppercase() else p
                }
            }
        }
    }
}
