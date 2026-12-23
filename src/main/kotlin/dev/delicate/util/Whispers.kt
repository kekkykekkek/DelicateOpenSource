package dev.delicate.util

/** Telling a private message to you from the rest of chat, in the shapes vanilla and the usual server plugins print it. */
object Whispers {
    private val PATTERNS =
        listOf(
            Regex("""^([A-Za-z0-9_]{1,16}) whispers to you: """),
            Regex("""^([A-Za-z0-9_]{1,16}) whispers: """),
            Regex("""^\[([A-Za-z0-9_]{1,16}) -> (?:me|you)] """, RegexOption.IGNORE_CASE),
            Regex("""^From ([A-Za-z0-9_]{1,16}): """),
        )

    /** Who sent [line] to you privately, or null when it is not a private message to you. */
    fun senderOf(line: String): String? = PATTERNS.firstNotNullOfOrNull { it.find(line)?.groupValues?.get(1) }
}
