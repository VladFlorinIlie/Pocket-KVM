package dev.pocketkvm

import dev.pocketkvm.core.Keys
import dev.pocketkvm.system.AppAction
import dev.pocketkvm.system.KeyGate
import dev.pocketkvm.system.KeyTarget
import dev.pocketkvm.system.KeyboardHook
import dev.pocketkvm.system.ScanCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who gets which key. Windows itself is played by [windows], which sees only what the gate lets through. */
class KeyGateTest {
    private val log = ArrayList<String>()
    private val windows = ArrayList<String>()
    private val gate = KeyGate(object : KeyTarget {
        override fun remote(code: String, down: Boolean) { log += code + if (down) "+" else "-" }
        override fun releaseAll() { log += "release" }
        override fun action(a: AppAction) { log += a.name }
        override fun pressLocally(code: String) { windows += "$code+" }
    })

    private fun down(vararg k: String) = k.forEach { if (!gate.key(it, true)) windows += "$it+" }
    private fun up(vararg k: String) = k.forEach { if (!gate.key(it, false)) windows += "$it-" }

    @Test fun `every app shortcut does its thing and reaches neither computer`() {
        for ((key, does) in listOf("KeyF" to "FULL_SCREEN", "KeyW" to "MINI", "KeyZ" to "RELEASE_MOUSE", "KeyV" to "PASTE", "KeyC" to "SELECT", "KeyM" to "MUTE_MIC")) {
            log.clear(); windows.clear()
            down("ControlLeft", "AltLeft", "ShiftLeft")
            log.clear()
            down(key); up(key, "ShiftLeft", "AltLeft", "ControlLeft")
            assertEquals(listOf("release", does), log)
            assertEquals(emptyList<String>(), windows)
        }
    }

    @Test fun `typing goes to the remote computer only`() {
        down("ShiftLeft", "KeyA"); up("KeyA", "ShiftLeft")
        assertEquals(listOf("ShiftLeft+", "KeyA+", "KeyA-", "ShiftLeft-"), log)
        assertTrue(windows.isEmpty())
    }

    @Test fun `held keys are sent once`() {
        down("KeyA", "KeyA", "KeyA"); up("KeyA")
        assertEquals(listOf("KeyA+", "KeyA-"), log)
        assertTrue(windows.isEmpty())
    }

    @Test fun `alt tab works here in a window, and leaves nothing pressed there`() {
        down("AltLeft", "Tab"); up("Tab"); down("Tab"); up("Tab", "AltLeft")
        assertEquals(listOf("AltLeft+", "release"), log)
        assertEquals("Windows sees a complete Alt Tab", listOf("AltLeft+", "Tab+", "Tab-", "Tab+", "Tab-", "AltLeft-"), windows)
        log.clear(); windows.clear()
        down("KeyB"); up("KeyB")
        assertEquals("afterwards keys go to the remote computer again", listOf("KeyB+", "KeyB-"), log)
    }

    @Test fun `the windows key stays here with everything pressed together with it`() {
        down("MetaLeft", "KeyE"); up("KeyE", "MetaLeft")
        assertEquals(listOf("MetaLeft+", "KeyE+", "KeyE-", "MetaLeft-"), windows)
        assertEquals(listOf("release"), log)
    }

    @Test fun `ctrl esc opens the start menu here`() {
        down("ControlLeft", "Escape"); up("Escape", "ControlLeft")
        assertEquals(listOf("ControlLeft+", "Escape+", "Escape-", "ControlLeft-"), windows)
    }

    @Test fun `with system keys on, all of that goes to the remote computer`() {
        gate.rules = KeyGate.Rules(systemKeysRemote = true)
        down("AltLeft", "Tab"); up("Tab", "AltLeft"); down("MetaLeft"); up("MetaLeft")
        assertEquals(listOf("AltLeft+", "Tab+", "Tab-", "AltLeft-", "MetaLeft+", "MetaLeft-"), log)
        assertTrue(windows.isEmpty())
    }

    @Test fun `win L locks this computer and not both`() {
        gate.rules = KeyGate.Rules(systemKeysRemote = true)
        down("MetaLeft", "KeyL")
        assertFalse("KeyL+" in log)
        assertEquals(listOf("MetaLeft+", "KeyL+"), windows)
    }

    @Test fun `alt F4 closes the program over there`() {
        down("AltLeft", "F4"); up("F4", "AltLeft")
        assertEquals(listOf("AltLeft+", "F4+", "F4-", "AltLeft-"), log)
    }

    @Test fun `app shortcuts act here and release the keys there`() {
        down("ControlLeft", "AltLeft", "ShiftLeft", "KeyF")
        assertEquals(listOf("ControlLeft+", "AltLeft+", "ShiftLeft+", "release", "FULL_SCREEN"), log)
        up("KeyF", "ShiftLeft", "AltLeft", "ControlLeft")
        assertEquals("their release is used up as well", 5, log.size)
        assertTrue(windows.isEmpty())
    }

    @Test fun `the shortcut can be repeated without letting go of the modifiers`() {
        down("ControlLeft", "AltLeft", "ShiftLeft", "KeyM"); up("KeyM"); down("KeyM")
        assertEquals(2, log.count { it == "MUTE_MIC" })
    }

    @Test fun `app shortcuts can be turned off`() {
        gate.rules = KeyGate.Rules(appShortcuts = false, muteKey = null)
        down("ControlLeft", "AltLeft", "ShiftLeft", "KeyF", "KeyM")
        assertTrue(log.containsAll(listOf("KeyF+", "KeyM+")))
    }

    @Test fun `alt gr is not ctrl alt`() {
        gate.rules = KeyGate.Rules(muteKey = KeyGate.Mute("KeyM", setOf(KeyGate.CTRL, KeyGate.ALT)))
        down("AltRight", "KeyM")
        assertEquals(listOf("AltRight+", "KeyM+"), log)
    }

    @Test fun `a key pressed before the app got the keyboard isn't half sent`() {
        up("AltLeft")
        assertTrue(log.isEmpty())
        assertEquals(listOf("AltLeft-"), windows)
    }

    @Test fun `losing the keyboard forgets everything`() {
        down("ControlLeft", "KeyA")
        gate.reset()
        log.clear()
        down("KeyB")
        assertEquals("ctrl is no longer counted as held", listOf("KeyB+"), log)
    }

    @Test fun `caps lock reaches both computers when they should agree`() {
        gate.rules = KeyGate.Rules(shareCaps = true)
        down("CapsLock"); up("CapsLock")
        assertEquals(listOf("CapsLock+", "CapsLock-"), log)
        assertEquals(listOf("CapsLock+", "CapsLock-"), windows)
    }

    // ---- Names of keys ------------------------------------------------------------------------------------------

    private fun name(vk: Int, scan: Int, ext: Boolean = false) = KeyboardHook.name(vk, scan, ext)

    @Test fun `keys are named by position, whatever the layout`() {
        assertEquals("KeyY", name('Z'.code, 0x15)) // German Z
        assertEquals("NumLock", name(0x90, 0x45, true))
        assertEquals("Pause", name(0x13, 0x45))
        assertEquals("Pause", name(0x03, 0x46, true)) // Ctrl Pause
        assertEquals("ScrollLock", name(0x91, 0x46))
        assertEquals("PrintScreen", name(0x2C, 0x54)) // Alt PrtSc
        assertEquals("ShiftRight", name(0xA1, 0x36, true))
        assertEquals("NumpadEnter", name(0x0D, 0x1C, true))
        assertEquals("Numpad4", name(0x25, 0x4B)) // With Num Lock off
        assertEquals("ArrowLeft", name(0x25, 0x4B, true))
        assertEquals("AltRight", name(0xA5, 0x38, true))
        assertNull("the ctrl Windows adds to AltGr", name(0xA2, KeyboardHook.FAKE_CTRL))
        assertNull("volume stays here", name(0xAF, 0x30, true))
    }

    @Test fun `every name is one PiKVM knows`() {
        for (scan in 0..0xFF) for (ext in listOf(false, true)) ScanCodes.name(scan, ext)?.let { assertTrue(it, it in Keys.all) }
        val reachable = (0..0xFF).flatMap { listOfNotNull(ScanCodes.name(it, false), ScanCodes.name(it, true)) }.toSet()
        assertEquals("only what no PC keyboard sends is missing", setOf("Power", "AudioVolumeMute", "AudioVolumeUp", "AudioVolumeDown"), Keys.all - reachable)
    }
}
