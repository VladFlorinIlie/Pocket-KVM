package dev.pocketkvm.system

import java.awt.event.KeyEvent

/** Names of keys, by where they are on the keyboard and not by what is printed on them. */
object ScanCodes {
    private val plain: Map<Int, String> = buildMap {
        put(0x01, "Escape")
        "1234567890".forEachIndexed { i, c -> put(0x02 + i, "Digit$c") }
        put(0x0C, "Minus"); put(0x0D, "Equal"); put(0x0E, "Backspace"); put(0x0F, "Tab")
        "QWERTYUIOP".forEachIndexed { i, c -> put(0x10 + i, "Key$c") }
        put(0x1A, "BracketLeft"); put(0x1B, "BracketRight"); put(0x1C, "Enter"); put(0x1D, "ControlLeft")
        "ASDFGHJKL".forEachIndexed { i, c -> put(0x1E + i, "Key$c") }
        put(0x27, "Semicolon"); put(0x28, "Quote"); put(0x29, "Backquote"); put(0x2A, "ShiftLeft"); put(0x2B, "Backslash")
        "ZXCVBNM".forEachIndexed { i, c -> put(0x2C + i, "Key$c") }
        put(0x33, "Comma"); put(0x34, "Period"); put(0x35, "Slash"); put(0x36, "ShiftRight"); put(0x37, "NumpadMultiply")
        put(0x38, "AltLeft"); put(0x39, "Space"); put(0x3A, "CapsLock")
        for (n in 1..10) put(0x3A + n, "F$n")
        put(0x45, "Pause"); put(0x46, "ScrollLock")
        listOf(
            "Numpad7", "Numpad8", "Numpad9", "NumpadSubtract", "Numpad4", "Numpad5", "Numpad6", "NumpadAdd",
            "Numpad1", "Numpad2", "Numpad3", "Numpad0", "NumpadDecimal",
        ).forEachIndexed { i, k -> put(0x47 + i, k) }
        put(0x54, "PrintScreen") // What the key sends while Alt is down
        put(0x56, "IntlBackslash"); put(0x57, "F11"); put(0x58, "F12")
        for (n in 13..23) put(0x64 + n - 13, "F$n")
        put(0x70, "KanaMode"); put(0x73, "IntlRo"); put(0x76, "F24"); put(0x79, "Convert"); put(0x7B, "NonConvert"); put(0x7D, "IntlYen")
    }
    private val extended = mapOf(
        0x1C to "NumpadEnter", 0x1D to "ControlRight", 0x35 to "NumpadDivide", 0x36 to "ShiftRight", 0x37 to "PrintScreen", 0x38 to "AltRight",
        0x45 to "NumLock", 0x46 to "Pause", 0x47 to "Home", 0x48 to "ArrowUp", 0x49 to "PageUp", 0x4B to "ArrowLeft", 0x4D to "ArrowRight",
        0x4F to "End", 0x50 to "ArrowDown", 0x51 to "PageDown", 0x52 to "Insert", 0x53 to "Delete",
        0x5B to "MetaLeft", 0x5C to "MetaRight", 0x5D to "ContextMenu",
    )

    /** From what Windows reports to a keyboard hook. Null for keys PiKVM has no name for. */
    fun name(scan: Int, isExtended: Boolean): String? = if (isExtended) extended[scan] else plain[scan]

    private val fromAwt: Map<Int, String> = buildMap {
        for (c in 'A'..'Z') put(c.code, "Key$c")
        for (c in '0'..'9') put(c.code, "Digit$c")
        for (n in 1..12) put(KeyEvent.VK_F1 + n - 1, "F$n")
        for (n in 13..24) put(KeyEvent.VK_F13 + n - 13, "F$n")
        for (n in 0..9) put(KeyEvent.VK_NUMPAD0 + n, "Numpad$n")
        putAll(
            mapOf(
                KeyEvent.VK_ESCAPE to "Escape", KeyEvent.VK_MINUS to "Minus", KeyEvent.VK_EQUALS to "Equal", KeyEvent.VK_BACK_SPACE to "Backspace",
                KeyEvent.VK_TAB to "Tab", KeyEvent.VK_OPEN_BRACKET to "BracketLeft", KeyEvent.VK_CLOSE_BRACKET to "BracketRight", KeyEvent.VK_BACK_SLASH to "Backslash",
                KeyEvent.VK_SEMICOLON to "Semicolon", KeyEvent.VK_QUOTE to "Quote", KeyEvent.VK_BACK_QUOTE to "Backquote", KeyEvent.VK_COMMA to "Comma",
                KeyEvent.VK_PERIOD to "Period", KeyEvent.VK_SLASH to "Slash", KeyEvent.VK_SPACE to "Space", KeyEvent.VK_CAPS_LOCK to "CapsLock",
                KeyEvent.VK_NUM_LOCK to "NumLock", KeyEvent.VK_SCROLL_LOCK to "ScrollLock", KeyEvent.VK_PAUSE to "Pause", KeyEvent.VK_PRINTSCREEN to "PrintScreen",
                KeyEvent.VK_INSERT to "Insert", KeyEvent.VK_DELETE to "Delete", KeyEvent.VK_HOME to "Home", KeyEvent.VK_END to "End",
                KeyEvent.VK_PAGE_UP to "PageUp", KeyEvent.VK_PAGE_DOWN to "PageDown", KeyEvent.VK_UP to "ArrowUp", KeyEvent.VK_DOWN to "ArrowDown",
                KeyEvent.VK_LEFT to "ArrowLeft", KeyEvent.VK_RIGHT to "ArrowRight", KeyEvent.VK_CONTEXT_MENU to "ContextMenu", KeyEvent.VK_ALT_GRAPH to "AltRight",
                KeyEvent.VK_LESS to "IntlBackslash", KeyEvent.VK_MULTIPLY to "NumpadMultiply", KeyEvent.VK_ADD to "NumpadAdd",
                KeyEvent.VK_SUBTRACT to "NumpadSubtract", KeyEvent.VK_DECIMAL to "NumpadDecimal", KeyEvent.VK_DIVIDE to "NumpadDivide",
            ),
        )
    }
    private val numpadNavigation = mapOf(
        "Home" to "Numpad7", "ArrowUp" to "Numpad8", "PageUp" to "Numpad9", "ArrowLeft" to "Numpad4", "ArrowRight" to "Numpad6", "End" to "Numpad1",
        "ArrowDown" to "Numpad2", "PageDown" to "Numpad3", "Insert" to "Numpad0", "Delete" to "NumpadDecimal", "Enter" to "NumpadEnter",
    )

    /** Second best, for when there is no hook: knows only what the key means in the local layout. */
    fun name(e: KeyEvent): String? {
        val right = e.keyLocation == KeyEvent.KEY_LOCATION_RIGHT
        val name = when (e.keyCode) {
            KeyEvent.VK_ENTER -> "Enter"
            KeyEvent.VK_SHIFT -> if (right) "ShiftRight" else "ShiftLeft"
            KeyEvent.VK_CONTROL -> if (right) "ControlRight" else "ControlLeft"
            KeyEvent.VK_ALT -> if (right) "AltRight" else "AltLeft"
            KeyEvent.VK_META, KeyEvent.VK_WINDOWS -> if (right) "MetaRight" else "MetaLeft"
            else -> fromAwt[e.keyCode]
        }
        return if (e.keyLocation == KeyEvent.KEY_LOCATION_NUMPAD) numpadNavigation[name] ?: name else name
    }
}
