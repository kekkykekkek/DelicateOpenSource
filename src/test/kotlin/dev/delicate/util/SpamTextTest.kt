package dev.delicate.util

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpamTextTest {
    @Test
    fun `messages split on bars and drop the blanks`() {
        assertEquals(listOf("one", "two words", "three"), SpamText.messages(" one |two words|| three | "))
        assertEquals(emptyList(), SpamText.messages("  |  "))
    }

    @Test
    fun `a file gives one message per line`() {
        assertEquals(listOf("first", "second line"), SpamText.lines("first\r\n\n  second line  \n\n"))
    }

    @Test
    fun `placeholders fill in and unknown braces stay`() {
        var calls = 0
        val names = mapOf("player" to { "Me" }, "random_player" to { "P${++calls}" })
        assertEquals("Me and P1 and P2 {nope}", SpamText.fill("{player} and {random_player} and {random_player} {nope}", names))
        assertEquals("open { brace", SpamText.fill("open { brace", names))
    }

    @Test
    fun `a placeholder with nobody to stand for drops the message`() {
        assertNull(SpamText.fill("hi {random_friend}", mapOf("random_friend" to { null })))
    }

    @Test
    fun `styles leave placeholders whole`() {
        assertEquals("H3110 {player}", SpamText.style("Hello {player}", SpamText.STYLE_LEET))
        assertEquals("Hello {player}", SpamText.style("Hello {player}", SpamText.STYLE_NORMAL))
        val spaced = SpamText.style("abc {random_player}", SpamText.STYLE_SPACED, Random(1))
        assertTrue("{random_player}" in spaced, spaced)
        assertEquals("abc{random_player}", spaced.replace(" ", ""))
        val mixed = SpamText.style("delicate {player}", SpamText.STYLE_RANDOM_CASE, Random(2))
        assertEquals("delicate {player}", mixed.lowercase())
        assertTrue(mixed.endsWith("{player}"), mixed)
    }

    @Test
    fun `the suffix has capitals only when asked`() {
        val lower = SpamText.suffix(200, uppercase = false, Random(3))
        assertEquals(200, lower.length)
        assertTrue(lower.none { it.isUpperCase() }, lower)
        assertTrue(SpamText.suffix(200, uppercase = true, Random(4)).any { it.isUpperCase() })
    }

    @Test
    fun `a short message is one part`() {
        assertEquals(listOf("hello there"), SpamText.split("  hello there ", 256))
    }

    @Test
    fun `a long message splits at spaces and loses no words`() {
        val text = (1..60).joinToString(" ") { "word$it" }
        val parts = SpamText.split(text, 40)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= 40 }, parts.toString())
        assertEquals(text, parts.joinToString(" "))
    }

    @Test
    fun `a long word is cut where it has to be`() {
        val parts = SpamText.split("x".repeat(100), 30)
        assertEquals(listOf(30, 30, 30, 10), parts.map { it.length })
    }
}
