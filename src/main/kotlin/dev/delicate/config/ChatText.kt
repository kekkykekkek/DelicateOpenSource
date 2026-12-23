package dev.delicate.config

/** Names taken from a share code, made safe and short enough to show in chat or the Configs window. */
object ChatText {
    const val MAX_CHARS = 24

    /**
     * [raw] without colour codes or control characters, keeping only letters, digits, spaces and `_ . -`, cut at
     * [MAX_CHARS] with "..." after it; "?" when nothing is left.
     */
    fun shownName(raw: String): String {
        val plain = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '§') {
                i += 2
                continue
            }
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == ' ' || c == '_' || c == '.' || c == '-') plain.append(c)
            i++
        }
        val kept = plain.toString().trim()
        return when {
            kept.isEmpty() -> "?"
            kept.length > MAX_CHARS -> kept.take(MAX_CHARS) + "..."
            else -> kept
        }
    }

    /** At most [max] of [names], each through [shownName], then "+N more". */
    fun shownList(
        names: List<String>,
        max: Int,
    ): String {
        val shown = names.take(max).joinToString(", ") { shownName(it) }
        return if (names.size > max) "$shown +${names.size - max} more" else shown
    }
}
