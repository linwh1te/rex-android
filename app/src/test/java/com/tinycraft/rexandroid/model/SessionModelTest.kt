package com.tinycraft.rexandroid.model

import com.tinycraft.rexandroid.protocol.RexJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionModelTest {
    private fun view(windowExtra: String) = SessionView.parse(RexJson.parseToJsonElement("""
        {"revision": 3, "session_id": "s1", "label": "work", "active_window_id": "w1",
         "windows": [{"window_id": "w1", "label": "", "focused_block_id": "b1", $windowExtra
           "layers": [
             {"layer_id": "l0", "kind": "tiled", "blocks": [{"block_id": "b1"}, {"block_id": "b2"}],
              "layout": {"split": {"split_id": "x", "direction": "horizontal", "ratio": 0.5,
                "before": {"block_id": "b1"}, "after": {"block_id": "b2"}}}},
             {"layer_id": "l1", "kind": "floating", "bounds": [0.1, 0.1, 0.5, 0.5], "blocks": [{"block_id": "f1"}]}
           ]}]}
    """).jsonObject)

    @Test
    fun revision9ZoomOfTiledBlockIsTiledZoom() {
        val w = view(""""zoomed_block_id": "b2",""").activeWindow!!
        assertEquals("b2", w.zoomedBlockId)
        assertEquals("b2", w.tiledZoomedBlockId)
    }

    @Test
    fun revision9ZoomOfFloatingBlockIsNotTiledZoom() {
        val w = view(""""zoomed_block_id": "f1",""").activeWindow!!
        assertEquals("f1", w.zoomedBlockId)
        assertNull(w.tiledZoomedBlockId)
    }

    @Test
    fun newerServersSayWhichBlockIsTiledZoom() {
        val w = view(""""zoomed_block_id": "f1", "tiled_zoomed_block_id": "b1",""").activeWindow!!
        assertEquals("f1", w.zoomedBlockId)
        assertEquals("b1", w.tiledZoomedBlockId)
        val none = view(""""zoomed_block_id": "b2", "tiled_zoomed_block_id": null,""").activeWindow!!
        assertNull(none.tiledZoomedBlockId)
    }
}
