package dev.pocketkvm.core

/** One key of a US layout: the physical key plus whether Shift is needed. */
data class KeyStroke(val code: String, val shift: Boolean = false)

object Keys {
    val all: Set<String> = KEY_TABLE.keys

    // Linux reports the Menu key as KEY_COMPOSE, kvmd names it KEY_CONTEXT_MENU.
    private val byScanCode: Map<Int, String> =
        KEY_TABLE.entries.associate { (name, code) -> code to name } + (127 to "ContextMenu")

    /** Name for a Linux evdev code, which is what Android's `KeyEvent.scanCode` carries. */
    fun fromScanCode(scanCode: Int): String? = byScanCode[scanCode]

    val modifiers: Set<String> = setOf(
        "ControlLeft", "ShiftLeft", "AltLeft", "MetaLeft",
        "ControlRight", "ShiftRight", "AltRight", "MetaRight",
    )

    private val labels = mapOf(
        "ControlLeft" to "Ctrl", "ControlRight" to "R Ctrl", "ShiftLeft" to "Shift", "ShiftRight" to "R Shift",
        "AltLeft" to "Alt", "AltRight" to "AltGr", "MetaLeft" to "Win", "MetaRight" to "R Win",
        "Escape" to "Esc", "Delete" to "Del", "Insert" to "Ins", "PageUp" to "PgUp", "PageDown" to "PgDn",
        "ArrowUp" to "↑", "ArrowDown" to "↓", "ArrowLeft" to "←", "ArrowRight" to "→",
        "PrintScreen" to "PrtSc", "ContextMenu" to "Menu", "CapsLock" to "Caps",
    )

    fun label(code: String): String =
        labels[code] ?: code.removePrefix("Key").removePrefix("Digit")

    private val usLayout: Map<Char, KeyStroke> = buildMap {
        for (c in 'a'..'z') {
            put(c, KeyStroke("Key${c.uppercaseChar()}"))
            put(c.uppercaseChar(), KeyStroke("Key${c.uppercaseChar()}", shift = true))
        }
        "1234567890".forEach { put(it, KeyStroke("Digit$it")) }
        "!@#$%^&*()".forEachIndexed { i, c -> put(c, KeyStroke("Digit${(i + 1) % 10}", shift = true)) }
        listOf(
            Triple('-', '_', "Minus"), Triple('=', '+', "Equal"), Triple('[', '{', "BracketLeft"),
            Triple(']', '}', "BracketRight"), Triple('\\', '|', "Backslash"), Triple(';', ':', "Semicolon"),
            Triple('\'', '"', "Quote"), Triple('`', '~', "Backquote"), Triple(',', '<', "Comma"),
            Triple('.', '>', "Period"), Triple('/', '?', "Slash"),
        ).forEach { (plain, shifted, code) ->
            put(plain, KeyStroke(code))
            put(shifted, KeyStroke(code, shift = true))
        }
        put(' ', KeyStroke("Space"))
        put('\n', KeyStroke("Enter"))
        put('\t', KeyStroke("Tab"))
    }

    /** Keystroke for [c] on a US layout, or null when the layout has no such character. */
    fun forChar(c: Char): KeyStroke? = usLayout[c]
}
