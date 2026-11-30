package com.tinycraft.rexandroid.model

import android.content.Context
import android.os.Build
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
    val darkTheme: String = "merino-dark",
    val tintWithTheme: Boolean = true,
    val fontSize: Float = 14f,
    /** jetbrains or system. */
    val fontFamily: String = "jetbrains",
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
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("rex", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings

    private val _hosts = MutableStateFlow(loadHosts())
    val hosts: StateFlow<List<HostConfig>> = _hosts

    private fun loadSettings(): AppSettings = prefs.getString("settings", null)?.let {
        try { RexJson.decodeFromString(AppSettings.serializer(), it) } catch (_: Exception) { null }
    } ?: AppSettings()

    private fun loadHosts(): List<HostConfig> = prefs.getString("hosts", null)?.let {
        try { RexJson.decodeFromString(ListSerializer(HostConfig.serializer()), it) } catch (_: Exception) { null }
    } ?: emptyList()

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

    fun removeHost(id: String) = saveHosts(_hosts.value.filter { it.id != id })
}
