package com.tinycraft.rexandroid.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.tinycraft.rexandroid.model.SettingsStore
import kotlin.math.min

internal data class HostRowBounds(val top: Float, val height: Float) {
    val center: Float get() = top + height / 2f
}

/** Bounds are the untransformed layout positions, in window coordinates. */
internal class HostReorderState {
    val bounds = mutableStateMapOf<String, HostRowBounds>()
    var draggedId by mutableStateOf<String?>(null)
        private set
    var pointerY by mutableFloatStateOf(0f)
        private set
    var finishing by mutableStateOf(false)
        private set
    private var centerFromPointer by mutableFloatStateOf(0f)

    val draggedCenter: Float get() = pointerY + centerFromPointer

    fun start(id: String, pointerY: Float) {
        val row = bounds[id] ?: return
        this.pointerY = pointerY
        centerFromPointer = row.center - pointerY
        finishing = false
        draggedId = id
    }

    fun dragBy(dy: Float) { pointerY += dy }
    // Keep the final pointer position until a frame has applied the last move.
    fun finish() { finishing = true }
    fun end() { draggedId = null; finishing = false }

    fun translation(id: String): Float =
        if (id == draggedId) bounds[id]?.let { draggedCenter - it.center } ?: 0f else 0f
}

internal fun hostRowsAreOrdered(ids: List<String>, bounds: Map<String, HostRowBounds>): Boolean {
    val centers = ids.map { bounds[it]?.center ?: return false }
    return centers.zipWithNext().all { (a, b) -> a < b }
}

/** Find the furthest crossed row, but wait for layout after each move before moving again. */
internal fun hostReorderTarget(
    ids: List<String>, draggedId: String, draggedCenter: Float, bounds: Map<String, HostRowBounds>,
): String? {
    val index = ids.indexOf(draggedId)
    if (index < 0 || !hostRowsAreOrdered(ids, bounds)) return null
    val centers = ids.map { bounds.getValue(it).center }
    return if (draggedCenter < centers[index]) {
        (0 until index).firstOrNull { draggedCenter < centers[it] }?.let { ids[it] }
    } else {
        (ids.lastIndex downTo index + 1).firstOrNull { draggedCenter > centers[it] }?.let { ids[it] }
    }
}

@Composable
internal fun HostReorderAutoScroll(
    state: HostReorderState, scrollState: ScrollState, viewport: Rect, store: SettingsStore,
) {
    val currentViewport by rememberUpdatedState(viewport)
    val density = LocalDensity.current
    val edge = with(density) { 48.dp.toPx() }
    val maxSpeed = with(density) { 900.dp.toPx() }
    LaunchedEffect(state.draggedId, scrollState, edge, maxSpeed) {
        val id = state.draggedId ?: return@LaunchedEffect
        var previousFrame = withFrameNanos { it }
        while (state.draggedId == id) {
            val frame = withFrameNanos { it }
            val dt = ((frame - previousFrame) / 1_000_000_000f).coerceIn(0f, 0.05f)
            previousFrame = frame

            val ids = store.hosts.value.map { it.id }
            if (id !in ids) {
                state.end()
                break
            }
            if (hostRowsAreOrdered(ids, state.bounds)) {
                val target = hostReorderTarget(ids, id, state.draggedCenter, state.bounds)
                if (target != null) {
                    store.moveHost(id, target)
                } else if (state.finishing) {
                    state.end()
                    break
                }
            }
            if (state.finishing) continue

            val view = currentViewport
            val margin = min(edge, view.height / 3f)
            if (margin > 0f) {
                val direction = when {
                    state.pointerY < view.top + margin -> -((view.top + margin - state.pointerY) / margin).coerceIn(0f, 1f)
                    state.pointerY > view.bottom - margin -> ((state.pointerY - (view.bottom - margin)) / margin).coerceIn(0f, 1f)
                    else -> 0f
                }
                if (direction != 0f) scrollState.scrollBy(direction * maxSpeed * dt)
            }
        }
    }
}
