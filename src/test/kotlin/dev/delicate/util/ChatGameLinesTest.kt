package dev.delicate.util

import dev.delicate.util.ChatGames.Answer
import dev.delicate.util.ChatGames.Game
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChatGameLinesTest {
    private val all = Game.entries.toSet()
    private val words = ChatGames.Words(listOf("creeper", "diamond", "diamond sword", "obsidian", "netherite", "listen", "silent"))
    private val lines = ChatGameLines()
    private val question = "The first person to type this word wins!"

    /** [message] arriving [ms] milliseconds in, with [hover] as its tooltips. */
    private fun at(
        ms: Long,
        message: String,
        vararg hover: String,
    ) = lines.read(message, hover.toList(), all, words, ms)

    @Test
    fun `a word given on the line after the question is answered`() {
        // CriticalRed's ChatGames: the question, then "Word: X" on a line of its own.
        assertNull(at(0, question))
        assertEquals(Answer(Game.TYPE, "qwerty"), at(40, "Word: qwerty"))
        assertNull(at(5000, question))
        assertEquals("plokij", at(5500, "Answer: plokij")?.text)
        // Each label, for the game it fits.
        assertNull(at(10000, "Unscramble the word to win!"))
        assertEquals(Answer(Game.UNSCRAMBLE, "creeper"), at(10300, "Word: reprece"))
        assertNull(at(15000, "Unscramble the word to win!"))
        assertEquals(Answer(Game.UNSCRAMBLE, "creeper"), at(15300, "Scrambled: reprece"))
        assertNull(at(20000, "Solve this equation first to win!"))
        assertEquals(Answer(Game.MATH, "19"), at(20200, "Equation: 12 + 7"))
        assertNull(at(25000, "Be the first to solve the sum and win!"))
        assertEquals("8", at(25200, "Sum: 5 + 3")?.text)
        assertNull(at(30000, "The first person to answer this question wins!"))
        assertEquals("6", at(30200, "Question: What is 2 x 3?")?.text)
        // A label that does not fit the question is not typed.
        assertNull(at(35000, question))
        assertNull(at(35200, "Sum: banana"))
    }

    @Test
    fun `a tooltip on the next line, and a bare word in the same burst`() {
        assertNull(at(0, "First to type the word below wins!"))
        assertEquals("qwerty", at(600, "[Hover Here!]", "qwerty")?.text)
        assertNull(at(5000, question))
        assertEquals("zxcvbn", at(5030, "zxcvbn")?.text)
        // Too late for a line with nothing but the word.
        assertNull(at(10000, question))
        assertNull(at(10400, "zxcvbn"))
        // A sum on a line of its own, for a sum.
        assertNull(at(15000, "Solve this equation first to win!"))
        assertEquals("19", at(15020, "12 + 7 = ?")?.text)
    }

    @Test
    fun `a player talking is never taken for the word`() {
        // Many servers send player chat as system chat: in the same burst, inside the window, even with a one-word tooltip.
        assertNull(at(0, question))
        assertNull(at(10, "<Steve> banana", "Member"))
        assertNull(at(1000, question))
        assertNull(at(1020, "Steve: mango", "Member"))
        assertNull(at(1040, "[VIP] Steve » kiwi"))
        assertNull(at(1060, "Steve whispers to you: pear"))
        assertNull(at(1080, "<Steve> Word: grape"))
        // Whatever the server puts between name and message.
        assertNull(at(1200, "Steve ➤ hi", "Member"))
        assertNull(at(1300, "[Owner] Steve → hi", "Member"))
        assertNull(at(1400, "Steve ⋙ hi", "Member"))
        // The question is still open for the game's own line.
        assertEquals("plokij", at(1700, "Word: plokij")?.text)
    }

    @Test
    fun `a word that holds a game's end is still the word`() {
        assertNull(at(0, question))
        assertEquals("wonder", at(40, "Word: wonder")?.text)
        assertNull(at(5000, question))
        assertEquals("blended", at(5300, "Word: blended")?.text)
    }

    @Test
    fun `the game's end or a new question closes it`() {
        assertNull(at(0, question))
        assertNull(at(300, "Nobody got it in time!"))
        assertNull(at(600, "Word: qwerty"))
        // A newer question takes the place of the old one.
        assertNull(at(5000, question))
        assertNull(at(5300, "Unscramble the word to win!"))
        assertEquals(Answer(Game.UNSCRAMBLE, "creeper"), at(5600, "Word: reprece"))
        // And it waits no more than three seconds.
        assertNull(at(10000, question))
        assertNull(at(13500, "Word: qwerty"))
    }

    @Test
    fun `one message with line breaks`() {
        assertEquals("qwerty", at(0, "The first person to type this word wins!\nqwerty")?.text)
        assertEquals("asdfgh", at(5000, "The first person to type this word wins!\nWord: asdfgh")?.text)
        assertEquals("zxcvbn", at(10000, "ChatGames\nFirst to type this word wins:\nzxcvbn\nYou have 30 seconds")?.text)
        assertNull(at(15000, "The first person to type this word wins!\n<Steve> banana"))
    }

    @Test
    fun `server tips and words that cannot be used open nothing`() {
        // A join burst: a tip with a command, then short lines.
        assertNull(at(0, "First time here? Type /rules"))
        assertNull(at(10, "Enjoy!"))
        assertNull(at(20, "store.example.com"))
        assertNull(at(5000, "First to type '/kill' wins"))
        assertNull(at(5010, "qwerty"))
        assertNull(at(10000, "Unscramble 'zzqx' to win"))
        assertNull(at(10010, "Word: qwerty"))
        // Even with a question open, a line that is a command or an address is not the word.
        assertNull(at(15000, question))
        assertNull(at(15010, "/spawn"))
        assertNull(at(15020, "play.example.net"))
    }

    @Test
    fun `missing letters on the next line, and never typed with Fill off`() {
        assertNull(at(0, "Fill in the missing letters:"))
        assertEquals(Answer(Game.FILL, "Diamond"), at(20, "D_am_nd"))
        val noFill = all - Game.FILL
        assertNull(lines.read("First to type the missing letters wins:", emptyList(), noFill, words, 5000))
        assertNull(lines.read("D_am_nd", emptyList(), noFill, words, 5020))
    }

    @Test
    fun `AlmostKoi's type game - the word, then its instructions`() {
        assertNull(at(0, "SPEED TYPER"))
        assertEquals("qwerty", at(10, "Type this word: qwerty")?.text)
        assertNull(at(20, "Type the word exactly in chat to win!"))
        assertNull(at(30, "-------------------------"))
    }

    @Test
    fun `whatever solve answers alone, read answers the same`() {
        val fixtures =
            listOf(
                "[ChatGames] The first to unscramble 'reprece' wins!" to emptyList(),
                "ChatGames » Unscramble the word: dniomad" to emptyList(),
                "First to unscramble \"dmoanid wsrod\" wins" to emptyList(),
                "First to solve 12 + 7 * 3 wins \$500!" to emptyList(),
                "Math » What is 15 x 4?" to emptyList(),
                "Nobody got the last one! First to solve 5 + 3 wins" to emptyList(),
                "Type 'DelicateRules' first to win!" to emptyList(),
                "Be the first to type: obsidian" to emptyList(),
                "Type the following: XyZ123 to win" to emptyList(),
                "Unreverse 'retaw' to win!" to emptyList(),
                "First to type the letters wins!" to listOf("qwerty"),
                "First to solve the sum wins!" to listOf("12 + 7 * 3"),
                "[Reaction] Hover for the word to type!" to listOf("aB3dE5fG7h"),
                "You have 30 seconds to fill out the word: 'D_am_nd'" to emptyList(),
                "Fill in the missing letters: D__mond Sw_rd" to emptyList(),
                "Type /spawn to teleport" to emptyList(),
                "Welcome to the server!" to emptyList(),
                "First to type the letters wins!" to emptyList(),
            )
        for ((message, hover) in fixtures) {
            assertEquals(ChatGames.solve(message, all, words, hover), ChatGameLines().read(message, hover, all, words, 0), message)
        }
    }
}
