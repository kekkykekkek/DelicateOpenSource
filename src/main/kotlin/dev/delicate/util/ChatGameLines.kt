package dev.delicate.util

import dev.delicate.util.ChatGames.Answer
import dev.delicate.util.ChatGames.Game
import dev.delicate.util.ChatGames.Words

/**
 * Follows chat message by message for [ChatGames.solve], including games that ask on one line and give the word on the
 * next. A question with no word stays open for [WINDOW_MS] or until the game ends or a new question comes.
 */
class ChatGameLines {
    private var question: String? = null
    private var askedAt = 0L

    /** The answer [message] gives; [hover] is its tooltip text and [now] the time it arrived, in milliseconds. */
    fun read(
        message: String,
        hover: List<String>,
        games: Set<Game>,
        words: Words,
        now: Long,
    ): Answer? {
        ChatGames.solve(message, games, words, hover)?.let {
            clear()
            return it
        }
        val lines = message.split('\n').filter { it.isNotBlank() }
        val open = question?.takeIf { now - askedAt <= WINDOW_MS }
        // Before the game's end is looked for: "Word: wonder" holds " won", but it is the word.
        if (open != null) {
            ChatGames.followUp(open, lines, hover, games, words, soon = now - askedAt <= BURST_MS)?.let {
                clear()
                return it
            }
        }
        if (open == null) clear()
        if (ChatGames.ended(message)) {
            clear()
            return null
        }
        // A line of this message may ask, and the lines after it in the same message may give its word.
        for ((i, line) in lines.withIndex()) {
            if (!ChatGames.asks(line, games)) continue
            question = line
            askedAt = now
            val after = lines.drop(i + 1)
            if (after.isEmpty()) continue
            ChatGames.followUp(line, after, hover, games, words, soon = true)?.let {
                clear()
                return it
            }
        }
        return null
    }

    fun clear() {
        question = null
    }

    companion object {
        /** How long a question waits for its word on a later line. */
        const val WINDOW_MS = 3000L

        /** A line that is only a word counts only this soon after the question: the same burst of packets. */
        const val BURST_MS = 100L
    }
}
