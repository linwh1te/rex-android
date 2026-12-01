package com.tinycraft.rexandroid.model

import android.content.Context
import android.os.Build
import com.tinycraft.rexandroid.keys.Binding
import com.tinycraft.rexandroid.keys.UserKeymap
import com.tinycraft.rexandroid.protocol.RexJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID

@Serializable
data class HostConfig(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val address: String,
    val enabled: Boolean = true,
    /** The SSH password, sealed with the Android Keystore (ssh:// hosts only). */
    val secret: String? = null,
)

@Serializable
data class AppSettings(
    val clientLabel: String = Build.MODEL ?: "android",
    /** auto, light or dark. */
    val colorScheme: String = "auto",
    val lightTheme: String = "merino-light",
    val darkTheme: String = "flat-white",
    val tintWithTheme: Boolean = true,
    val fontSize: Float = 14f,
    /** recmono, jetbrains or system. */
    val fontFamily: String = "recmono",
    /** default (follow the program), block, bar or underline. */
    val cursorStyle: String = "default",
    val cursorBlink: Boolean = true,
    val forceCursorStyle: Boolean = false,
    val scrollbackLines: Int = 10_000,
    /** auto (with the on-screen keyboard), always or never. */
    val keyBar: String = "auto",
    val takeControl: Boolean = true,
    val ctrlShiftShortcuts: Boolean = true,
    val preferGeneratedTitles: Boolean = true,
    val highlightActivePane: Boolean = true,
    val remoteControl: Boolean = true,
    val vibrateOnBell: Boolean = true,
    val notifications: Boolean = true,
    val keepScreenOn: Boolean = false,
    val openKeyboardOnTap: Boolean = true,
    val showSidebar: Boolean = true,
    val lastHostId: String? = null,
    val lastSessionId: String? = null,
)

/** Persists hosts and settings in SharedPreferences as JSON. */
class SettingsStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("rex", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings

    private val _hosts = MutableStateFlow(loadHosts())
    val hosts: StateFlow<List<HostConfig>> = _hosts

    private var userKeymapHash = ""
    private val _userBindings = MutableStateFlow(loadUserBindings())
    val userBindings: StateFlow<List<Binding>> = _userBindings

    private fun loadSettings(): AppSettings = prefs.getString("settings", null)?.let {
        try { RexJson.decodeFromString(AppSettings.serializer(), it) } catch (_: Exception) { null }
    } ?: AppSettings()

    private fun loadHosts(): List<HostConfig> = prefs.getString("hosts", null)?.let {
        try { RexJson.decodeFromString(ListSerializer(HostConfig.serializer()), it) } catch (_: Exception) { null }
    } ?: emptyList()

    private fun loadUserBindings(): List<Binding> {
        val bundled = runCatching {
            context.assets.open("keymap.json").bufferedReader().use { it.readText() }
        }.getOrNull()?.let(UserKeymap::parseLayer)
        val saved = prefs.getString("synced_keymap", null)?.let(UserKeymap::parseLayer)
        val lastBundledHash = prefs.getString("bundled_keymap_hash", null)
        val chosen = when {
            bundled != null && (saved == null || (bundled.hash.isNotEmpty() && bundled.hash != lastBundledHash)) -> {
                prefs.edit()
                    .putString("bundled_keymap_hash", bundled.hash)
                    .putString("synced_keymap", UserKeymap.encodeLayer(bundled.hash, bundled.bindings))
                    .apply()
                bundled
            }
            saved != null -> saved
            bundled != null -> bundled
            else -> null
        }
        userKeymapHash = chosen?.hash ?: ""
        return chosen?.bindings ?: emptyList()
    }

    fun updateSyncedKeymap(hash: String, bindings: List<Binding>) {
        if (hash == userKeymapHash && bindings == _userBindings.value) return
        userKeymapHash = hash
        _userBindings.value = bindings
        prefs.edit().putString("synced_keymap", UserKeymap.encodeLayer(hash, bindings)).apply()
    }

    fun update(f: (AppSettings) -> AppSettings) {
        val n = f(_settings.value)
        if (n == _settings.value) return
        _settings.value = n
        prefs.edit().putString("settings", RexJson.encodeToString(AppSettings.serializer(), n)).apply()
    }

    fun saveHosts(list: List<HostConfig>) {
        _hosts.value = list
        prefs.edit().putString("hosts", RexJson.encodeToString(ListSerializer(HostConfig.serializer()), list)).apply()
    }

    fun upsertHost(h: HostConfig) {
        val list = _hosts.value.toMutableList()
        val i = list.indexOfFirst { it.id == h.id }
        if (i >= 0) list[i] = h else list.add(h)
        saveHosts(list)
    }

    /** Move a host to the current position of another host, without changing either configuration. */
    fun moveHost(id: String, targetId: String): Boolean {
        val current = _hosts.value
        val reordered = moveHost(current, id, targetId)
        if (reordered === current) return false
        saveHosts(reordered)
        return true
    }

    fun removeHost(id: String) = saveHosts(_hosts.value.filter { it.id != id })
}

internal fun moveHost(hosts: List<HostConfig>, id: String, targetId: String): List<HostConfig> {
    val from = hosts.indexOfFirst { it.id == id }
    val to = hosts.indexOfFirst { it.id == targetId }
    if (from < 0 || to < 0 || from == to) return hosts
    return hosts.toMutableList().apply { add(to, removeAt(from)) }
}
