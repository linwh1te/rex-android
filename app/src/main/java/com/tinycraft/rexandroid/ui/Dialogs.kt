package com.tinycraft.rexandroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.tinycraft.rexandroid.model.HostConfig
import com.tinycraft.rexandroid.protocol.SecretBox
import com.tinycraft.rexandroid.protocol.ServerAddress
import com.tinycraft.rexandroid.protocol.SshTarget
import com.tinycraft.rexandroid.protocol.SshTunnel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

@Composable
fun DialogHost(c: AppController) {
    val d by c.dialog.collectAsState()
    when (val dd = d) {
        null -> {}
        is com.tinycraft.rexandroid.ui.Dialog.EditHost -> HostEditor(c, dd.host)
        is com.tinycraft.rexandroid.ui.Dialog.Rename -> RenameDialog(dd.title, dd.initial, onDismiss = { c.dialog.value = null }) {
            c.dialog.value = null; dd.onDone(it)
        }
        is com.tinycraft.rexandroid.ui.Dialog.Confirm -> ConfirmDialog(dd.title, dd.message, dd.confirm, onDismiss = { c.dialog.value = null }) {
            c.dialog.value = null; dd.onConfirm()
        }
    }
}

@Composable
fun RexDialogFrame(onDismiss: () -> Unit, width: Int = 440, content: @Composable () -> Unit) {
    val colors = Rex.colors
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.widthIn(max = width.dp).fillMaxWidth().shadow(20.dp, RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
                .background(colors.raised).border(1.dp, colors.border, RoundedCornerShape(14.dp)).padding(20.dp),
        ) { content() }
    }
}

@Composable
fun RexField(
    value: TextFieldValue, onChange: (TextFieldValue) -> Unit, placeholder: String,
    modifier: Modifier = Modifier, keyboardType: KeyboardType = KeyboardType.Text, password: Boolean = false, onDone: (() -> Unit)? = null,
) {
    val colors = Rex.colors
    androidx.compose.foundation.layout.Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.control)
            .border(1.dp, colors.border, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        if (value.text.isEmpty()) Text(placeholder, color = colors.textTertiary, fontSize = 14.sp)
        BasicTextField(
            value, onChange, singleLine = true,
            textStyle = TextStyle(color = colors.text, fontSize = 14.sp),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Done, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
            visualTransformation = if (password) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Shows this app's public SSH key, to add to ~/.ssh/authorized_keys on the host. */
@Composable
fun SshKeyBox(c: AppController) {
    val colors = Rex.colors
    var key by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { key = withContext(Dispatchers.Default) { c.sshKeys.publicKey() } }
    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(8.dp)).background(colors.control)
            .border(1.dp, colors.border, RoundedCornerShape(8.dp)).padding(10.dp),
    ) {
        Row {
            Text("This app's SSH key", fontSize = 12.sp, color = colors.textSecondary, modifier = Modifier.weight(1f))
            Text(
                "Copy", fontSize = 12.sp, color = colors.accent,
                modifier = Modifier.clip(RoundedCornerShape(5.dp)).clickable { key?.let { c.copyToClipboard(it); c.toast("Copied the public key") } }.padding(horizontal = 4.dp),
            )
        }
        Text(key ?: "…", fontSize = 11.sp, color = colors.text, maxLines = 3, modifier = Modifier.padding(top = 4.dp))
        Text("Add it to ~/.ssh/authorized_keys on the host. The host needs rex on its PATH or in ~/.local/bin.", fontSize = 11.sp, color = colors.textTertiary, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
fun DialogButtons(
    cancel: String = "Cancel", confirm: String, destructive: Boolean = false, enabled: Boolean = true,
    modifier: Modifier = Modifier.fillMaxWidth(), onCancel: () -> Unit, onConfirm: () -> Unit,
) {
    val colors = Rex.colors
    Row(modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.End) {
        Text(
            cancel, color = colors.textSecondary, fontSize = 13.sp,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onCancel).padding(horizontal = 14.dp, vertical = 9.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            confirm, color = if (enabled) colors.onAccent else colors.textTertiary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(8.dp))
                .background(if (!enabled) colors.control else if (destructive) colors.danger else colors.accent)
                .clickable(enabled = enabled, onClick = onConfirm).padding(horizontal = 16.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun RenameDialog(title: String, initial: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val colors = Rex.colors
    var text by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    RexDialogFrame(onDismiss) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.text)
        Spacer(Modifier.height(14.dp))
        RexField(text, { text = it }, "Name", Modifier.focusRequester(focus), onDone = { onDone(text.text.trim()) })
        Text("Leave it empty to use the default name.", fontSize = 11.5.sp, color = colors.textTertiary, modifier = Modifier.padding(top = 6.dp))
        DialogButtons(confirm = "Rename", onCancel = onDismiss) { onDone(text.text.trim()) }
    }
}

@Composable
private fun ConfirmDialog(title: String, message: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val colors = Rex.colors
    RexDialogFrame(onDismiss) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.text)
        Spacer(Modifier.height(10.dp))
        Text(message, fontSize = 13.sp, color = colors.textSecondary)
        DialogButtons(confirm = confirm, destructive = true, onCancel = onDismiss, onConfirm = onConfirm)
    }
}

@Composable
private fun HostEditor(c: AppController, existing: HostConfig?) {
    val colors = Rex.colors
    var label by remember { mutableStateOf(TextFieldValue(existing?.label ?: "")) }
    var address by remember { mutableStateOf(TextFieldValue(existing?.address ?: "")) }
    var password by remember { mutableStateOf(TextFieldValue(existing?.secret?.let { SecretBox.open(it) } ?: "")) }
    val isSsh = address.text.trim().startsWith("ssh://", ignoreCase = true)
    var status by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dismiss = { c.dialog.value = null }

    fun save() {
        val addr = address.text.trim()
        try {
            ServerAddress.candidates(addr)
        } catch (e: ServerAddress.Invalid) {
            status = (e.message ?: "Invalid address") to false
            return
        }
        val hostPart = addr.substringAfter("://").substringAfter('@').substringBefore('/').substringBefore(':')
        val isIp = hostPart.all { it.isDigit() || it == '.' }
        val name = label.text.trim().ifEmpty { if (isIp) hostPart else hostPart.substringBefore('.') }
        val secret = if (isSsh && password.text.isNotEmpty()) SecretBox.seal(password.text) else null
        val cfg = existing?.copy(label = name, address = addr, secret = secret) ?: HostConfig(label = name, address = addr, secret = secret)
        c.saveHost(cfg)
        dismiss()
    }

    fun test() {
        val addr = address.text.trim()
        val urls = try { ServerAddress.candidates(addr) } catch (e: ServerAddress.Invalid) { status = (e.message ?: "Invalid") to false; return }
        testing = true
        status = "Testing…" to true
        scope.launch {
            val target = SshTarget.parse(addr)
            val pw = password.text
            val result = withContext(Dispatchers.IO) {
                var tunnel: SshTunnel? = null
                val base = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
                val http = if (target != null) {
                    tunnel = SshTunnel(target, c.sshKeys) { pw.ifEmpty { null } }
                    base.newBuilder().socketFactory(tunnel.socketFactory)
                        .dns(object : okhttp3.Dns { override fun lookup(hostname: String) = listOf(java.net.InetAddress.getLoopbackAddress()) })
                        .build()
                } else base
                try {
                var last = "No answer"
                for (u in urls) {
                    try {
                        http.newCall(Request.Builder().url(u.newBuilder().encodedPath("/api/help").build()).build()).execute().use { r ->
                            last = when (r.code) {
                                200 -> return@withContext (if (target != null) "Reached the Rex server over SSH (${target.label})" else "Reached a Rex server at ${ServerAddress.describe(u)}") to true
                                403 -> return@withContext "${ServerAddress.describe(u)} refused this device (403). Check the server's access rules." to false
                                else -> "${ServerAddress.describe(u)} answered HTTP ${r.code}"
                            }
                        }
                    } catch (e: Exception) {
                        last = (if (target != null) "" else "${ServerAddress.describe(u)}: ") + (e.message ?: e.javaClass.simpleName)
                    }
                }
                last to false
                } finally {
                    tunnel?.close()
                }
            }
            status = result
            testing = false
        }
    }

    RexDialogFrame(dismiss, width = 500) {
        Text(if (existing == null) "Add Remote Host" else "Edit Host", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.text)
        Spacer(Modifier.height(6.dp))
        Text(
            "Enter how this device reaches the server: ssh://user@host (uses the server's own socket), " +
                "a Tailscale name such as rex.tail1234.ts.net, an address with a port such as 192.168.1.20:7297, " +
                "or a full http:// or https:// URL.",
            fontSize = 12.sp, color = colors.textSecondary,
        )
        Spacer(Modifier.height(14.dp))
        Text("Address", fontSize = 12.sp, color = colors.textSecondary, modifier = Modifier.padding(bottom = 4.dp))
        RexField(address, { address = it; status = null }, "rex.example.ts.net", keyboardType = KeyboardType.Uri, onDone = ::save)
        Spacer(Modifier.height(12.dp))
        Text("Name", fontSize = 12.sp, color = colors.textSecondary, modifier = Modifier.padding(bottom = 4.dp))
        RexField(label, { label = it }, "studio", onDone = ::save)
        if (isSsh) {
            Spacer(Modifier.height(12.dp))
            Text("SSH password (optional)", fontSize = 12.sp, color = colors.textSecondary, modifier = Modifier.padding(bottom = 4.dp))
            RexField(password, { password = it }, "Leave empty to use this app's key", keyboardType = KeyboardType.Password, password = true, onDone = ::save)
            SshKeyBox(c)
            if (existing != null) {
                SshTarget.parse(existing.address)?.let { t ->
                    if (c.sshKeys.knownFingerprint(t.host, t.port) != null) {
                        Text(
                            "Forget saved host key", color = colors.accent, fontSize = 12.sp,
                            modifier = Modifier.padding(top = 8.dp).clip(RoundedCornerShape(6.dp))
                                .clickable { c.sshKeys.forget(t.host, t.port); status = "The host key will be accepted again on the next connection." to true }
                                .padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }
        status?.let { (msg, ok) ->
            Text(msg, fontSize = 12.sp, color = if (ok) colors.success else colors.danger, modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(10.dp))
        if (!isSsh) Text(
            "On the server, run  rex server start --tailscale  or add  --extra-listen :7297 --allow-anonymous  on a trusted network.",
            fontSize = 11.5.sp, color = colors.textTertiary,
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(
                if (testing) "Testing…" else "Test Connection", color = colors.accent, fontSize = 13.sp,
                modifier = Modifier.padding(top = 18.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = !testing) { test() }.padding(horizontal = 4.dp, vertical = 9.dp),
            )
            if (existing != null) {
                Text(
                    "Remove", color = colors.danger, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 18.dp, start = 12.dp).clip(RoundedCornerShape(8.dp))
                        .clickable { c.removeHost(existing.id); dismiss() }.padding(horizontal = 4.dp, vertical = 9.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            DialogButtons(
                confirm = if (existing == null) "Add" else "Save", enabled = address.text.isNotBlank(),
                modifier = Modifier, onCancel = dismiss, onConfirm = ::save,
            )
        }
    }
}
