package dev.delicate.ui.licenses

/** The third-party work that ships inside Delicate's jar, each with its license, whose full text is in the jar under `licenses/`. */
object Licenses {
    class Entry(
        val name: String,
        /** What Delicate uses it for. */
        val use: String,
        val holder: String,
        val license: String,
        /** The license's short name, for the list. */
        val short: String,
        val file: String,
        val url: String,
    )

    val ENTRIES =
        listOf(
            Entry(
                name = "Google Sans Flex",
                use = "The font for Delicate's text",
                holder = "The Google Sans Flex Authors",
                license = "SIL Open Font License 1.1",
                short = "SIL OFL 1.1",
                file = "GoogleSansFlex-OFL.txt",
                url = "https://github.com/googlefonts/googlesans-flex",
            ),
            Entry(
                name = "JetBrains Mono",
                use = "The monospaced font",
                holder = "The JetBrains Mono Project Authors",
                license = "SIL Open Font License 1.1",
                short = "SIL OFL 1.1",
                file = "JetBrainsMono-OFL.txt",
                url = "https://github.com/JetBrains/JetBrainsMono",
            ),
            Entry(
                name = "Lucide",
                use = "The icons",
                holder = "Lucide Contributors, and Cole Bemis for the icons from Feather",
                license = "ISC License, and the MIT License for the icons from Feather",
                short = "ISC and MIT",
                file = "lucide-icons-LICENSE.txt",
                url = "https://lucide.dev",
            ),
        )

    private val texts = HashMap<String, String>()

    /** The full license text for [entry], read once from the jar. */
    fun text(entry: Entry): String = texts.getOrPut(entry.file) {
        Licenses::class.java
            .getResourceAsStream("/licenses/${entry.file}")
            ?.use { it.readBytes().decodeToString() }
            ?.replace("\r\n", "\n")
            ?.trimEnd()
            ?: "The license text is missing from this build: licenses/${entry.file}."
    }
}
