package dev.delicate.plugin.impl

import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StorageAndHandlesTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `storage persists after a flush`() {
        val file = File(dir, "p.json")
        StorageImpl(file).apply {
            put("a", "1")
            put("b", "2")
            remove("b")
            flush()
        }
        val again = StorageImpl(file)
        assertEquals("1", again.get("a"))
        assertNull(again.get("b"))
        assertEquals(listOf("a"), again.keys())
    }

    @Test
    fun `storage writes at most every two seconds`() {
        var now = 0L
        val file = File(dir, "p.json")
        val storage = StorageImpl(file, clock = { now })
        storage.put("a", "1")
        storage.flushIfDue()
        assertFalse(file.exists())
        now += StorageImpl.FLUSH_NANOS
        storage.flushIfDue()
        assertTrue(file.exists())
    }

    @Test
    fun `storage has a quota`() {
        val storage = StorageImpl(File(dir, "p.json"))
        val big = "x".repeat(400_000)
        storage.put("a", big)
        storage.put("b", big)
        assertFailsWith<IllegalArgumentException> { storage.put("c", big) }
        storage.put("a", "small")
        storage.put("c", big)
        assertFailsWith<IllegalArgumentException> { storage.put("", "x") }
    }

    private class Probe : ScopedHandle() {
        fun draw() = use()
    }

    @Test
    fun `handles stop at the cap and die with their callback`() {
        val probe = Probe()
        repeat(ScopedHandle.MAX_PRIMITIVES) { assertTrue(probe.draw()) }
        assertFalse(probe.draw())
        probe.close()
        assertFailsWith<IllegalStateException> { probe.draw() }
    }

    @Test
    fun `names are checked and text is cleaned`() {
        Names.check("name", "Hello HUD")
        assertFailsWith<IllegalArgumentException> { Names.check("name", "§cFake") }
        assertFailsWith<IllegalArgumentException> { Names.check("name", "x".repeat(25)) }
        assertEquals(" cHi", Names.clean("§cHi"))
    }
}
