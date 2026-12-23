package dev.delicate.util

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Reads the question a server's chat-game plugin asks and works out the answer. Wordings vary by server, so it looks
 * for signs rather than set sentences: the game's own word (unscramble, solve, type...), a race ("first to"), and a
 * word or sum in quotes, after a colon or in the tooltip. Stays quiet rather than guess.
 */
object ChatGames {
    enum class Game { TYPE, UNSCRAMBLE, MATH, REVERSE, FILL }

    data class Answer(
        val game: Game,
        val text: String,
    )

    /** Words an unscramble or a fill-in can come out as, looked up by their sorted letters and by their length. */
    class Words(entries: Iterable<String> = emptyList()) {
        private val byLetters = HashMap<String, MutableList<String>>()
        private val byLength = HashMap<Int, MutableList<String>>()

        init {
            entries.forEach(::add)
        }

        fun add(word: String) {
            val clean = clean(word).lowercase()
            if (clean.count { it.isLetterOrDigit() } < 2) return
            val list = byLetters.getOrPut(letters(clean)) { ArrayList(1) }
            if (clean in list) return
            list += clean
            byLength.getOrPut(clean.length) { ArrayList() } += clean
        }

        /** The word [scrambled] is made of; one with the same word lengths first, as a phrase can be scrambled word by word. */
        fun unscramble(scrambled: String): String? {
            val lower = scrambled.lowercase()
            val found = byLetters[letters(lower)]?.filter { it != lower } ?: return null
            val shape = lengths(lower)
            return found.firstOrNull { lengths(it) == shape } ?: found.firstOrNull()
        }

        /** The one word [pattern] can be, its blanks (_ or *) filled in: none when no known word fits, or more than one does. */
        fun fill(pattern: String): String? {
            val lower = pattern.lowercase()
            return byLength[lower.length]?.filter { word -> word.indices.all { fits(word[it], lower[it]) } }?.singleOrNull()
        }

        private fun fits(
            letter: Char,
            shown: Char,
        ) = if (shown == '_' || shown == '*') letter.isLetterOrDigit() else letter == shown

        val size: Int get() = byLetters.values.sumOf { it.size }

        private fun letters(text: String) = text.filter { it.isLetterOrDigit() }.toCharArray().sorted().joinToString("")

        private fun lengths(text: String) = text.split(' ').filter { it.isNotEmpty() }.map { it.length }
    }

    /** Whether [message] says a game is over, so an answer still waiting would come too late. */
    fun ended(message: String): Boolean {
        val lower = message.lowercase()
        return ENDINGS.any { it in lower }
    }

    /** The answer a game's end gives away ("the word was ..."), for [Words] to know next time. */
    fun revealed(message: String): String? {
        val text = clean(message)
        val lower = text.lowercase()
        if (REVEALS.none { it in lower }) return null
        return token(text, REVEALS)
    }

    /**
     * The answer to the game [message] asks, if it is one of [games]. [words] are the candidates for unscrambles and
     * fill-ins; [hover] is the message's tooltip text, where some games show the word.
     */
    fun solve(
        message: String,
        games: Set<Game>,
        words: Words,
        hover: List<String> = emptyList(),
    ): Answer? {
        val text = clean(message)
        val lower = text.lowercase()
        val race = RACE.any { it in lower }

        if (Game.MATH in games && MATH_WORDS.any { it in lower }) {
            (sum(text) ?: if (race) hoverSum(hover) else null)?.let { return Answer(Game.MATH, it) }
        }
        // A word shown with letters hidden is a fill-in, whatever else the line says: never typed as it is.
        if (FILL_SIGN.containsMatchIn(lower) && !ended(text)) {
            blanked(text, hover)?.let { pattern ->
                val word = if (Game.FILL in games) words.fill(pattern) else null
                return word?.let { Answer(Game.FILL, cased(it, pattern)) }
            }
        }
        if (Game.UNSCRAMBLE in games && UNSCRAMBLE_WORDS.any { it in lower }) {
            return unscrambled(token(text, UNSCRAMBLE_WORDS, hover) ?: return null, words)
        }
        // Without a race in the line, only a word the line plainly marks as the game's: "Type this word: X".
        if (Game.REVERSE in games && REVERSE_WORDS.any { it in lower }) {
            if (race) return token(text, REVERSE_WORDS, hover)?.let { Answer(Game.REVERSE, it.reversed()) }
            plainlyMarked(text, REVERSE_WORDS)?.let { return Answer(Game.REVERSE, it.reversed()) }
        }
        if (Game.TYPE in games && TYPE_WORDS.any { it in lower }) {
            if (race) return token(text, TYPE_WORDS, hover)?.let { Answer(Game.TYPE, it) }
            plainlyMarked(text, TYPE_WORDS)?.let { return Answer(Game.TYPE, it) }
        }
        return null
    }

    /**
     * Whether [line] asks one of [games] without giving a word or sum, so its word may come on the next line. Not when
     * it gave one that cannot be used, and never a player's own line.
     */
    fun asks(
        line: String,
        games: Set<Game>,
    ): Boolean {
        val text = clean(line)
        val lower = text.lowercase()
        if (text.isEmpty() || ended(text) || VANILLA_CHAT.containsMatchIn(text)) return false
        val race = RACE.any { it in lower }
        if (Game.MATH in games && race && MATH_WORDS.any { it in lower } && sum(text) == null) return true
        if (Game.FILL in games && FILL_SIGN.containsMatchIn(lower) && blanked(text, emptyList()) == null) return true
        return (Game.UNSCRAMBLE in games && UNSCRAMBLE_WORDS.any { it in lower } && noWord(text, UNSCRAMBLE_WORDS)) ||
            (Game.REVERSE in games && race && REVERSE_WORDS.any { it in lower } && noWord(text, REVERSE_WORDS)) ||
            (Game.TYPE in games && race && TYPE_WORDS.any { it in lower } && noWord(text, TYPE_WORDS))
    }

    /**
     * The answer [question] gets from the [lines] after it: a labelled word ("Word: X"), the one word in their
     * tooltips, or, when they came [soon] after, a line that is only the word or sum. Never from lines that look like a
     * player talking.
     */
    fun followUp(
        question: String,
        lines: List<String>,
        hover: List<String>,
        games: Set<Game>,
        words: Words,
        soon: Boolean,
    ): Answer? {
        val asked = clean(question)
        val shown = lines.map(::clean).filter { it.isNotEmpty() }
        shown.firstNotNullOfOrNull { labelledLine(it, games) }?.let { (word, allowed) -> return answerFor(asked, word, allowed, words) }
        if (shown.isEmpty() || shown.any { PLAYER_CHAT.containsMatchIn(it) }) return null
        val word = fromHover(shown.joinToString(" "), hover) ?: if (soon) shown.firstNotNullOfOrNull(::bare) else null
        return answerFor(asked, word ?: return null, games, words)
    }

    /** Whether [text] gives no word at all, or only its own wording. */
    private fun noWord(
        text: String,
        keywords: List<String>,
    ): Boolean {
        val found = marked(text, keywords) ?: guessed(text, keywords) ?: return true
        return wording(tidy(found), loose = true)
    }

    /** "Word: X", "Equation: 12 + 7": a line that is a game's label and its word, with the games that label allows. */
    private fun labelledLine(
        text: String,
        games: Set<Game>,
    ): Pair<String, Set<Game>>? {
        val allowed =
            when (text.substringBefore(':', "").trim().lowercase()) {
                "word", "answer", "question" -> games
                "unscramble", "scrambled" -> games intersect setOf(Game.UNSCRAMBLE)
                "sum", "equation" -> games intersect setOf(Game.MATH)
                else -> return null
            }
        val tail = tidy(text.substringAfter(':'))
        val word = QUOTED.matchEntire(tail)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } } ?: tail
        return if (word.isEmpty()) null else word to allowed
    }

    /** A line that is only one word ("qwerty") or only a sum: never a command, a link or a server's address. */
    private fun bare(text: String): String? {
        if (HOVER_SUM.matchEntire(text) != null) return text
        if (' ' in text || text.any { it in "<>:»/" } || DOTTED.containsMatchIn(text)) return null
        return text
    }

    /** The answer to [question] when its word is [word], for the first of [games] the question asks for. */
    private fun answerFor(
        question: String,
        word: String,
        games: Set<Game>,
        words: Words,
    ): Answer? {
        val lower = question.lowercase()
        val race = RACE.any { it in lower }
        if (Game.MATH in games && MATH_WORDS.any { it in lower }) sum(word)?.let { return Answer(Game.MATH, it) }
        if (FILL_SIGN.containsMatchIn(lower) && hasBlanks(word)) {
            return if (Game.FILL in games) words.fill(word)?.let { Answer(Game.FILL, cased(it, word)) } else null
        }
        if (!usable(word) || wording(word, loose = true) || word.split(' ').size > 3) return null
        if (Game.UNSCRAMBLE in games && UNSCRAMBLE_WORDS.any { it in lower }) return unscrambled(word, words)
        if (Game.REVERSE in games && race && REVERSE_WORDS.any { it in lower }) return Answer(Game.REVERSE, word.reversed())
        if (Game.TYPE in games && race && TYPE_WORDS.any { it in lower }) return Answer(Game.TYPE, word)
        return null
    }

    private fun unscrambled(
        scrambled: String,
        words: Words,
    ): Answer? {
        val word = words.unscramble(scrambled) ?: return null
        return Answer(Game.UNSCRAMBLE, if (scrambled == scrambled.uppercase()) word.uppercase() else word)
    }

    /**
     * A word a line marks as its game's when it has no race: the game's word, a colon, then the word and nothing more
     * ("Type this word: X"). A quote straight after "type" is a server prompt ("Type 'cancel' to cancel"), and so is an
     * answer like "confirm".
     */
    private fun plainlyMarked(
        text: String,
        keywords: List<String>,
    ): String? {
        val lower = text.lowercase()
        val end = keywords.mapNotNull { k -> lower.indexOf(k).takeIf { it >= 0 }?.let { it + k.length } }.minOrNull() ?: return null
        val tail = tidy(PLAIN_MARK.matchEntire(text.substring(end))?.groupValues?.get(1) ?: return null)
        val quoted = QUOTED.matchEntire(tail)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        val token = tidy(quoted ?: tail.takeIf { ' ' !in it } ?: return null)
        if (!usable(token) || wording(token, loose = true) || token.lowercase() in PROMPTS) return null
        return token
    }

    /** Colour codes and the invisible characters some plugins slip into a word so it cannot be copied. */
    private fun clean(text: String): String = text.replace(COLOR_CODE, "").replace(INVISIBLE, "").replace(SPACES, " ").trim()

    /**
     * The word or phrase to work on. First one the message marks, in quotes or after the game word's colon; then one
     * only in the [hover] text; last, the first word after that colon or after the game's own word. Never a command, a
     * link or the question's own wording.
     */
    private fun token(
        text: String,
        keywords: List<String>,
        hover: List<String> = emptyList(),
    ): String? {
        marked(text, keywords)?.let { found ->
            val token = tidy(found)
            if (!usable(token)) return null
            return if (wording(token)) fromHover(text, hover) else token
        }
        return fromHover(text, hover) ?: tidy(guessed(text, keywords) ?: return null).takeIf { usable(it) && !wording(it, loose = true) }
    }

    private fun marked(
        text: String,
        keywords: List<String>,
    ): String? {
        QUOTED.find(text)?.let { return it.groupValues[1].ifEmpty { it.groupValues[2] } }
        val words = afterColon(text, keywords)?.split(' ') ?: return null
        // "Unscramble: dniomad to win!" keeps the word; a whole sentence after the colon is only a guess.
        return if (words.size <= 3) words.takeWhile { it.lowercase() !in STOP }.joinToString(" ").ifEmpty { null } else null
    }

    private fun guessed(
        text: String,
        keywords: List<String>,
    ): String? {
        val words = afterColon(text, keywords)?.split(' ')
        return if (words != null && words.size > 3) words.first() else afterKeyword(text, keywords)
    }

    private fun tidy(found: String) = found.trim().trimEnd('.', ',', '!', '?').trim()

    /**
     * The word a fill-in shows with letters hidden: "D_am_nd", "d _ a m _ n d", "D**m*nd". Where the game marks it, the
     * whole phrase. Stars count only there or in the tooltip, as chat filters star out swears too.
     */
    private fun blanked(
        text: String,
        hover: List<String>,
    ): String? {
        marked(text, FILL_WORDS)?.let(::tidy)?.takeIf { hasBlanks(it) && usable(it) }?.let { found ->
            val parts = found.split(' ')
            // "w _ _ t" is one word spaced out, "Diamond Sw_rd" two.
            return if (parts.size > 1 && parts.all { it.length == 1 }) parts.joinToString("") else found
        }
        return blanks(text, stars = false) ?: hover.mapNotNull { blanks(clean(it), stars = true) }.distinct().singleOrNull()
    }

    /** The one word in [text] shown with blanks, if there is exactly one. */
    private fun blanks(
        text: String,
        stars: Boolean,
    ): String? {
        val found = SPACED_BLANKS.findAll(text).map { it.value.replace(" ", "") } + COMPACT_BLANKS.findAll(text).map { it.value }
        return found.filter { hasBlanks(it) && (stars || '*' !in it) }.distinct().singleOrNull()
    }

    private fun hasBlanks(pattern: String) = pattern.length >= 3 && pattern.any(Char::isLetter) && ('_' in pattern || '*' in pattern)

    /** [word] in the case [pattern] shows it: the shown letters as they are, the rest small, unless every shown one is a capital. */
    private fun cased(
        word: String,
        pattern: String,
    ): String {
        val shown = pattern.filter(Char::isLetter)
        if (shown.length >= 2 && shown.all(Char::isUpperCase)) return word.uppercase()
        return word.mapIndexed { i, c -> if (pattern[i].isLetter()) pattern[i] else c }.joinToString("")
    }

    private fun usable(token: String) = token.isNotEmpty() && token.length <= MAX_TOKEN && !token.startsWith("/") && "://" !in token

    /**
     * Whether [token] is only the question talking: "wins", "the letters", "`[hover]`". [loose] also counts words like
     * "it" and "click", for a token that was only guessed at.
     */
    private fun wording(
        token: String,
        loose: Boolean = false,
    ): Boolean {
        val words = token.split(' ').map { part -> part.filter(Char::isLetterOrDigit).lowercase() }
        return words.all { it.isEmpty() || it in WORDING || (loose && it in LOOSE_WORDING) }
    }

    /**
     * What follows the last colon, if it comes after the game's own word. In "[12:30] First to type ..." the colon is
     * the server's.
     */
    private fun afterColon(
        text: String,
        keywords: List<String>,
    ): String? {
        val colon = text.lastIndexOf(':')
        if (colon < 0) return null
        val lower = text.lowercase()
        val sign = keywords.mapNotNull { k -> lower.indexOf(k).takeIf { it >= 0 } }.minOrNull() ?: return null
        if (sign > colon) return null
        return text.substring(colon + 1).trim().ifEmpty { null }
    }

    /**
     * The word a game shows only in a tooltip: one bare word, or a quoted or labelled one ("Word: x"). Only when
     * exactly one tooltip gives one that the message doesn't already show.
     */
    private fun fromHover(
        text: String,
        hover: List<String>,
    ): String? {
        val shown = text.lowercase()
        return hover.mapNotNull(::hoverWord).distinct()
            .filter { !Regex("(?<![\\p{L}\\d])${Regex.escape(it.lowercase())}(?![\\p{L}\\d])").containsMatchIn(shown) }
            .singleOrNull()
    }

    private fun hoverWord(tooltip: String): String? {
        val lines = tooltip.split('\n').map(::clean).filter { it.isNotEmpty() }
        // A tooltip of several lines is a player's or an item's card, unless one of them is labelled as the word.
        return lines.mapNotNull { line ->
            QUOTED.find(line)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                ?: labelled(line)
                ?: line.takeIf { lines.size == 1 && ' ' !in it }
        }.map(::tidy).filter { usable(it) && !wording(it, loose = true) }.distinct().singleOrNull()
    }

    /** "Word: qwerty" or "The answer is: diamond sword": a game's label, then at most three words. */
    private fun labelled(line: String): String? {
        val label = line.substringBeforeLast(':', "").lowercase()
        if (HOVER_LABELS.none { it in label }) return null
        val tail = line.substringAfterLast(':').trim()
        return tail.takeIf { it.isNotEmpty() && tail.split(' ').size <= 3 }
    }

    /** A sum shown only in a tooltip, a tooltip line that is nothing else ("12 + 7 * 3", "What is 15 x 4?"); never a date. */
    private fun hoverSum(hover: List<String>): String? {
        val lines = hover.flatMap { it.split('\n') }.map(::clean)
        val sums =
            lines.mapNotNull { line ->
                val shown = HOVER_SUM.matchEntire(line)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
                if (DATE.matches(shown)) null else sum(shown)
            }
        return sums.distinct().singleOrNull()
    }

    private fun afterKeyword(
        text: String,
        keywords: List<String>,
    ): String? {
        val lower = text.lowercase()
        val at = keywords.mapNotNull { k -> lower.indexOf(k).takeIf { it >= 0 }?.let { it + k.length } }.minOrNull() ?: return null
        val words = text.substring(at).split(' ', '\t').map { it.trim(',', '!', '?', '.') }.filter { it.isNotEmpty() }
        val i = words.indexOfFirst { it.lowercase() !in FILLER }
        // "Type the correct letter", "the secret word": a word that only describes the one to type is not it.
        if (i < 0 || words.getOrNull(i + 1)?.lowercase()?.let { it in DESCRIBED } == true) return null
        return words[i]
    }

    /** The answer to the sum in [text], or null if there is none. */
    fun sum(text: String): String? {
        val value =
            SUM.findAll(text)
                .map { it.value.trim() }
                .filter { s -> s.any { it.isDigit() } && OPERATOR.containsMatchIn(s) }
                .sortedByDescending { it.length }
                .firstNotNullOfOrNull { Expression(it).value() }
                ?: return null
        if (value.isNaN() || value.isInfinite()) return null
        val whole = value.roundToLong()
        if (abs(value - whole) < 1e-9) return whole.toString()
        return "%.2f".format(java.util.Locale.ROOT, value).trimEnd('0').trimEnd('.')
    }

    /** Plus, minus, times (also x and the sign), divide (also the sign), powers and brackets, the usual order. */
    private class Expression(
        private val s: String,
    ) {
        private var i = 0

        fun value(): Double? {
            val v = sum() ?: return null
            skip()
            return if (i == s.length) v else null
        }

        private fun sum(): Double? {
            var v = product() ?: return null
            while (true) {
                skip()
                val c = peek()
                if (c != '+' && c != '-') return v
                i++
                val r = product() ?: return null
                v = if (c == '+') v + r else v - r
            }
        }

        private fun product(): Double? {
            var v = power() ?: return null
            while (true) {
                skip()
                val c = peek()
                if (c !in TIMES && c !in DIVIDE) return v
                i++
                val r = power() ?: return null
                if (c in DIVIDE && r == 0.0) return null
                v = if (c in DIVIDE) v / r else v * r
            }
        }

        private fun power(): Double? {
            val base = unary() ?: return null
            skip()
            if (peek() != '^') return base
            i++
            val exponent = power() ?: return null
            return base.pow(exponent)
        }

        private fun unary(): Double? {
            skip()
            return when (peek()) {
                '-' -> {
                    i++
                    unary()?.let { -it }
                }

                '+' -> {
                    i++
                    unary()
                }

                else -> {
                    atom()
                }
            }
        }

        private fun atom(): Double? {
            skip()
            if (peek() == '(') {
                i++
                val v = sum() ?: return null
                skip()
                if (peek() != ')') return null
                i++
                return v
            }
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            return s.substring(start, i).toDoubleOrNull()
        }

        private fun skip() {
            while (i < s.length && s[i] == ' ') i++
        }

        private fun peek(): Char = if (i < s.length) s[i] else '\u0000'

        companion object {
            val TIMES = setOf('*', 'x', 'X', '×', '·')
            val DIVIDE = setOf('/', '÷')
        }
    }

    /**
     * Everyday words chat games use besides Minecraft's own names, which the module adds from the game. Answers
     * revealed when a game ends are learnt too.
     */
    val COMMON_WORDS =
        listOf(
            "minecraft", "server", "player", "survival", "creative", "adventure", "spectator", "hardcore", "anarchy",
            "enchant", "enchanting", "potion", "village", "stronghold", "fortress", "bastion", "portal", "dimension",
            "overworld", "nether", "dragon", "highway", "spawn", "coordinates", "inventory", "crafting", "smelting",
            "mining", "farming", "fishing", "trading", "hunger", "health", "armor", "weapon", "pickaxe", "builder",
            "computer", "keyboard", "mouse", "monitor", "internet", "discord", "youtube", "stream", "banana", "orange",
            "pineapple", "strawberry", "chocolate", "pizza", "burger", "football", "basketball", "summer", "winter",
            "spring", "autumn", "holiday", "christmas", "halloween", "birthday", "rainbow", "thunder", "lightning",
            "mountain", "ocean", "river", "forest", "desert", "jungle", "island", "castle", "kingdom", "knight",
            "wizard", "pirate", "treasure", "mystery", "galaxy", "planet", "rocket", "astronaut", "dinosaur",
            "elephant", "giraffe", "monkey", "lion", "tiger", "butterfly", "school", "teacher", "friend", "family",
            "money", "music", "guitar", "piano", "garden", "kitchen", "window", "bridge", "tower",
        )

    private const val MAX_TOKEN = 64

    private val COLOR_CODE = Regex("§.")
    private val INVISIBLE = Regex("[​-‏⁠﻿­]")
    private val SPACES = Regex("\\s+")

    /** A quoted word: double or curly quotes anywhere, single quotes only as quotes, not as the s in "it's". */
    private val QUOTED = Regex("[\"“”«»`]([^\"“”«»`]{1,64})[\"“”«»`]|(?:^|(?<=[\\s:(\\[]))['‘’]([^'‘’]{1,64})['‘’](?=$|[\\s.,!?:)\\]])")

    /** A run that could be a sum: numbers, operators, brackets and spaces. */
    private val SUM = Regex("[0-9(][0-9 .+\\-*/xX×·÷^()]*[0-9)]")
    private val OPERATOR = Regex("[0-9)]\\s*[+\\-*/xX×·÷^]\\s*[0-9(\\-]")

    private val RACE = listOf("first", "win", "fastest", "quick", "reward", "prize", "game", "reaction", "race")
    private val MATH_WORDS = listOf("solve", "math", "what is", "what's", "calculate", "equation", "sum", "answer")
    private val UNSCRAMBLE_WORDS = listOf("unscramble", "scrambled", "unjumble", "jumbled", "descramble")
    private val REVERSE_WORDS = listOf("unreverse", "reverse", "backwards")
    private val TYPE_WORDS = listOf("type", "retype", "write out", "write in chat")
    private val FILL_WORDS = listOf("fill", "missing", "blank", "complete", "guess", "solve")

    /** A fill-in's own words, whole: "completed" and "guessed" are a game's end, not its question. */
    private val FILL_SIGN = Regex("\\b(?:fill|missing|blanks?|complete|guess|solve)\\b")

    /** Letters and blanks, one word ("D_am_nd", "D**m*nd") or spaced out ("d _ a m _ n d"); never part of a command or a link. */
    private val COMPACT_BLANKS = Regex("(?<![\\p{L}\\d_*/])[\\p{L}\\d]*[_*][\\p{L}\\d_*]*(?![\\p{L}\\d_*])")
    private val SPACED_BLANKS = Regex("(?<![\\p{L}\\d_*/])(?:[\\p{L}_*] ){2,}[\\p{L}_*](?![\\p{L}\\d_*])")
    private val ENDINGS =
        listOf(
            " won",
            "winner",
            "was the first",
            "answered",
            "guessed",
            "nobody",
            "no one",
            "time's up",
            "times up",
            "time is up",
            "expired",
            "ended",
            "the answer was",
            "the word was",
            "correct answer",
        )
    private val REVEALS = listOf("the answer was", "the word was", "correct answer was", "answer:")
    private val FILLER =
        setOf("the", "this", "word", "words", "following", "phrase", "these", "letters", "out", "in", "chat", "-", ":", "»", "to", "a")
    private val STOP = setOf("to", "first", "and", "for", "-", "wins", "win")

    /** What a game's question is made of: a "word" of only these is the question talking, never its answer. */
    private val WORDING =
        FILLER +
            setOf(
                "wins", "win", "first", "hover", "here", "below", "above", "letter", "letters", "word", "words", "the",
                "following", "these", "this", "chat", "type", "solve", "unscramble", "answer",
            )

    /** More of a question's words, never taken for the answer when the answer was only guessed at or in a tooltip. */
    private val LOOSE_WORDING =
        setOf(
            "shown", "hidden", "hovering", "message", "over", "it", "you", "your", "is", "be", "and", "or", "now", "click",
            "copy", "game", "reaction", "exactly", "correctly", "quickly", "fast", "faster",
        )

    /** The words a game's question describes the answer as: "the correct letter", "the secret word". */
    private val DESCRIBED = setOf("word", "words", "letter", "letters", "phrase", "code", "answer", "text")

    /** After the game's word: "this word", "the word", "these characters" or nothing, a colon, then the word. */
    private val PLAIN_MARK =
        Regex("(?i)\\s*(?:(?:the|this|these)\\s+)?(?:(?:word|words|characters|letters|phrase|code|text|following)\\s*)?:\\s*(.+)")

    /** What a server's own prompts ask you to type: never sent unless a race says it is a game. */
    private val PROMPTS =
        setOf(
            "cancel", "confirm", "yes", "no", "y", "n", "accept", "deny", "decline", "exit", "quit", "done", "stop", "abort",
            "back", "skip", "ok", "okay", "agree", "continue", "leave", "none", "all", "help", "delete", "reset", "remove", "disband",
        )

    /**
     * A player talking: "<Steve> hi", "Steve: hi", "`[VIP]` Steve » hi", "Steve whispers to you: hi". A name with a
     * letter in it, a short run of symbols, then the message.
     */
    private val PLAYER_CHAT =
        Regex(
            "^(?:<[^<>]{1,40}>|(?:\\[[^\\]]{0,32}]\\s*)*[.~]?(?=[\\p{N}_]*\\p{L})[\\p{L}\\p{N}_]{1,24}(?: [\\p{L}\\p{N}_]{1,24}){0,3}\\s*" +
                "(?:->|[^\\p{L}\\p{N}\\s\\[\\]()'\"`]{1,3}))(?=\\s+\\S)",
        )
    private val VANILLA_CHAT = Regex("^<[^<>]{1,40}>\\s")
    private val DOTTED = Regex("\\p{L}\\.\\p{L}")

    /** Labels a tooltip puts before the word: "Word: x", "Answer: x", "Type: x". */
    private val HOVER_LABELS =
        listOf("word", "answer", "letter", "phrase", "text", "type", "scrambl", "revers", "solve", "question", "sum", "equation", "math")

    /** A tooltip line that is a sum and nothing else, maybe asked: "What is 15 x 4?", "Solve: 12 + 7 * 3 = ?". */
    private val HOVER_SUM =
        Regex(
            "(?i)(?:(?:what is|what's|solve|calculate|sum|question|equation|math)\\s*:?\\s*)?" +
                "([0-9(][0-9 .+\\-*/xX×·÷^()]*[0-9)])\\s*(?:=\\s*)?\\??",
        )
    private val DATE = Regex("\\d{4}-\\d{1,2}-\\d{1,2}|\\d{1,2}[/.-]\\d{1,2}[/.-]\\d{2,4}")
}
