package com.tinycraft.rexandroid.terminal

import android.util.Log
import com.tinycraft.rexandroid.protocol.DataSink
import com.tinycraft.rexandroid.protocol.RexJson
import com.tinycraft.rexandroid.protocol.int
import com.tinycraft.rexandroid.protocol.obj
import com.tinycraft.rexandroid.protocol.str
import java.util.concurrent.CopyOnWriteArraySet

/** The size and default colors the server's terminal reported in the stream. */
data class RemoteSize(val cols: Int, val rows: Int, val cellWidthPx: Int, val cellHeightPx: Int, val owner: String?)

/**
 * The client side of one terminal block: a [Terminal] fed from the block's data stream.
 */
class TerminalSession(val blockId: String, scrollback: Int) : DataSink, TerminalListener {
    val terminal = Terminal(80, 24, scrollback)

    private var decoder: SnapshotDecoder? = null
    private var nonce: Long = 0
    private var nonceText = ""

    @Volatile var ready = false; private set
    @Volatile var ended: String? = null; private set
    @Volatile var remoteSize: RemoteSize? = null; private set
    @Volatile var childExitCode: Int? = null; private set
    @Volatile var title: String = ""; private set

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { listeners.forEach { it() } }

    init {
        terminal.listener = this
    }

    override fun onStreamStart(nonce: Long, fresh: Boolean) {
        this.nonce = nonce
        this.nonceText = java.lang.Long.toUnsignedString(nonce)
        ended = null
        if (fresh) {
            ready = false
            decoder = SnapshotDecoder(terminal)
        }
    }

    override fun onData(bytes: ByteArray) {
        val d = decoder
        try {
            if (d != null) {
                val rest = d.feed(bytes)
                if (d.ready && !ready) ready = true
                if (rest != null) {
                    decoder = null
                    ready = true
                    if (rest.isNotEmpty()) terminal.feed(rest)
                }
            } else {
                terminal.feed(bytes)
            }
        } catch (e: SnapshotException) {
            Log.e(TAG, "$blockId: snapshot decode failed: ${e.message}")
            decoder = null
            ready = true
        } catch (e: Exception) {
            Log.e(TAG, "$blockId: terminal update failed", e)
        }
        changed()
    }

    override fun onStreamEnd(reason: String) {
        ended = reason
        changed()
    }

    override fun onTitleChanged(title: String) { this.title = title }

    override fun onApc(data: String) {
        // rex1;<nonce>;<json>
        val first = data.indexOf(';')
        val second = data.indexOf(';', first + 1)
        if (first < 0 || second < 0) return
        if (data.substring(0, first) != "rex1") return
        if (data.substring(first + 1, second) != nonceText) return // printed by a program, not Rex
        val msg = try { RexJson.parseToJsonElement(data.substring(second + 1)).obj() } catch (_: Exception) { null } ?: return
        when (msg.str("type")) {
            "resize" -> {
                val cols = msg.int("cols") ?: return
                val rows = msg.int("rows") ?: return
                remoteSize = RemoteSize(cols, rows, msg.int("cell_width_px") ?: 0, msg.int("cell_height_px") ?: 0, msg.str("owner"))
                terminal.resize(cols, rows)
            }
            "child_exited" -> childExitCode = msg.int("exit_code") ?: -1
            "theme" -> {} // the owner's colors; this client draws with its own theme
        }
    }

    companion object {
        private const val TAG = "RexTerm"
    }
}
