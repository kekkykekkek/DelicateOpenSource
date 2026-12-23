package dev.delicate.config

import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImportSourceTest {
    private val noFiles: (String) -> Boolean = { false }

    @Test
    fun `crystals is a file or a profile name, never a short code`() {
        assertEquals(ImportSource.Clipboard("crystals"), ImportSource.of("crystals", noFiles))
        assertEquals(ImportSource.SharedFile("crystals"), ImportSource.of("crystals") { it == "crystals" })
        assertEquals(ImportSource.Clipboard("CRYSTA1S"), ImportSource.of("CRYSTA1S", noFiles))
        assertEquals(ImportSource.ShortCode("7K2QX9MD"), ImportSource.of("7K2Q-X9MD", noFiles))
        assertEquals(ImportSource.ShortCode("7K2QX9MD"), ImportSource.of("7k2q-x9md", noFiles))
        assertEquals(ImportSource.Clipboard(null), ImportSource.of(null, noFiles))
    }

    @Test
    fun `confirm is the last word, or comes before a preview id`() {
        val code = ImportRequest.of(listOf("7K2Q-X9MD", "confirm"), noFiles)
        assertEquals(ImportSource.ShortCode("7K2QX9MD"), code.source)
        assertTrue(code.confirm)
        assertNull(code.id)

        val clipboard = ImportRequest.of(listOf("CONFIRM"), noFiles)
        assertEquals(ImportSource.Clipboard(null), clipboard.source)
        assertTrue(clipboard.confirm)

        val linked = ImportRequest.of(listOf("confirm", "3f2a9c"), noFiles)
        assertEquals(ImportSource.Clipboard(null), linked.source)
        assertTrue(linked.confirm)
        assertEquals("3f2a9c", linked.id)

        assertFalse(ImportRequest.of(listOf("crystals"), noFiles).confirm)
    }

    @Test
    fun `a short code on the clipboard is fetched, not decoded`() {
        assertEquals(ImportSource.ShortCode("7K2QX9MD"), ImportSource.pasted(" 7K2Q-X9MD\n"))
        assertIs<ImportSource.Pasted>(ImportSource.pasted("DLC1:abc"))
    }

    private fun pending(
        source: ImportSource,
        id: String,
    ): Pending {
        val plan = ImportPlan.build(JsonParser.parseString("""{"format":1,"client":"Delicate","modules":{}}""").asJsonObject, emptyList()) { _, _ -> false }
        return Pending(source, id, plan, ImportPreview.of(plan, "shared"), "shared", madeAt = 0)
    }

    @Test
    fun `confirm applies only the preview it names, within five minutes`() {
        val code = pending(ImportSource.ShortCode("AAAABBBB"), "aaaaaa")
        assertTrue(code.matches(ImportSource.ShortCode("AAAABBBB"), null, 299_999))
        assertFalse(code.matches(ImportSource.ShortCode("AAAABBBB"), null, 300_001))
        assertFalse(code.matches(ImportSource.ShortCode("CCCCDDDD"), null, 1))
        assertFalse(code.matches(ImportSource.Clipboard(null), null, 1))

        // Clipboard A was previewed, then clipboard B: only B is pending now, and A's old Apply link names A's id.
        val b = pending(ImportSource.Clipboard(null), "bbbbbb")
        assertFalse(b.matches(ImportSource.Clipboard(null), "aaaaaa", 1))
        assertTrue(b.matches(ImportSource.Clipboard(null), "bbbbbb", 1))
    }

    @Test
    fun `profile names never collide, whatever the case, and never take a reserved name`() {
        assertEquals("Shared-2", uniqueProfile("Shared", listOf("shared")) { false })
        assertEquals("accounts-2", uniqueProfile("accounts", emptyList()) { it.equals("accounts", ignoreCase = true) })
        assertEquals("kxyz", uniqueProfile("§kx/../y z", emptyList()) { false })
        assertEquals("shared", uniqueProfile("", emptyList()) { false })
        assertEquals(32, uniqueProfile("a".repeat(40), emptyList()) { false }.length)
    }
}
