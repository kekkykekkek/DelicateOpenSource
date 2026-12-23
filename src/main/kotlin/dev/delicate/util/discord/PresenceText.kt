package dev.delicate.util.discord

import kotlin.random.Random

/**
 * Custom presence lines: `{placeholders}` filled from the game, and alternatives separated by `|` that take turns (`\|`
 * for a literal bar).
 */
object PresenceText {
    private val placeholder = Regex("\\{([a-z_]+)}")

    /** The alternative of [line] for time slot [slot], placeholders filled by [resolve]. */
    fun render(
        line: String,
        slot: Long,
        random: Boolean,
        salt: Int,
        resolve: (String) -> String?,
    ): String {
        val alternatives = splitAlternatives(line)
        if (alternatives.isEmpty()) return ""

        val index =
            if (random) {
                Random(slot * 31 + salt).nextInt(alternatives.size)
            } else {
                Math.floorMod(slot, alternatives.size.toLong()).toInt()
            }

        return placeholder.replace(alternatives[index]) { match -> resolve(match.groupValues[1]) ?: match.value }
    }

    private fun splitAlternatives(line: String): List<String> {
        val parts = ArrayList<String>()
        val current = StringBuilder()
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '\\' && i + 1 < line.length && line[i + 1] == '|' -> {
                    current.append('|')
                    i++
                }

                c == '|' -> {
                    parts += current.toString()
                    current.clear()
                }

                else -> current.append(c)
            }
            i++
        }
        parts += current.toString()
        return parts.map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** "2h 14m", "14m", "under a minute". */
    fun duration(seconds: Long): String = when {
        seconds < 60 -> "under a minute"
        seconds < 3600 -> "${seconds / 60}m"
        else -> "${seconds / 3600}h ${seconds % 3600 / 60}m"
    }
}
