package dev.pocketkvm.ui

import android.annotation.SuppressLint
import android.content.Context
import android.text.InputType
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import dev.pocketkvm.core.ImeBuffer
import dev.pocketkvm.core.Keys

/** PiKVM's name for an Android key: by scan code for real keyboards, by key code for soft ones. */
fun keyName(e: KeyEvent): String? = Keys.fromScanCode(e.scanCode)?.takeIf { e.scanCode != 0 } ?: when (e.keyCode) {
    KeyEvent.KEYCODE_DEL -> "Backspace"
    KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
    KeyEvent.KEYCODE_ENTER -> "Enter"
    KeyEvent.KEYCODE_NUMPAD_ENTER -> "NumpadEnter"
    KeyEvent.KEYCODE_TAB -> "Tab"
    KeyEvent.KEYCODE_ESCAPE -> "Escape"
    KeyEvent.KEYCODE_SPACE -> "Space"
    KeyEvent.KEYCODE_DPAD_UP -> "ArrowUp"
    KeyEvent.KEYCODE_DPAD_DOWN -> "ArrowDown"
    KeyEvent.KEYCODE_DPAD_LEFT -> "ArrowLeft"
    KeyEvent.KEYCODE_DPAD_RIGHT -> "ArrowRight"
    KeyEvent.KEYCODE_MOVE_HOME -> "Home"
    KeyEvent.KEYCODE_MOVE_END -> "End"
    KeyEvent.KEYCODE_PAGE_UP -> "PageUp"
    KeyEvent.KEYCODE_PAGE_DOWN -> "PageDown"
    KeyEvent.KEYCODE_INSERT -> "Insert"
    KeyEvent.KEYCODE_CTRL_LEFT -> "ControlLeft"
    KeyEvent.KEYCODE_CTRL_RIGHT -> "ControlRight"
    KeyEvent.KEYCODE_ALT_LEFT -> "AltLeft"
    KeyEvent.KEYCODE_ALT_RIGHT -> "AltRight"
    KeyEvent.KEYCODE_SHIFT_LEFT -> "ShiftLeft"
    KeyEvent.KEYCODE_SHIFT_RIGHT -> "ShiftRight"
    KeyEvent.KEYCODE_META_LEFT -> "MetaLeft"
    KeyEvent.KEYCODE_META_RIGHT -> "MetaRight"
    KeyEvent.KEYCODE_CAPS_LOCK -> "CapsLock"
    in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "F${e.keyCode - KeyEvent.KEYCODE_F1 + 1}"
    in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> "Key${'A' + (e.keyCode - KeyEvent.KEYCODE_A)}"
    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> "Digit${e.keyCode - KeyEvent.KEYCODE_0}"
    else -> null
}

/** An invisible place for the phone's keyboard to type into. Nothing is kept; everything goes straight out. */
@SuppressLint("ViewConstructor")
class ImeView(context: Context) : View(context) {
    var onText: (String) -> Unit = {}
    var onKey: (String) -> Unit = {}

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(out: EditorInfo): InputConnection {
        // The "visible password" type is the one that keyboards agree not to autocorrect or learn from
        out.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        out.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val buffer = ImeBuffer({ n -> repeat(n) { onKey("Backspace") } }, { onText(it) })
        return object : BaseInputConnection(this, false) {
            override fun setComposingText(text: CharSequence, pos: Int): Boolean { buffer.compose(text.toString()); return true }
            override fun commitText(text: CharSequence, pos: Int): Boolean { buffer.commit(text.toString()); return true }
            override fun finishComposingText(): Boolean { buffer.finish(); return true }
            override fun deleteSurroundingText(before: Int, after: Int): Boolean {
                buffer.delete(before)
                repeat(after) { onKey("Delete") }
                return true
            }
            override fun performEditorAction(action: Int): Boolean { buffer.finish(); onKey("Enter"); return true }
            override fun sendKeyEvent(e: KeyEvent): Boolean {
                if (e.action != KeyEvent.ACTION_DOWN) return true
                val name = keyName(e)
                if (name == "Backspace") {
                    buffer.delete(1)
                } else {
                    buffer.finish()
                    typed(e)
                }
                return true
            }
            // Some keyboards only offer backspace when they believe there is text to delete
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = "x"
        }
    }

    private fun typed(e: KeyEvent): Boolean {
        val name = keyName(e)
        val c = e.unicodeChar
        when {
            name in SPECIAL || (c == 0 && name != null) -> onKey(name!!)
            c != 0 && c and KeyCharacterMap.COMBINING_ACCENT == 0 -> onText(String(Character.toChars(c)))
            else -> return false
        }
        return true
    }

    /** Remote control tools and a few keyboards send plain key presses instead of text. */
    override fun onKeyDown(code: Int, e: KeyEvent) = typed(e) || super.onKeyDown(code, e)

    fun showKeyboard() {
        requestFocus()
        post { context.getSystemService(InputMethodManager::class.java).showSoftInput(this, 0) }
    }

    fun hideKeyboard() { context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0) }

    private companion object { val SPECIAL = setOf("Enter", "Tab", "Escape", "NumpadEnter") }
}

/** Opens the phone's keyboard while it is in the composition. */
@Composable
fun ImeCapture(onText: (String) -> Unit, onKey: (String) -> Unit, request: Int, modifier: Modifier = Modifier) {
    val text by rememberUpdatedState(onText)
    val key by rememberUpdatedState(onKey)
    var view by remember { mutableStateOf<ImeView?>(null) }
    AndroidView({ c -> ImeView(c).also { it.onText = { t -> text(t) }; it.onKey = { k -> key(k) }; view = it } }, modifier)
    // Back closes the keyboard without telling anyone, so another tap on the button has to open it again
    LaunchedEffect(view, request) { view?.showKeyboard() }
    DisposableEffect(view) {
        onDispose { view?.hideKeyboard() }
    }
}
