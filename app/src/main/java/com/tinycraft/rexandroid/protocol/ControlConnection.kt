package com.tinycraft.rexandroid.protocol

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class ClientInfo(
    val name: String,
    val version: String,
    val label: String?,
    val kind: String = "app",
    val platform: String = "other",
)

sealed class ConnState {
    data object Idle : ConnState()
    data class Connecting(val attempt: Int, val lastError: String? = null) : ConnState()
    data class Connected(val url: HttpUrl, val clientId: String?, val resumed: Boolean, val apiRevision: Int) : ConnState()
    data class Failed(val error: String) : ConnState()
}

/** One event from the server: the inner event's type and payload. */
data class RexEvent(val seq: Long, val type: String, val payload: JsonObject?)

/**
 * The control connection: one WebSocket at /api/control speaking rex.control.v1.
 * It reconnects by itself, continuing the same client with the reconnect token.
 */
class ControlConnection(
    private val http: OkHttpClient,
    private val candidates: List<HttpUrl>,
    private val info: ClientInfo,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<ConnState>(ConnState.Idle)
    val state: StateFlow<ConnState> = _state

    private val _events = MutableSharedFlow<RexEvent>(extraBufferCapacity = 4096)
    val events: SharedFlow<RexEvent> = _events

    /** Emits once per established connection (after its welcome). */
    private val _connected = MutableSharedFlow<ConnState.Connected>(replay = 1, extraBufferCapacity = 8)
    val connected: SharedFlow<ConnState.Connected> = _connected

    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonElement?>>()
    private val nextId = AtomicLong(1)

    @Volatile private var ws: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var stopped = true
    private var reconnectToken: String? = null
    private var workingUrl: HttpUrl? = null
    private var loop: Job? = null
    private var wake = CompletableDeferred<Unit>()

    var maxMessageBytes = 1 shl 20; private set
    var clientId: String? = null; private set
    val baseUrl: HttpUrl? get() = workingUrl

    fun start() {
        if (!stopped) return
        stopped = false
        loop = scope.launch { runLoop() }
    }

    fun stop() {
        stopped = true
        loop?.cancel()
        ws?.close(1000, null)
        ws = null
        ready = false
        failPending()
        _state.value = ConnState.Idle
    }

    /** Asks a waiting reconnect loop to try again now (for example when the network returns). */
    fun reconnectNow() {
        if (!wake.isCompleted) wake.complete(Unit)
        if (ready) ws?.cancel()
    }

    private suspend fun runLoop() {
        var attempt = 0
        while (!stopped) {
            attempt++
            _state.value = ConnState.Connecting(attempt, (state.value as? ConnState.Connecting)?.lastError)
            val urls = workingUrl?.let { listOf(it) + candidates.filter { c -> c != it } } ?: candidates
            var lastError: String? = null
            for (url in urls) {
                if (stopped) return
                val result = connectOnce(url)
                if (result == null) {
                    attempt = 0
                    break
                }
                lastError = result
            }
            if (stopped) return
            if (lastError != null) _state.value = ConnState.Connecting(attempt, lastError)
            val backoff = minOf(15_000L, 500L * (1L shl minOf(attempt, 5)))
            wake = CompletableDeferred()
            try {
                withTimeout(backoff) { wake.await() }
            } catch (_: TimeoutCancellationException) {
            }
        }
    }

    /** Connects and runs until the connection ends. Returns null after a session that got a welcome, or an error. */
    private suspend fun connectOnce(url: HttpUrl): String? {
        val done = CompletableDeferred<String?>()
        var welcomed = false
        val request = Request.Builder()
            .url(url.newBuilder().encodedPath("/api/control").build())
            .header("Sec-WebSocket-Protocol", "rex.control.v1")
            .build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val hello = buildJsonObject {
                    put("type", "hello")
                    put("api_revision", API_REVISION)
                    put("api_min_revision", API_MIN_REVISION)
                    reconnectToken?.let { put("reconnect_token", it) }
                    put("client", buildJsonObject {
                        put("kind", info.kind)
                        put("platform", info.platform)
                        put("name", info.name)
                        put("version", info.version)
                        info.label?.takeIf { it.isNotBlank() }?.let { put("label", it.take(64)) }
                    })
                }
                webSocket.send(hello.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = try { RexJson.parseToJsonElement(text).obj() } catch (e: Exception) { null } ?: return
                when (msg.str("type")) {
                    "welcome" -> {
                        if (msg.str("protocol") != "rex.control.v1") {
                            webSocket.close(1002, "unexpected protocol"); return
                        }
                        val client = msg.objAt("client")
                        client.str("reconnect_token")?.let { reconnectToken = it }
                        clientId = client.str("id")
                        maxMessageBytes = msg.objAt("limits").int("max_message_bytes") ?: maxMessageBytes
                        welcomed = true
                        ws = webSocket
                        workingUrl = url
                        ready = true
                        val st = ConnState.Connected(url, clientId, client.bool("resumed") == true, msg.int("api_revision") ?: 0)
                        _state.value = st
                        _connected.tryEmit(st)
                    }
                    "response" -> {
                        val id = msg.str("id") ?: return
                        val d = pending.remove(id) ?: return
                        val err = msg.objAt("error")
                        if (err != null) {
                            d.completeExceptionally(RexException(err.str("code") ?: "internal", err.str("message") ?: "request failed", err.int("status") ?: 0))
                        } else {
                            d.complete(msg["payload"])
                        }
                    }
                    "event" -> {
                        val outer = msg.objAt("payload") ?: return
                        val seq = msg.long("seq") ?: 0
                        _events.tryEmit(RexEvent(seq, outer.str("type") ?: return, outer.objAt("payload")))
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                ended(webSocket, "closed ($code${if (reason.isNotEmpty()) ": $reason" else ""})")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val status = response?.code
                val msg = when {
                    status == 403 -> "The server refused this device (403). Check its access rules."
                    status != null && status != 101 -> "HTTP $status from ${ServerAddress.describe(url)}"
                    else -> t.message ?: t.javaClass.simpleName
                }
                ended(webSocket, msg)
            }

            private fun ended(socket: WebSocket, why: String) {
                if (this@ControlConnection.ws === socket || this@ControlConnection.ws == null) {
                    ready = false
                    this@ControlConnection.ws = null
                    failPending()
                }
                if (!done.isCompleted) done.complete(if (welcomed) null else why)
                Log.i(TAG, "control connection to $url ended: $why")
            }
        }
        val socket = http.newWebSocket(request, listener)
        try {
            return done.await()
        } finally {
            if (!done.isCompleted) socket.cancel()
        }
    }

    private fun failPending() {
        val all = pending.values.toList()
        pending.clear()
        all.forEach { it.completeExceptionally(RexException.connectionLost()) }
    }

    val isReady: Boolean get() = ready

    /** Calls a method and returns its result payload (or null for none). */
    suspend fun call(method: String, payload: JsonObject? = null, timeoutMs: Long = 20_000): JsonElement? {
        val socket = ws
        if (socket == null || !ready) throw RexException.connectionLost()
        val id = nextId.getAndIncrement().toString()
        val d = CompletableDeferred<JsonElement?>()
        pending[id] = d
        val msg = buildJsonObject {
            put("type", "request")
            put("id", id)
            put("method", method)
            if (payload != null) put("payload", payload)
        }.toString()
        if (msg.length > maxMessageBytes) {
            pending.remove(id)
            throw RexException("too_large", "The request is too large to send.")
        }
        if (!socket.send(msg)) {
            pending.remove(id)
            throw RexException.connectionLost()
        }
        return try {
            withTimeout(timeoutMs) { d.await() }
        } catch (e: TimeoutCancellationException) {
            pending.remove(id)
            throw RexException.timeout(method)
        }
    }

    suspend fun callObj(method: String, payload: JsonObject? = null, timeoutMs: Long = 20_000): JsonObject? =
        call(method, payload, timeoutMs).obj()

    /** Fire-and-forget call; errors are logged. */
    fun send(method: String, payload: JsonObject?) {
        scope.launch {
            try { call(method, payload) } catch (e: Exception) { Log.w(TAG, "$method failed: ${e.message}") }
        }
    }

    companion object {
        private const val TAG = "RexControl"
        const val API_REVISION = 24
        /**
         * The oldest revision this client works with. Rex builds from October 2026
         * speak revision 9; they lack undoable closes (see RexHost.canUndoClose) and
         * tiled_zoomed_block_id, which the client works without.
         */
        const val API_MIN_REVISION = 9

        fun blockArgs(sessionId: String, blockId: String, args: JsonObject? = null): JsonObject = buildJsonObject {
            put("session_id", sessionId)
            put("block_id", blockId)
            if (args != null) put("args", args)
        }
    }
}
