package dev.delicate.config

import java.security.MessageDigest

/** Where a config to import comes from: what `.config import` was given, or what was pasted into the Configs window. */
sealed interface ImportSource {
    /** Two imports from the same place share a key; a confirm has to name the same one as its preview. */
    val key: String

    /** A short code, in the 8 characters the server stores. */
    data class ShortCode(
        val code: String,
    ) : ImportSource {
        override val key: String get() = "code:$code"
    }

    /** A code saved under config/delicate/shared by `.config export`. */
    data class SharedFile(
        val name: String,
    ) : ImportSource {
        override val key: String get() = "file:$name"
    }

    /** What is on the clipboard, imported as [profile] when one was named. */
    data class Clipboard(
        val profile: String?,
    ) : ImportSource {
        override val key: String get() = "clipboard:${profile.orEmpty()}"
    }

    /** A full code typed or pasted into the window. */
    data class Pasted(
        val text: String,
    ) : ImportSource {
        override val key: String get() = "pasted"
    }

    companion object {
        /**
         * What `.config import [arg]` means: a file under shared/, then a short code, else the clipboard imported under
         * the name [arg].
         */
        fun of(
            arg: String?,
            fileExists: (String) -> Boolean,
        ): ImportSource {
            if (arg == null) return Clipboard(null)
            val file = arg.removeSuffix(".txt")
            if (file.isNotEmpty() && file.all { it.isLetterOrDigit() || it == '-' || it == '_' } && fileExists(file)) return SharedFile(file)
            ShareCloud.parseShortCode(arg)?.let { return ShortCode(it) }
            return Clipboard(arg)
        }

        /** Pasted or copied text: a short code is fetched from the server, anything else is read as a full code. */
        fun pasted(text: String): ImportSource = ShareCloud.parseShortCode(text)?.let { ShortCode(it) } ?: Pasted(text)
    }
}

/** `.config import [arg] [confirm [id]]` read: where from, and whether it confirms a preview (the one with [id], if given). */
class ImportRequest(
    val source: ImportSource,
    val confirm: Boolean,
    val id: String?,
) {
    companion object {
        private val ID = Regex("[0-9a-fA-F]{6}")

        /** "confirm", in any case, as the last word or just before a preview's 6-hex id, as the chat's Apply link writes it. */
        fun of(
            args: List<String>,
            fileExists: (String) -> Boolean,
        ): ImportRequest {
            val n = args.size
            val linked = n >= 2 && args[n - 2].equals("confirm", ignoreCase = true) && ID.matches(args[n - 1])
            val typed = !linked && n >= 1 && args[n - 1].equals("confirm", ignoreCase = true)
            val rest =
                when {
                    linked -> args.dropLast(2)
                    typed -> args.dropLast(1)
                    else -> args
                }
            return ImportRequest(ImportSource.of(rest.firstOrNull(), fileExists), linked || typed, if (linked) args[n - 1].lowercase() else null)
        }
    }
}

/** A checked code waiting for the player to apply it, shown as [preview]. Only one waits at a time. */
class Pending(
    val source: ImportSource,
    /** The first 6 hex characters of the SHA-256 of the code text: what tells two clipboard imports apart. */
    val id: String,
    val plan: ImportPlan,
    val preview: ImportPreview,
    val profile: String,
    val madeAt: Long,
) {
    /** Whether a confirm for [source] (and [id], when the Apply link gave one) at [now] is for this preview. */
    fun matches(
        source: ImportSource,
        id: String?,
        now: Long,
    ): Boolean = source.key == this.source.key && (id == null || id.equals(this.id, ignoreCase = true)) && now - madeAt in 0..PENDING_MS

    companion object {
        /** How long a preview can be applied: five minutes. */
        const val PENDING_MS = 300_000L

        fun idOf(code: String): String = MessageDigest
            .getInstance("SHA-256")
            .digest(code.toByteArray(Charsets.UTF_8))
            .take(3)
            .joinToString("") { "%02x".format(it) }
    }
}

/**
 * A profile name for an import: the letters, digits, - and _ of [base], at most 32, or "shared". A [taken] or
 * [reserved] name gets -2, -3 and so on.
 */
fun uniqueProfile(
    base: String,
    taken: Collection<String>,
    reserved: (String) -> Boolean,
): String {
    val clean = base.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(32).ifEmpty { "shared" }
    val used = taken.mapTo(HashSet()) { it.lowercase() }
    fun free(name: String) = name.lowercase() !in used && !reserved(name)
    if (free(clean)) return clean
    var n = 2
    while (!free("$clean-$n")) n++
    return "$clean-$n"
}
