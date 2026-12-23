package dev.delicate.util

import dev.delicate.util.ChatGames.Game
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatGamesTest {
    private val all = Game.entries.toSet()
    private val words = ChatGames.Words(listOf("creeper", "diamond", "diamond sword", "obsidian", "netherite", "listen", "silent"))

    private fun answer(
        message: String,
        vararg hover: String,
    ) = ChatGames.solve(message, all, words, hover.toList())

    @Test
    fun `unscrambles a quoted word, a word after a colon and a phrase`() {
        assertEquals(ChatGames.Answer(Game.UNSCRAMBLE, "creeper"), answer("[ChatGames] The first to unscramble 'reprece' wins!"))
        assertEquals(ChatGames.Answer(Game.UNSCRAMBLE, "diamond"), answer("ChatGames » Unscramble the word: dniomad"))
        assertEquals(ChatGames.Answer(Game.UNSCRAMBLE, "diamond sword"), answer("First to unscramble \"dmoanid wsrod\" wins"))
        assertEquals(ChatGames.Answer(Game.UNSCRAMBLE, "DIAMOND"), answer("Unscramble the word: DNIOMAD"))
    }

    @Test
    fun `an unscramble never answers with the scrambled word itself`() {
        assertEquals("silent", answer("First to unscramble 'listen' wins")?.text)
        assertNull(answer("Unscramble 'zzqx' to win"))
    }

    @Test
    fun `solves sums in the usual order`() {
        assertEquals(ChatGames.Answer(Game.MATH, "33"), answer("First to solve 12 + 7 * 3 wins \$500!"))
        assertEquals("60", answer("Math » What is 15 x 4?")?.text)
        assertEquals("4", answer("Solve (8 + 4) / 3 first to win")?.text)
        assertEquals("3.5", answer("What is 7 / 2?")?.text)
        assertEquals("12", answer("What's 9 - -3?")?.text)
        assertEquals("42", answer("Quick maths! 6 × 7 = ?")?.text)
        assertEquals("8", answer("Solve: 5+3")?.text)
    }

    @Test
    fun `types and reverses what it is shown`() {
        assertEquals(ChatGames.Answer(Game.TYPE, "DelicateRules"), answer("Type 'DelicateRules' first to win!"))
        assertEquals("obsidian", answer("Be the first to type: obsidian")?.text)
        assertEquals("XyZ123", answer("Type the following: XyZ123 to win")?.text)
        assertEquals("emerald", answer("It's quick: type 'emerald' to win")?.text)
        // A word the game marks is typed even when a guess would pass it over.
        assertEquals("click", answer("First to type 'click' wins!")?.text)
        assertEquals(ChatGames.Answer(Game.REVERSE, "water"), answer("Unreverse 'retaw' to win!"))
    }

    @Test
    fun `colour codes and hidden characters are taken out`() {
        assertEquals("netherite", answer("§6First to type §e'netherite'§6!")?.text)
        assertEquals("obsidian", answer("First to type 'ob​sidian'")?.text)
    }

    @Test
    fun `server tips and plain chat are left alone`() {
        assertNull(answer("Type /spawn to teleport"))
        assertNull(answer("Welcome to the server!"))
        assertNull(answer("Server restart at 12:00"))
        assertNull(answer("First to type '/kill' wins"))
        assertNull(answer("Reverse your elytra before landing"))
    }

    @Test
    fun `games switched off are not answered`() {
        assertNull(ChatGames.solve("First to solve 2 + 2 wins", setOf(Game.TYPE), words))
        assertNull(ChatGames.solve("Type 'obsidian' first to win", setOf(Game.MATH), words))
    }

    @Test
    fun `a game's end is read, and the answer it gives away`() {
        assertTrue(ChatGames.ended("Player123 won the chat game!"))
        assertTrue(ChatGames.ended("Time's up! Nobody got it."))
        assertFalse(ChatGames.ended("First to unscramble 'reprece' wins!"))
        assertEquals("creeper", ChatGames.revealed("Nobody got it! The word was 'creeper'."))
        assertNull(ChatGames.revealed("Welcome back!"))
    }

    @Test
    fun `everyday words unscramble out of the box`() {
        val everyday = ChatGames.Words(ChatGames.COMMON_WORDS)
        assertEquals("pineapple", ChatGames.solve("First to unscramble 'aelppnipe' wins", all, everyday)?.text)
        assertEquals("birthday", ChatGames.solve("Unscramble: yahdtbir", all, everyday)?.text)
    }

    @Test
    fun `the question's own wording is never typed`() {
        // The reported case: the word was only in the tooltip, and "wins" went out instead.
        assertNull(answer("First to type the letters wins!"))
        assertNull(answer("First to type the letter or solve the letter wins!"))
        assertNull(answer("First to type the word shown wins!"))
        assertNull(answer("ChatGames: Be the first to type the letters!"))
        assertNull(answer("First to type the word backwards wins!"))
        assertNull(answer("Unscramble the letters below to win!"))
        assertNull(answer("First to type [hover] wins!"))
        assertNull(answer("First to type: the letters"))
        assertNull(answer("Type 'first' to win"))
        assertNull(answer("Be the first to type this word: here"))
        // Words that only describe the answer: RareHyperIon's multiple choice, a "hidden word".
        assertNull(answer("MULTIPLE CHOICE Type the correct letter! Which game has creepers? A. Chess B. Minecraft"))
        assertNull(answer("Be the first to type the hidden word!"))
    }

    @Test
    fun `a word shown only in the tooltip is answered`() {
        assertEquals(ChatGames.Answer(Game.TYPE, "qwerty"), answer("First to type the letters wins!", "qwerty"))
        assertEquals("qwerty", answer("First to type the letters wins!", "§eqwerty")?.text)
        assertEquals("qwerty", answer("First to type the letters wins!", "§6Chat Game\n§7Word: §fqwerty")?.text)
        assertEquals("qwerty", answer("First to type the word shown wins!", "qwerty")?.text)
        assertEquals("qwerty", answer("ChatGames: Be the first to type the letters!", "qwerty")?.text)
        assertEquals("qwerty", answer("[12:30] First to type the word in the hover wins!", "qwerty")?.text)
        assertEquals(ChatGames.Answer(Game.REVERSE, "water"), answer("First to type the word backwards wins!", "retaw"))
        assertEquals(ChatGames.Answer(Game.UNSCRAMBLE, "creeper"), answer("Unscramble the word in the hover!", "reprece"))
        // A word the line itself gives still wins over a tooltip.
        assertEquals("obsidian", answer("First to type 'obsidian' wins!", "qwerty")?.text)
    }

    @Test
    fun `real plugins' lines`() {
        // ChatReaction: the word, or the scrambled word, only in the tooltip.
        assertEquals("aB3dE5fG7h", answer("[Reaction] Hover for the word to type!", "aB3dE5fG7h")?.text)
        assertEquals("creeper", answer("[Reaction] Hover for the word to unscramble!", "reprece")?.text)
        assertNull(answer("[Reaction] Hover for the word to type!"))
        // React: the tooltip is on the middle part of the line only.
        assertEquals("example", answer("!! Hover over this text to see a word. The first person to type it wins! !!", "example")?.text)
        assertNull(answer("!! Hover over this text to see a word. The first person to type it wins! !!"))
        // CriticalRed's ChatGames and rnChatGames give the word on a line of its own: the question alone is not answered.
        assertNull(answer("The first person to type this word wins!"))
        assertNull(answer("First to type this word wins:"))
        assertEquals("qwerty", answer("The first person to type this word wins! Word: qwerty")?.text)
    }

    @Test
    fun `a game with no race in its line is answered only when the line marks the word`() {
        // OreAcle, (LITE) ChatGames and AlmostKoi say "write out" or "Type this word:" with no race, and ChatGames "write in chat".
        assertEquals(ChatGames.Answer(Game.TYPE, "Creeper"), answer("You have 30 seconds to write out the word: 'Creeper'"))
        assertEquals("X7a9Bc", answer("You have 30 seconds to write out: 'X7a9Bc'")?.text)
        assertEquals("qwerty", answer("Type this word: qwerty")?.text)
        assertEquals("aB3dE5", answer("Type these characters: aB3dE5")?.text)
        assertEquals(ChatGames.Answer(Game.REVERSE, "water"), answer("Unreverse the word: retaw"))
        assertEquals("qwerty", answer("Write in chat qwerty to get a reward.")?.text)
        // Unmarked, or a server asking for something: left alone.
        assertNull(answer("Type obsidian now"))
        assertNull(answer("Type 'cancel' to cancel"))
        assertNull(answer("To delete your island, type 'DELETE'"))
        assertNull(answer("Type 'disband' to disband your faction"))
        assertNull(answer("Type the amount: 64"))
        assertNull(answer("Type in chat: cancel"))
        assertNull(answer("Type: confirm"))
        assertNull(answer("Type this word: qwerty now"))
    }

    @Test
    fun `tooltips that are not the word are left alone`() {
        // A relayed player's name card, a stats card, two different tooltips, a sentence, a command, a link.
        assertNull(answer("<Steve> first to type the letters wins lol", "Steve"))
        assertNull(answer("First to type the letters wins!", "Rank: Member\nJoined: 2026-11-27"))
        assertNull(answer("First to type the letters wins!", "qwerty", "asdfgh"))
        assertNull(answer("First to type the letters wins!", "Click to copy the word"))
        assertNull(answer("First to type the letters wins!", "/spawn"))
        assertNull(answer("First to type the letters wins!", "https://example.com"))
        assertNull(answer("First to type the letters wins!", "Hover!"))
    }

    @Test
    fun `a sum shown only in the tooltip is solved`() {
        assertEquals(ChatGames.Answer(Game.MATH, "33"), answer("First to solve the sum wins!", "12 + 7 * 3"))
        assertEquals("60", answer("First to answer wins!", "What is 15 x 4?")?.text)
        // A date is not a sum, and with no race in the line a tooltip sum is not a game.
        assertNull(answer("What's the answer? First to win!", "2026-11-27"))
        assertNull(answer("What is the answer?", "5 + 3"))
    }

    @Test
    fun `fills in missing letters when exactly one known word fits`() {
        // OreAcle, (LITE) ChatGames, AlmostKoi's and In1men3's own lines, then other ways of showing blanks.
        assertEquals(ChatGames.Answer(Game.FILL, "Diamond"), answer("You have 30 seconds to fill out the word: 'D_am_nd'"))
        assertEquals("Netherite", answer("You have 30 seconds to fill in the word: `Ne_h_r_te`")?.text)
        assertEquals("Diamond Sword", answer("Fill in the missing letters: D__mond Sw_rd")?.text)
        assertEquals("Diamond Sword", answer("Fill in the missing letters: Diamond Sw_rd")?.text)
        assertEquals("What", ChatGames.solve("[TRIVIA] [!] TRIVIA! Guess the word: W__t", all, ChatGames.Words(listOf("what")))?.text)
        assertEquals("What", ChatGames.solve("Fill in the missing letters: W**t", all, ChatGames.Words(listOf("what")))?.text)
        assertEquals("diamond", answer("First to fill in the blanks wins: d _ a m _ n d")?.text)
        assertEquals("Obsidian", answer("Fill in the missing letters: O**id*an")?.text)
        assertEquals("CREEPER", answer("Complete the word: CR__P_R")?.text)
        assertEquals("Netherite", answer("First to solve the letters wins!", "N_th_r_te")?.text)
    }

    @Test
    fun `a fill-in no single word fits, a starred swear or a game's end is left alone`() {
        val two = ChatGames.Words(listOf("what", "watt", "water", "wafer"))
        assertNull(ChatGames.solve("Guess the word: W__t", all, two))
        assertNull(ChatGames.solve("Fill in the missing letters: wa_er", all, two))
        assertEquals("water", ChatGames.solve("Fill in the missing letters: wat_r", all, two)?.text)
        assertNull(answer("Fill in the missing letters: zz_zz"))
        assertNull(ChatGames.solve("Complete the quest or s**t happens", all, ChatGames.Words(listOf("shot"))))
        assertNull(answer("x_Steve_x guessed the word!"))
        // A fill-in is never typed as it is shown, even with Fill switched off.
        assertNull(ChatGames.solve("First to type the missing letters: D_am_nd", setOf(Game.TYPE), words))
    }

    @Test
    fun `words learnt later unscramble too`() {
        val learnt = ChatGames.Words()
        assertNull(learnt.unscramble("tnelemea"))
        learnt.add("elementa")
        assertEquals("elementa", learnt.unscramble("tnelemea"))
    }
}
