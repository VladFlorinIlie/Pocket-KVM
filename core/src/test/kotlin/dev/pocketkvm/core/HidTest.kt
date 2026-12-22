package dev.pocketkvm.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HidProtocolTest {
    @Test fun `encodes like the web client`() {
        assertArrayEquals(byteArrayOf(1, 1) + "KeyA".toByteArray(), HidProtocol.encode(HidEvent.Key("KeyA", true)))
        assertArrayEquals(byteArrayOf(1, 3) + "KeyA".toByteArray(), HidProtocol.encode(HidEvent.Key("KeyA", true, finish = true)))
        assertArrayEquals(byteArrayOf(2, 0) + "right".toByteArray(), HidProtocol.encode(HidEvent.Button(MouseButton.RIGHT, false)))
        assertArrayEquals(byteArrayOf(3, 0x12, 0x34, 0x80.toByte(), 0), HidProtocol.encode(HidEvent.Move(0x1234, -32768)))
        assertArrayEquals(
            byteArrayOf(4, 1, 5, -6, 127, -127),
            HidProtocol.encode(HidEvent.Relative(listOf(Delta(5, -6), Delta(500, -500)), squash = true)),
        )
        assertArrayEquals(byteArrayOf(5, 0, 0, -3), HidProtocol.encode(HidEvent.Wheel(Delta(0, -3))))
    }

    @Test fun `picture corners map to the full absolute range`() {
        assertEquals(HidEvent.Move(-32768, -32768), HidProtocol.absolute(0f, 0f))
        assertEquals(HidEvent.Move(32767, 32767), HidProtocol.absolute(1f, 1f))
        assertEquals(HidEvent.Move(32767, -32768), HidProtocol.absolute(3f, -1f))
    }

    @Test fun `every printable ASCII character has a keystroke that PiKVM knows`() {
        for (c in ' '..'~') assertTrue("no key for '$c'", Keys.forChar(c)?.code in Keys.all)
        assertNull(Keys.forChar('ă'))
    }

    @Test fun `scan codes`() {
        assertEquals("KeyQ", Keys.fromScanCode(16))
        assertEquals("ContextMenu", Keys.fromScanCode(127))
        assertNull(Keys.fromScanCode(9999))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class HidInputTest {
    private val sent = ArrayList<HidEvent>()
    private var opts = InputOptions()

    private fun TestScope.input(caps: () -> Boolean? = { null }) =
        HidInput(this, { opts }, caps, now = { testScheduler.currentTime + 10_000 }) { sent += it }

    /** `KeyA+` for down, `KeyA-` for up. */
    private fun keys() = sent.filterIsInstance<HidEvent.Key>().joinToString(" ") { it.code + if (it.down) "+" else "-" }

    @Test fun `types with shift only where needed`() = runTest {
        assertEquals("", input().type("aB"))
        assertEquals("KeyA+ KeyA- ShiftLeft+ KeyB+ KeyB- ShiftLeft-", keys())
    }

    @Test fun `hands back characters the layout lacks`() = runTest {
        assertEquals("ăț", input().type("ăaț"))
        assertEquals("KeyA+ KeyA-", keys())
    }

    @Test fun `one-shot modifier covers one key, locked stays`() = runTest {
        val h = input()
        h.latch("ControlLeft")
        h.type("c")
        assertEquals("ControlLeft+ KeyC+ KeyC- ControlLeft-", keys())
        assertTrue(h.latches.value.isEmpty())
        sent.clear()
        h.latch("AltLeft", lock = true)
        h.tap("Tab"); h.tap("Tab")
        assertEquals("AltLeft+ Tab+ Tab- Tab+ Tab-", keys())
        h.latch("AltLeft")
        assertEquals("AltLeft-", keys().substringAfterLast(' '))
    }

    @Test fun `latched ctrl applies to a click too`() = runTest {
        val h = input()
        h.latch("ControlLeft")
        h.click(MouseButton.LEFT)
        assertEquals(
            listOf(
                HidEvent.Key("ControlLeft", true), HidEvent.Button(MouseButton.LEFT, true),
                HidEvent.Button(MouseButton.LEFT, false), HidEvent.Key("ControlLeft", false),
            ),
            sent,
        )
    }

    @Test fun `shortcut releases in reverse, even when cancelled`() = runTest {
        val h = input()
        h.shortcut(listOf("ControlLeft", "AltLeft", "Delete"))
        assertEquals("ControlLeft+ AltLeft+ Delete+ Delete- AltLeft- ControlLeft-", keys())
        sent.clear()
        val job = launch { h.shortcut(listOf("ControlLeft", "KeyW")) }
        runCurrent()
        job.cancel()
        runCurrent()
        assertEquals("ControlLeft+ ControlLeft-", keys())
    }

    @Test fun `bad link mode asks the server to finish keys`() = runTest {
        opts = InputOptions(badLink = true)
        input().tap("KeyA")
        assertTrue((sent[0] as HidEvent.Key).finish)
    }

    @Test fun `muting stops sending but not recording`() = runTest {
        opts = InputOptions(muted = true)
        val recorded = ArrayList<HidEvent>()
        input().apply { recorder = { recorded += it } }.tap("KeyA")
        assertTrue(sent.isEmpty())
        assertEquals(2, recorded.size)
    }

    @Test fun `swaps ctrl and caps`() = runTest {
        opts = InputOptions(swapCtrlCaps = true)
        input().apply { hardwareKey("CapsLock", true); hardwareKey("CapsLock", false) }
        assertEquals("ControlLeft+ ControlLeft-", keys())
    }

    @Test fun `caps lock is synced once from a hardware keyboard`() = runTest {
        opts = InputOptions(syncCaps = true)
        val h = input(caps = { false })
        h.hardwareKey("KeyA", true, capsOn = true); h.hardwareKey("KeyA", false, capsOn = true)
        h.hardwareKey("KeyB", true, capsOn = true)
        assertEquals("CapsLock+ CapsLock- KeyA+ KeyA- KeyB+", keys())
    }

    @Test fun `shortcut key builds a combination one key at a time`() = runTest {
        val h = input()
        fun press(c: String) { h.hardwareKey(c, true); h.hardwareKey(c, false) }
        press("ControlRight")
        assertEquals(emptyList<String>(), h.magic.value)
        press("AltLeft")
        assertEquals(listOf("AltLeft"), h.magic.value)
        press("Tab")
        assertEquals("AltLeft+ Tab+ Tab- AltLeft-", keys())
        assertNull(h.magic.value)
    }

    @Test fun `holding the shortcut key repeats the last key`() = runTest {
        val h = input()
        h.hardwareKey("ControlRight", true)
        h.hardwareKey("AltLeft", true); h.hardwareKey("AltLeft", false)
        repeat(2) { h.hardwareKey("Tab", true); h.hardwareKey("Tab", false) }
        h.hardwareKey("ControlRight", false)
        assertEquals("AltLeft+ Tab+ Tab- Tab+ Tab- AltLeft-", keys())
    }

    @Test fun `double press of the shortcut key cancels`() = runTest {
        val h = input()
        repeat(2) { h.hardwareKey("ControlRight", true); h.hardwareKey("ControlRight", false) }
        assertNull(h.magic.value)
        assertTrue(sent.isEmpty())
    }

    @Test fun `moves are merged to one packet per interval and flushed before a click`() = runTest {
        val h = input()
        h.moveTo(0f, 0f)
        h.moveTo(0.2f, 0f); h.moveTo(1f, 1f)
        assertEquals(1, sent.size)
        advanceTimeBy(11)
        assertEquals(listOf(HidEvent.Move(-32768, -32768), HidEvent.Move(32767, 32767)), sent)
        h.moveTo(0f, 0f)
        h.click(MouseButton.LEFT)
        assertEquals(HidEvent.Move(-32768, -32768), sent[2])
        assertEquals(HidEvent.Button(MouseButton.LEFT, true), sent[3])
    }

    @Test fun `slow relative movement is not lost to rounding`() = runTest {
        opts = InputOptions(mouseIntervalMs = 0)
        val h = input()
        repeat(10) { h.moveBy(0.4f, -0.4f) }
        val sum = sent.filterIsInstance<HidEvent.Relative>().flatMap { it.deltas }
        assertEquals(4, sum.sumOf { it.x })
        assertEquals(-4, sum.sumOf { it.y })
    }

    @Test fun `fast relative movement is split, not clipped`() = runTest {
        input().moveBy(300f, 0f)
        assertEquals(300, (sent[0] as HidEvent.Relative).deltas.sumOf { it.x })
        assertTrue((sent[0] as HidEvent.Relative).deltas.all { it.x <= 127 })
    }

    @Test fun `releaseAll leaves nothing pressed`() = runTest {
        val h = input()
        h.latch("ControlLeft", lock = true)
        h.key("KeyA", true)
        h.button(MouseButton.LEFT, true)
        h.releaseAll()
        val down = HashSet<Any>()
        sent.forEach {
            when (it) {
                is HidEvent.Key -> if (it.down) down += it.code else down -= it.code
                is HidEvent.Button -> if (it.down) down += it.button else down -= it.button
                else -> {}
            }
        }
        assertTrue("still down: $down", down.isEmpty())
        assertTrue(h.latches.value.isEmpty())
    }

    @Test fun `scroll direction can be reversed`() = runTest {
        opts = InputOptions(reverseScrollY = true)
        input().scroll(0, 2)
        assertEquals(HidEvent.Wheel(Delta(0, -2)), sent.single())
    }
}

class ImeBufferTest {
    private val out = StringBuilder()
    private val b = ImeBuffer({ n -> repeat(n) { out.append('<') } }, { out.append(it) })

    @Test fun `word grows letter by letter`() {
        b.compose("h"); b.compose("he"); b.compose("hel"); b.commit("hel"); b.commit(" ")
        assertEquals("hel ", out.toString())
    }

    @Test fun `autocorrect replaces only the changed end`() {
        b.compose("teh"); b.commit("the ")
        assertEquals("teh<<he ", out.toString())
    }

    @Test fun `deleting inside and after a word`() {
        b.compose("abc"); b.compose("ab"); b.finish(); b.delete(1)
        assertEquals("abc<<", out.toString())
    }

    @Test fun `emoji counts as one`() {
        b.compose("😀"); b.compose("")
        assertEquals("😀<", out.toString())
    }
}
