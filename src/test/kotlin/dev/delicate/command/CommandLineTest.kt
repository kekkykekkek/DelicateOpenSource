package dev.delicate.command

import kotlin.test.Test
import kotlin.test.assertEquals

class CommandLineTest {
    private fun texts(line: String) = CommandLine.words(line).map { it.text }

    @Test
    fun `words split on spaces and remember where they start`() {
        val words = CommandLine.words("set autocrystal  place-range 5")
        assertEquals(listOf("set", "autocrystal", "place-range", "5"), words.map { it.text })
        assertEquals(listOf(0, 4, 17, 29), words.map { it.start })
    }

    @Test
    fun `a trailing space opens an empty word to complete`() {
        assertEquals(listOf("set", ""), texts("set "))
        assertEquals(4, CommandLine.words("set ").last().start)
        assertEquals(listOf(""), texts(""))
    }

    @Test
    fun `quotes keep spaces inside one word`() {
        assertEquals(listOf("set", "Nametags", "Name Color", "#FF00FF"), texts("set Nametags \"Name Color\" #FF00FF"))
        // Still typing inside the quote: the space belongs to the word.
        assertEquals(listOf("set", "place r"), texts("set \"place r"))
        assertEquals(listOf("set", "place "), texts("set \"place "))
    }

    @Test
    fun `split drops the empty word and quote wraps spaced words`() {
        assertEquals(listOf("toggle", "xray"), CommandLine.split("  toggle   xray  "))
        assertEquals("\"Place Range\"", CommandLine.quote("Place Range"))
        assertEquals("place-range", CommandLine.quote("place-range"))
    }
}
