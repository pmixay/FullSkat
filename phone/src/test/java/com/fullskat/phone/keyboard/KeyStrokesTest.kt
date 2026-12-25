package com.fullskat.phone.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class KeyStrokesTest {
    private val fast = TypingPattern(delayMs = 0)

    private val code = """
        #include <map>
        int main(int argc, char **argv) {
            std::map<int, char> m{{1, 'a'}, {2, "b"[0]}};
            if (argc > 1 && m[1] != 'x') {
                printf("%d\t\"quoted\" ~ `tick` ^ | \\ @\n",
                       argc);

            }
            return foo(
                [](auto x) { return x * 2 + 1; });
        }
    """.trimIndent()

    @Test fun `plain typing gives the text`() {
        val s = KeyStrokes(fast.copy(editor = false)).build("$code\n\n")
        assertEquals(code, FakeComputer().play(s.bytes).toString())
        assertEquals(0, s.skipped)
    }

    @Test fun `every US key`() {
        val all = (32..126).map { it.toChar() }.joinToString("") + "\tx"
        assertEquals(all, FakeComputer().play(KeyStrokes(fast.copy(editor = false)).build(all).bytes).toString())
    }

    @Test fun `a code editor's own indents, brackets and suggestions leave no trace`() {
        val s = KeyStrokes(fast).build(code, "cpp")
        assertEquals(code, FakeComputer(codeEditor = true).play(s.bytes).toString())
        // Without the mode the same editor garbles it.
        assertFalse(code == FakeComputer(codeEditor = true).play(KeyStrokes(fast.copy(editor = false)).build(code).bytes).toString())
        // And the mode does no harm in a plain window.
        assertEquals(code, FakeComputer().play(s.bytes).toString())
    }

    @Test fun `python with tabs, blank lines and docstrings`() {
        val py = "def f(a,\n      b):\n\t\"\"\"Doc\n\tmore\"\"\"\n\n\tif a:\n\t\treturn {\n\t\t\t'k': [1,\n\t\t\t      2]}\n\nprint(f(1, 2))"
        assertEquals(py, FakeComputer(codeEditor = true).play(KeyStrokes(fast).build(py, "python").bytes).toString())
    }

    @Test fun `shell commands never get editor keys`() {
        val s = KeyStrokes(fast).build("cd /tmp\nls -la", "bash")
        val keys = s.bytes.filterIndexed { i, _ -> i % 2 == 1 }.map { it.toInt() }
        assertFalse(keys.any { it == KeyStrokes.ESC || it == KeyStrokes.HOME || it == KeyStrokes.END || it == KeyStrokes.BACKSPACE })
        assertEquals("cd /tmp\nls -la", FakeComputer().play(s.bytes).toString())
        // The last command waits for the user unless Enter was asked for.
        assertEquals("cd /tmp\nls -la\n", FakeComputer().play(KeyStrokes(fast.copy(enterAtEnd = true)).build("cd /tmp\nls -la", "bash").bytes).toString())
    }

    @Test fun `Russian through every layout switch, back on English at the end`() {
        val text = "x = 1; # Привет, мир: \"ёж\" №5 — это (тест)? Да.\ny = [Щ]"
        for (keys in LayoutKeys.entries - LayoutKeys.NONE) {
            val pc = FakeComputer(codeEditor = true, layoutKeys = keys)
            pc.play(KeyStrokes(fast.copy(layoutKeys = keys)).build(text).bytes)
            assertEquals("$keys", text.replace("—", "-"), pc.toString())
            assertTrue("$keys", pc.onEnglish)
        }
    }

    @Test fun `Russian in Latin letters without a layout switch`() {
        assertEquals("# Privet, Shchuka i yozh", FakeComputer().play(KeyStrokes(fast).build("# Привет, Щука и ёж").bytes).toString())
    }

    @Test fun `typographic characters become plain ones, emoji are counted out`() {
        val s = KeyStrokes(fast).build("“a” – ‘b’… x≤y → café\u00A0ﬁ\u200B 🚀ok ✓")
        assertEquals("\"a\" - 'b'... x<=y -> cafe fi ok ", FakeComputer().play(s.bytes).toString())
        assertEquals(2, s.skipped)
    }

    @Test fun `Caps Lock on the computer is taken off and put back`() {
        val pc = FakeComputer(capsLock = true)
        pc.play(KeyStrokes(fast).build("Hello", capsLock = true).bytes)
        assertEquals("Hello", pc.toString())
        assertTrue(pc.capsLock)
    }

    @Test fun `the pause comes after so many characters at once`() {
        val pc = FakeComputer()
        val s = KeyStrokes(TypingPattern(delayMs = 40, atOnce = 5, startDelayMs = 3000)).build("0123456789ab")
        pc.play(s.bytes)
        assertEquals(listOf(5, 5, 2), pc.groups)
        assertEquals(3000 + 80L, pc.waited)
        assertEquals(3080 + 12 * 7L, s.durationMs)
    }

    @Test fun `line pauses and variation`() {
        val even = FakeComputer().play(KeyStrokes(TypingPattern(delayMs = 100, linePauseMs = 1000, editor = false)).build("ab\ncd").bytes)
        assertEquals(1500L, even.waited)
        val p = TypingPattern(delayMs = 100, variation = 50, editor = false)
        val waits = KeyStrokes(p, Random(1)).build("a".repeat(400)).bytes.toList().chunked(2).filter { it[1].toInt() == 0 }.map { it[0].toInt() and 0xFF }
        assertTrue(waits.all { it in 50..150 })
        assertTrue(waits.toSet().size > 20)
        assertEquals(100.0, waits.average(), 5.0)
    }

    @Test fun `messages the board understands`() {
        assertEquals(listOf(1, 0x04, 0x03, 0x02, 0x01, 0x0A, 0), BoardProtocol.start(0x01020304, 10).map { it.toInt() })
        val status = BoardStatus.parse(byteArrayOf(1, 7, 9, 2, 5, 0, 0, 0, 4, 0, 0, 0, 0, -96, 0, 0, 1, 0, 0, 0))!!
        assertEquals(BoardStatus(1, computer = true, typing = true, capsLock = true, job = 9, stop = BoardStatus.Stop.BUTTON, received = 5, done = 4, capacity = 40960, firmware = 1), status)
        assertEquals(null, BoardStatus.parse(ByteArray(5)))
    }

    @Test fun `launch opens Run and types the command`() {
        val cmd = "pyw %USERPROFILE%\\fullskat_screen.pyw --token 0a1b2c"
        val s = KeyStrokes(fast).launch(cmd)
        // The key strokes, skipping the waits.
        val keys = (s.bytes.indices step 2).map { s.bytes[it].toInt() and 0xFF to (s.bytes[it + 1].toInt() and 0xFF) }
            .filter { it.second != KeyStrokes.OP_WAIT_MS && it.second != KeyStrokes.OP_WAIT_10MS }
        assertEquals("Win+R first", KeyStrokes.GUI to 0x15, keys.first())
        assertEquals("Enter last", 0 to KeyStrokes.ENTER, keys.last())
        // Everything after the Win+R chord, played on a computer, is the command then a newline.
        val rest = keys.drop(1).flatMap { listOf(it.first.toByte(), it.second.toByte()) }.toByteArray()
        assertEquals("$cmd\n", FakeComputer().play(rest).toString())
        assertEquals(0, s.skipped)
    }

    @Test fun `launch undoes caps lock so the token keeps its case`() {
        val s = KeyStrokes(fast).launch("token abcDEF", capsLock = true)
        val c = FakeComputer(capsLock = true)
        c.play(s.bytes)
        assertEquals("rtoken abcDEF\n", c.toString()) // "r" from Win+R, which FakeComputer types as a letter
    }
}
