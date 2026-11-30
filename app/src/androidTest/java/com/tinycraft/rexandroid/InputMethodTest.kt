package com.tinycraft.rexandroid

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinycraft.rexandroid.ui.terminal.TerminalView
import com.tinycraft.rexandroid.ui.terminal.TerminalViewClient
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Drives TerminalView's InputConnection the way input methods (such as Pinyin) do. */
@RunWith(AndroidJUnit4::class)
class InputMethodTest {
    private val events = ArrayList<String>()

    private fun view(): TerminalView {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val v = TerminalView(ctx)
        v.client = object : TerminalViewClient {
            override fun onKey(view: TerminalView, event: KeyEvent, action: String): Boolean {
                if (action == "press") events.add("key:${event.keyCode}")
                return true
            }
            override fun onText(view: TerminalView, text: String) { events.add("text:$text") }
            override fun onSoftKey(view: TerminalView, keyCode: Int) { events.add("soft:$keyCode") }
            override fun onGridSize(view: TerminalView, cols: Int, rows: Int, cellW: Int, cellH: Int) {}
            override fun onTapped(view: TerminalView) {}
            override fun onMouse(view: TerminalView, action: String, button: String?, buttons: Set<String>, col: Int, row: Int, px: Int, py: Int, mods: Int) {}
            override fun onWheel(view: TerminalView, dx: Double, dy: Double, mode: String, col: Int, row: Int, mods: Int) {}
            override fun onCopy(view: TerminalView, text: String) {}
            override fun onPasteRequest(view: TerminalView) {}
            override fun onFocusChanged(view: TerminalView, focused: Boolean) {}
            override fun onFontScale(view: TerminalView, factor: Float) {}
        }
        return v
    }

    @Test
    fun pinyinStyleCompositionCommitsOnce() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val ic = view().onCreateInputConnection(EditorInfo())
            // Typing "nihao": the IME shows composing text, then commits the chosen characters.
            ic.setComposingText("n", 1)
            ic.setComposingText("ni", 1)
            ic.setComposingText("nihao", 1)
            ic.commitText("你好", 1)
            // A second word, finished with finishComposingText instead of commitText.
            ic.setComposingText("世界", 1)
            ic.finishComposingText()
            // Enter and delete from the on-screen keyboard.
            ic.commitText("\n", 1)
            ic.deleteSurroundingText(1, 0)
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        }
        assertEquals(
            listOf("text:你好", "text:世界", "soft:${KeyEvent.KEYCODE_ENTER}", "soft:${KeyEvent.KEYCODE_DEL}", "key:${KeyEvent.KEYCODE_DPAD_LEFT}"),
            events,
        )
    }

    @Test
    fun mixedCommitSplitsAtNewlines() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val ic = view().onCreateInputConnection(EditorInfo())
            ic.commitText("ls -la\necho 完成", 1)
        }
        assertEquals(listOf("text:ls -la", "soft:${KeyEvent.KEYCODE_ENTER}", "text:echo 完成"), events)
    }
}
