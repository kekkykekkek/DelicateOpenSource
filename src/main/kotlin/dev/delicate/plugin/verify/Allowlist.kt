package dev.delicate.plugin.verify

/** Non-API references plugins may make; format in [RESOURCE]. */
class Allowlist(
    val types: Set<String>,
    val extendable: Set<String>,
    val implementable: Set<String>,
    /** `owner#name(desc)`. */
    val methods: Set<String>,
    /** `owner#name:desc`. */
    val fields: Set<String>,
    /** Loadable for linking only, never referenced. */
    val linkOnly: Set<String>,
) {
    fun allowsType(internal: String): Boolean = internal in types

    fun allowsMethod(
        owner: String,
        name: String,
        desc: String,
    ): Boolean = "$owner#$name$desc" in methods

    fun allowsField(
        owner: String,
        name: String,
        desc: String,
    ): Boolean = "$owner#$name:$desc" in fields

    /** Binary names [FilteringLoader] may hand out. */
    fun loadable(binaryName: String): Boolean {
        val internal = binaryName.replace('.', '/')
        return internal in types || internal in linkOnly
    }

    companion object {
        const val RESOURCE = "/delicate-plugin-allowlist.txt"

        val default: Allowlist by lazy {
            val text =
                Allowlist::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().decodeToString() }
                    ?: error("missing $RESOURCE")
            parse(text)
        }

        fun parse(text: String): Allowlist {
            val types = HashSet<String>()
            val extendable = HashSet<String>()
            val implementable = HashSet<String>()
            val methods = HashSet<String>()
            val fields = HashSet<String>()
            val linkOnly = HashSet<String>()

            text.lineSequence().forEachIndexed { index, raw ->
                // - " # " starts a trailing reason
                val line = raw.substringBefore(" #").trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                val kind = line.substringBefore(' ')
                val value = line.substringAfter(' ', "").trim()
                require(value.isNotEmpty() && ' ' !in value) { "allowlist line ${index + 1}: \"$raw\"" }
                when (kind) {
                    "type" -> types += value

                    "extends" -> {
                        types += value
                        extendable += value
                    }

                    "implements" -> {
                        types += value
                        implementable += value
                    }

                    "method" -> {
                        require('#' in value && '(' in value) { "allowlist line ${index + 1}: bad method \"$value\"" }
                        types += value.substringBefore('#')
                        methods += value
                    }

                    "field" -> {
                        require('#' in value && ':' in value) { "allowlist line ${index + 1}: bad field \"$value\"" }
                        types += value.substringBefore('#')
                        fields += value
                    }

                    "link" -> linkOnly += value

                    else -> throw IllegalArgumentException("allowlist line ${index + 1}: unknown kind \"$kind\"")
                }
            }
            return Allowlist(types, extendable, implementable, methods, fields, linkOnly)
        }
    }
}
