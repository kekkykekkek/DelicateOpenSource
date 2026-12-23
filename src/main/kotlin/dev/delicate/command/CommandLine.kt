package dev.delicate.command

/** A typed command line split into words; "double quotes" keep spaces inside one word. */
object CommandLine {
    /** One word, and where it starts in the line. */
    class Word(
        val text: String,
        val start: Int,
    )

    /** Every word, plus an empty last one when the line ends between words: the word about to be typed. */
    fun words(line: String): List<Word> {
        val out = ArrayList<Word>()
        var i = 0
        var openQuote = false
        while (i < line.length) {
            while (i < line.length && line[i] == ' ') i++
            if (i >= line.length) break
            val start = i
            val text = StringBuilder()
            if (line[i] == '"') {
                i++
                while (i < line.length && line[i] != '"') text.append(line[i++])
                if (i < line.length) i++ else openQuote = true
            } else {
                while (i < line.length && line[i] != ' ') text.append(line[i++])
            }
            out.add(Word(text.toString(), start))
        }
        if (out.isEmpty() || (!openQuote && line.endsWith(' '))) out.add(Word("", line.length))
        return out
    }

    /** The words of a line to run. */
    fun split(line: String): List<String> = words(line).map { it.text }.filter { it.isNotEmpty() }

    /** [word] as it has to be typed to stay one word. */
    fun quote(word: String): String = if (' ' in word) "\"$word\"" else word
}
