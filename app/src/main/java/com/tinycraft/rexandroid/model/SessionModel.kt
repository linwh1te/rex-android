package com.tinycraft.rexandroid.model

import com.tinycraft.rexandroid.protocol.arrAt
import com.tinycraft.rexandroid.protocol.double
import com.tinycraft.rexandroid.protocol.long
import com.tinycraft.rexandroid.protocol.obj
import com.tinycraft.rexandroid.protocol.objAt
import com.tinycraft.rexandroid.protocol.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

data class Frac(val x: Double, val y: Double, val w: Double, val h: Double) {
    companion object {
        val FULL = Frac(0.0, 0.0, 1.0, 1.0)
        fun parse(e: Any?): Frac {
            val a = e as? JsonArray ?: return FULL
            fun d(i: Int) = (a.getOrNull(i) as? JsonPrimitive)?.doubleOrNull ?: 0.0
            return Frac(d(0), d(1), d(2), d(3))
        }
    }
}

data class SplitNode(
    val id: String,
    val horizontal: Boolean,
    val ratio: Double,
    val before: LayoutNode,
    val after: LayoutNode,
)

data class LayoutNode(val rect: Frac, val blockId: String?, val split: SplitNode?) {
    fun blocks(out: MutableList<String> = ArrayList()): List<String> {
        if (blockId != null) out.add(blockId)
        split?.let { it.before.blocks(out); it.after.blocks(out) }
        return out
    }

    fun splits(out: MutableList<SplitNode> = ArrayList()): List<SplitNode> {
        split?.let { out.add(it); it.before.splits(out); it.after.splits(out) }
        return out
    }

    companion object {
        fun parse(o: JsonObject?): LayoutNode? {
            if (o == null) return null
            val rect = Frac.parse(o["rect"])
            val split = o.objAt("split")?.let { s ->
                val before = parse(s.objAt("before")) ?: return@let null
                val after = parse(s.objAt("after")) ?: return@let null
                SplitNode(
                    id = s.str("split_id") ?: "",
                    horizontal = s.str("direction") != "vertical",
                    ratio = s.double("ratio") ?: 0.5,
                    before = before,
                    after = after,
                )
            }
            return LayoutNode(rect, if (split == null) o.str("block_id") else null, split)
        }
    }
}

data class BlockInfo(
    val id: String,
    val label: String,
    val creator: String,
    val flavor: String,
    val hostId: String?,
    val owner: String?,
) {
    val isTerminal: Boolean get() = creator == "com.superlogical.terminal"
}

data class Layer(
    val id: String,
    val floating: Boolean,
    val bounds: Frac,
    val minimized: Boolean,
    val layout: LayoutNode?,
    val blocks: List<BlockInfo>,
)

data class WindowView(
    val id: String,
    val label: String,
    val focusedBlockId: String?,
    val zoomedBlockId: String?,
    val tiledZoomedBlockId: String?,
    val layers: List<Layer>,
) {
    val tiled: Layer? get() = layers.firstOrNull { !it.floating }
    val allBlocks: List<BlockInfo> get() = layers.flatMap { it.blocks }
    fun block(id: String?): BlockInfo? = allBlocks.firstOrNull { it.id == id }
    fun layerOf(blockId: String): Layer? = layers.firstOrNull { l -> l.blocks.any { it.id == blockId } }

    /** True when the label is the server's default, such as "Window 89abcdef". */
    val hasDefaultLabel: Boolean get() = label.isEmpty() || DEFAULT_LABEL.matches(label)

    companion object {
        private val DEFAULT_LABEL = Regex("^Window [0-9a-f]{8}$")
    }
}

data class SessionView(
    val revision: Long,
    val sessionId: String,
    val label: String,
    val activeWindowId: String?,
    val windows: List<WindowView>,
) {
    val activeWindow: WindowView? get() = windows.firstOrNull { it.id == activeWindowId } ?: windows.firstOrNull()
    fun window(id: String?): WindowView? = windows.firstOrNull { it.id == id }
    fun windowOfBlock(blockId: String): WindowView? = windows.firstOrNull { w -> w.allBlocks.any { it.id == blockId } }

    companion object {
        fun parse(o: JsonObject): SessionView {
            val windows = o.arrAt("windows").mapNotNull { we ->
                val w = we.obj() ?: return@mapNotNull null
                val id = w.str("window_id") ?: return@mapNotNull null
                val layers = w.arrAt("layers").mapNotNull { le ->
                        val l = le.obj() ?: return@mapNotNull null
                        Layer(
                            id = l.str("layer_id") ?: "",
                            floating = l.str("kind") != "tiled",
                            bounds = Frac.parse(l["bounds"]),
                            minimized = l.str("state") == "minimized",
                            layout = LayoutNode.parse(l.objAt("layout")),
                            blocks = l.arrAt("blocks").mapNotNull { be ->
                                val b = be.obj() ?: return@mapNotNull null
                                BlockInfo(
                                    id = b.str("block_id") ?: return@mapNotNull null,
                                    label = b.str("label") ?: "",
                                    creator = b.str("creator_name") ?: "",
                                    flavor = b.str("flavor") ?: "",
                                    hostId = b.str("host_id"),
                                    owner = b.str("owner"),
                                )
                            },
                        )
                    }
                val zoomed = w.str("zoomed_block_id")
                WindowView(
                    id = id,
                    label = w.str("label") ?: "",
                    focusedBlockId = w.str("focused_block_id"),
                    zoomedBlockId = zoomed,
                    // Servers at revision 9 send only zoomed_block_id: a zoomed block of the
                    // tiled layer is then the tiled zoom, drawn in place of the layout.
                    tiledZoomedBlockId = if ("tiled_zoomed_block_id" in w) w.str("tiled_zoomed_block_id")
                    else zoomed?.takeIf { z -> layers.any { l -> !l.floating && l.blocks.any { it.id == z } } },
                    layers = layers,
                )
            }
            return SessionView(
                revision = o.long("revision") ?: 0,
                sessionId = o.str("session_id") ?: "",
                label = o.str("label") ?: "",
                activeWindowId = o.str("active_window_id"),
                windows = windows,
            )
        }
    }
}

data class SessionSummary(val id: String, val label: String)

/** What a program in a terminal reported about itself (OSC 7501), simplified. */
enum class ActivityState { NONE, IDLE, WORKING, BLOCKED, DONE, ERROR }

data class BlockMeta(
    val title: String = "",
    val pwd: String = "",
    val process: String = "",
    val activity: ActivityState = ActivityState.NONE,
    val activityApp: String = "",
    val activityMessage: String = "",
    val progress: Int? = null,
    /** When the status behind [activity] was reported, in microseconds by the server's clock. */
    val activityAt: Long = 0,
    /** The [activityAt] of the newest status the user has looked at. */
    val seenAt: Long = 0,
    val bell: Boolean = false,
    val exited: Boolean = false,
) {
    /** True while a finished or failed program's status hasn't been looked at. */
    val unseen: Boolean get() = (activity == ActivityState.DONE || activity == ActivityState.ERROR) && activityAt > seenAt

    /** The activity to mark the block with: done and error stop asking for attention once seen. */
    val badge: ActivityState
        get() = if ((activity == ActivityState.DONE || activity == ActivityState.ERROR) && !unseen) ActivityState.NONE else activity

    /** A short directory name for display, from a file:// URL or a path. */
    val dirName: String
        get() {
            var p = pwd
            if (p.startsWith("file://")) {
                p = p.removePrefix("file://")
                val slash = p.indexOf('/')
                p = if (slash >= 0) p.substring(slash) else p
                p = try { java.net.URLDecoder.decode(p, "UTF-8") } catch (_: Exception) { p }
            }
            if (p.isEmpty()) return ""
            val trimmed = p.trimEnd('/')
            return if (trimmed.isEmpty()) "/" else trimmed.substringAfterLast('/')
        }

    fun displayTitle(preferGenerated: Boolean): String {
        val shells = setOf("zsh", "bash", "fish", "sh", "nu", "-zsh", "-bash", "login", "dash", "pwsh", "elvish", "xonsh")
        val generated = buildString {
            val proc = process.removePrefix("-")
            if (proc.isNotEmpty() && proc !in shells) append(proc)
            val dir = dirName
            if (dir.isNotEmpty()) { if (isNotEmpty()) append(" · "); append(dir) }
        }
        return when {
            preferGenerated && generated.isNotEmpty() -> generated
            title.isNotBlank() -> title
            generated.isNotEmpty() -> generated
            else -> ""
        }
    }
}
