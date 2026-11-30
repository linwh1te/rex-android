package com.tinycraft.rexandroid.protocol

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Receives the bytes of one data stream. Calls arrive on a background thread, in order. */
interface DataSink {
    /** A new stream started ([fresh] true: from a HELLO, so a snapshot follows) or resumed. */
    fun onStreamStart(nonce: Long, fresh: Boolean)
    fun onData(bytes: ByteArray)
    /** The block closed or can no longer stream. */
    fun onStreamEnd(reason: String)
}

/**
 * One data connection streaming a block's output (rex.data.terminal.v1). If the
 * connection drops it resumes with RESUME and an exact byte count; if that's
 * refused it starts over with a new ticket from [ticket].
 */
class DataStream(
    private val http: OkHttpClient,
    private val baseUrl: () -> HttpUrl?,
    private val subprotocol: String,
    private val ticket: suspend () -> String,
    private val sink: DataSink,
    private val scope: CoroutineScope,
    private val label: String,
) {
    @Volatile private var socket: WebSocket? = null
    @Volatile private var closed = false
    private var token: ByteArray? = null
    private var received = 0L
    private var job: Job? = null
    private var failures = 0
    @Volatile var connected = false; private set

    fun start() {
        closed = false
        job?.cancel()
        job = scope.launch { open(resume = false) }
    }

    /** Ends the stream for good (close code 1000 tells the server to end it). */
    fun close() {
        closed = true
        job?.cancel()
        socket?.close(1000, null)
        socket = null
        connected = false
    }

    /** Drops the current connection and starts again with a fresh snapshot. */
    fun restart() {
        socket?.cancel()
        socket = null
        token = null
        received = 0
        start()
    }

    @Volatile private var waitingToRetry = false

    /** Called when the network may be back: skip the rest of a retry delay, if one is running. */
    fun poke() {
        if (closed || connected || !waitingToRetry) return
        waitingToRetry = false
        job?.cancel()
        job = scope.launch { open(resume = token != null) }
    }

    private suspend fun open(resume: Boolean) {
        if (closed) return
        val base = baseUrl() ?: run { retryLater(false); return }
        val hello: ByteArray = if (resume && token != null) {
            ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN).apply {
                put(0x02); put(token!!); putLong(received)
            }.array()
        } else {
            val t = try {
                ticket()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "$label: no ticket: ${e.message}")
                if (e is RexException && (e.code == "not_found" || e.code == "session_not_found")) {
                    sink.onStreamEnd(e.message ?: "not found"); return
                }
                retryLater(false); return
            }
            val raw = Base64.decode(t, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
            token = null
            received = 0
            ByteArray(17).also { it[0] = 0x01; System.arraycopy(raw, 0, it, 1, minOf(16, raw.size)) }
        }
        val isResume = hello[0] == 0x02.toByte()
        val req = Request.Builder()
            .url(base.newBuilder().encodedPath("/api/data").build())
            .header("Sec-WebSocket-Protocol", subprotocol)
            .build()
        val listener = object : WebSocketListener() {
            var welcomed = false

            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(hello.toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (webSocket !== socket) return
                if (!welcomed) {
                    val b = bytes.toByteArray()
                    if (b.isNotEmpty() && b[0] == 0x81.toByte() && b.size >= 32) {
                        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                        token = b.copyOfRange(1, 17)
                        val nonce = bb.getLong(24)
                        welcomed = true
                        connected = true
                        failures = 0
                        sink.onStreamStart(nonce, fresh = !isResume)
                    } else if (b.isNotEmpty() && b[0] == 0x82.toByte()) {
                        val reason = if (b.size > 1) b[1].toInt() and 0xFF else 0
                        Log.i(TAG, "$label: data handshake rejected, reason $reason (resume=$isResume)")
                        socket = null
                        webSocket.cancel()
                        token = null
                        if (reason == 0x03 && !isResume) { sink.onStreamEnd("stream unavailable"); return }
                        // A refused HELLO or RESUME: start over with a new ticket.
                        retryLater(fresh = true)
                    }
                    return
                }
                val data = bytes.toByteArray()
                received += data.size
                sink.onData(data)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {}

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== socket) return
                socket = null
                connected = false
                when (code) {
                    1000, 4000 -> { closed = true; sink.onStreamEnd(if (code == 4000) "block closed" else "stream ended") }
                    1008 -> { closed = true; sink.onStreamEnd("data provider unavailable") }
                    1013 -> { token = null; retryLater(fresh = true) }
                    else -> retryLater(fresh = token == null)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== socket) return
                socket = null
                connected = false
                Log.i(TAG, "$label: data connection failed: ${t.message}")
                retryLater(fresh = token == null)
            }
        }
        socket = http.newWebSocket(req, listener)
    }

    private fun retryLater(fresh: Boolean) {
        if (closed) return
        failures++
        val wait = minOf(10_000L, 300L * (1L shl minOf(failures, 5)))
        waitingToRetry = true
        job = scope.launch {
            delay(if (failures == 1) 100 else wait)
            waitingToRetry = false
            open(resume = !fresh && token != null)
        }
    }

    companion object {
        private const val TAG = "RexData"
        const val TERMINAL = "rex.data.terminal.v1"
    }
}
