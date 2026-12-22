package dev.pocketkvm.system

/** Things a key combination can do in the app itself. */
enum class AppAction { FULL_SCREEN, MINI, RELEASE_MOUSE, PASTE, SELECT, MUTE_MIC }

/** Where the keys that pass the [KeyGate] end up. */
interface KeyTarget {
    /** To the remote computer. */
    fun remote(code: String, down: Boolean)
    fun releaseAll()
    fun action(a: AppAction)

    /** Presses a key on this computer, as if typed. */
    fun pressLocally(code: String)
}

/**
 * Decides for every physical key whether it goes to the remote computer, stays on this one, or is a shortcut
 * of the app. Knows nothing of Windows, so it can be tested without it.
 *
 * Keys sent to the remote computer are taken away from Windows completely. That makes a combination such as Alt Tab,
 * which should work here, a special case: Alt has already gone to the other side when Tab arrives.
 */
class KeyGate(private val target: KeyTarget) {
    data class Rules(
        /** Alt Tab, the Windows key and so on go to the remote computer too. */
        val systemKeysRemote: Boolean = false,
        val appShortcuts: Boolean = true,
        /** Windows gets Caps Lock as well, so both computers agree on it. */
        val shareCaps: Boolean = false,
        /** Null when there is none. */
        val muteKey: Mute? = Mute("KeyM", setOf(CTRL, ALT, SHIFT)),
    )

    data class Mute(val code: String, val mods: Set<String>)

    @Volatile var rules = Rules()

    private val remote = HashSet<String>()
    /** Keys whose press was used up here, so their release has to be too. */
    private val eaten = HashSet<String>()
    /** Until every modifier is up again, the keys belong to this computer. */
    private var local = false
    private val held = HashSet<String>()

    /** Returns true when Windows must not see this key. Held keys repeat; the remote computer does that by itself. */
    @Synchronized fun key(code: String, down: Boolean): Boolean {
        val repeat = down && !held.add(code)
        if (!down) held -= code
        val mods = held.mapNotNullTo(HashSet()) { MODIFIERS[it] }

        if (local) {
            eaten -= code
            if (mods.isEmpty()) local = false
            return false
        }
        if (!down) {
            if (eaten.remove(code)) return true
            if (!remote.remove(code)) return false // Pressed before the app had the keyboard
            target.remote(code, false)
            return !shared(code)
        }
        if (repeat) return (code in remote && !shared(code)) || code in eaten

        shortcut(code, mods)?.let { a ->
            letGo()
            eaten += code
            target.action(a)
            return true
        }
        if (staysHere(code, mods)) {
            letGo()
            // Windows hasn't seen the modifiers yet, because they were taken away from it
            held.filter { it != code && it in MODIFIERS }.forEach(target::pressLocally)
            local = true
            return false
        }
        remote += code
        target.remote(code, true)
        return !shared(code)
    }

    private fun shared(code: String) = code == "CapsLock" && rules.shareCaps

    private fun shortcut(code: String, mods: Set<String>): AppAction? {
        val r = rules
        r.muteKey?.let { if (code == it.code && mods == it.mods) return AppAction.MUTE_MIC }
        if (!r.appShortcuts || mods != setOf(CTRL, ALT, SHIFT)) return null
        return when (code) {
            "KeyF" -> AppAction.FULL_SCREEN
            "KeyW" -> AppAction.MINI
            "KeyZ" -> AppAction.RELEASE_MOUSE
            "KeyV" -> AppAction.PASTE
            "KeyC" -> AppAction.SELECT
            else -> null
        }
    }

    private fun staysHere(code: String, mods: Set<String>): Boolean {
        // Windows locks this computer whatever a program does, so the remote one shouldn't lock along with it
        if (code == "KeyL" && mods == setOf(META)) return true
        if (rules.systemKeysRemote) return false
        return MODIFIERS[code] == META || (ALT in mods && code in setOf("Tab", "Escape")) || (CTRL in mods && code == "Escape")
    }

    /** The remote computer sees everything released; the keys still held here count as used up. */
    private fun letGo() {
        eaten += remote
        remote.clear()
        target.releaseAll()
    }

    /** The app lost the keyboard: forget it all. */
    @Synchronized fun reset() {
        remote.clear()
        eaten.clear()
        held.clear()
        local = false
        target.releaseAll()
    }

    companion object {
        const val CTRL = "Ctrl"
        const val ALT = "Alt"
        const val SHIFT = "Shift"
        const val META = "Win"
        val MODIFIERS = mapOf(
            "ControlLeft" to CTRL, "ControlRight" to CTRL, "AltLeft" to ALT, "AltRight" to ALT,
            "ShiftLeft" to SHIFT, "ShiftRight" to SHIFT, "MetaLeft" to META, "MetaRight" to META,
        )
    }
}
