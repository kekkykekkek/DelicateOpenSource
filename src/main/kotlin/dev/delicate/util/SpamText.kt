package dev.delicate.util

import kotlin.random.Random

/** The text side of Spam: message lists, placeholders, anti-spam rewrites, and fitting chat's 256 characters. */
object SpamText {
    /** Longest chat message the server takes; anything longer fails to send and drops the connection. */
    const val CHAT_LIMIT = 256

    const val STYLE_NORMAL = "Normal"
    const val STYLE_LEET = "Leet"
    const val STYLE_RANDOM_CASE = "Random Case"
    const val STYLE_SPACED = "Spaced"

    val STYLES = listOf(STYLE_NORMAL, STYLE_LEET, STYLE_RANDOM_CASE, STYLE_SPACED)

    private val LEET = mapOf('a' to '4', 'e' to '3', 'i' to '1', 'l' to '1', 'o' to '0', 's' to '5', 't' to '7')

    private const val LOWER = "abcdefghijklmnopqrstuvwxyz0123456789"
    private const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"

    /** The messages in a setting: separated by |, trimmed, blanks dropped. */
    fun messages(text: String): List<String> = text.split('|').map { it.trim() }.filter { it.isNotEmpty() }

    /** The messages in a file: one per line, blank lines dropped. */
    fun lines(text: String): List<String> = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()

    /**
     * [text] with each `{key}` of [values] filled in, a fresh value per use, or null when one has none. Braces that
     * name no key are left alone.
     */
    fun fill(
        text: String,
        values: Map<String, () -> String?>,
    ): String? {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val open = text.indexOf('{', i)
            val close = if (open < 0) -1 else text.indexOf('}', open)
            if (open < 0 || close < 0) {
                out.append(text, i, text.length)
                break
            }
            out.append(text, i, open)
            val value = values[text.substring(open + 1, close)]
            if (value == null) {
                out.append(text, open, close + 1)
            } else {
                out.append(value() ?: return null)
            }
            i = close + 1
        }
        return out.toString()
    }

    /** [text] rewritten in [style], one of [STYLES]; `{placeholders}` are left whole so they can still be filled. */
    fun style(
        text: String,
        style: String,
        random: Random = Random,
    ): String {
        if (style !in STYLES || style == STYLE_NORMAL) return text
        val out = StringBuilder(text.length * 2)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val close = if (c == '{') text.indexOf('}', i) else -1
            if (close > i) {
                out.append(text, i, close + 1)
                i = close + 1
                continue
            }
            when (style) {
                STYLE_LEET -> out.append(LEET[c.lowercaseChar()] ?: c)

                STYLE_RANDOM_CASE -> out.append(if (random.nextBoolean()) c.uppercaseChar() else c.lowercaseChar())

                STYLE_SPACED -> {
                    out.append(c)
                    if (c != ' ' && random.nextBoolean()) out.append(' ')
                }
            }
            i++
        }
        return out.toString().trimEnd()
    }

    /** [length] random letters and digits, capitals included when [uppercase]. */
    fun suffix(
        length: Int,
        uppercase: Boolean,
        random: Random = Random,
    ): String {
        val pool = if (uppercase) LOWER + UPPER else LOWER
        return buildString(length) { repeat(length) { append(pool[random.nextInt(pool.length)]) } }
    }

    /** [text] in parts of at most [limit] characters, each cut at a space when there is one in its second half. */
    fun split(
        text: String,
        limit: Int,
    ): List<String> {
        require(limit > 0) { "limit must be positive" }
        val parts = ArrayList<String>()
        var rest = text.trim()
        while (rest.length > limit) {
            var cut = rest.lastIndexOf(' ', limit)
            if (cut < limit / 2) cut = limit
            parts.add(rest.substring(0, cut).trimEnd())
            rest = rest.substring(cut).trimStart()
        }
        if (rest.isNotEmpty()) parts.add(rest)
        return parts
    }
}
