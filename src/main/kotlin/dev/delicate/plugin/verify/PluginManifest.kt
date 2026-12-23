package dev.delicate.plugin.verify

import dev.delicate.plugin.PluginPermission
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

@Serializable
data class PluginManifest(
    val id: String,
    val name: String,
    val version: String,
    val api: Int,
    val main: String,
    @SerialName("package") val pkg: String,
    val authors: List<String> = emptyList(),
    val permissions: List<String> = emptyList(),
    val net: List<String> = emptyList(),
    val description: String = "",
    val url: String = "",
    /** Minecraft versions it was built for; a single string is read as a list of one. */
    val minecraft: List<String> = emptyList(),
    /** A sandboxed plugin sees no other plugin's classes, so this must stay empty. */
    val depends: List<String> = emptyList(),
) {
    /** Internal-name prefix every plugin class must start with. */
    val internalPrefix: String get() = pkg.replace('.', '/') + "/"

    val granted: Set<PluginPermission> get() = permissions.mapNotNull { PluginPermission.of(it) }.toSet()

    companion object {
        const val FILE = "delicate.plugin.json"
        const val API_VERSION = 1

        private val json = Json { ignoreUnknownKeys = false }
        private val idPattern = Regex("[a-z0-9-]{3,32}")
        private val segment = Regex("[a-z_][a-z0-9_]*")
        private val hostPattern = Regex("(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")
        private val forbiddenPackages =
            listOf("java", "javax", "jdk", "sun", "kotlin", "kotlinx", "net.minecraft", "net.fabricmc", "com.mojang", "org.lwjgl", "dev.delicate")

        fun parse(bytes: ByteArray): PluginManifest {
            val manifest =
                try {
                    val tree = json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
                    // "minecraft": "26.2" is the short form of ["26.2"].
                    val normalized =
                        (tree["minecraft"] as? JsonPrimitive)?.let { JsonObject(tree + ("minecraft" to JsonArray(listOf(it)))) } ?: tree
                    json.decodeFromJsonElement(serializer(), normalized)
                } catch (e: SerializationException) {
                    throw PluginRejected("$FILE is invalid: ${e.message}")
                } catch (e: CharacterCodingException) {
                    throw PluginRejected("$FILE is not UTF-8")
                } catch (e: IllegalArgumentException) {
                    throw PluginRejected("$FILE is invalid: ${e.message}")
                }
            manifest.validate()
            return manifest
        }
    }

    private fun validate() {
        val problems = mutableListOf<String>()
        if (!idPattern.matches(id)) problems += "id \"$id\" must match ${idPattern.pattern}"
        if (name.isBlank() || name.length > 48) problems += "name must be 1-48 characters"
        if (version.isBlank() || version.length > 32) problems += "version must be 1-32 characters"
        if (authors.size > 8 || authors.any { it.isBlank() || it.length > 32 }) problems += "authors must be up to 8 names of 1-32 characters"
        if ((listOf(name, version) + authors).any { text -> text.any { it < ' ' || it == '\u007f' || it == '§' } }) {
            problems += "name, version and authors may not contain control or formatting characters"
        }
        if (api != API_VERSION) problems += "api $api is not supported (this client supports $API_VERSION)"
        if (description.length > 200 || url.length > 200) problems += "description and url must be up to 200 characters"
        if (depends.isNotEmpty()) problems += "a sandboxed plugin cannot depend on other plugins"

        val segments = pkg.split('.')
        if (segments.size < 2 || !segments.all { segment.matches(it) }) {
            problems += "package \"$pkg\" must be a lowercase dotted name with at least two parts"
        }
        if (forbiddenPackages.any { pkg == it || pkg.startsWith("$it.") }) problems += "package \"$pkg\" is reserved"
        if (!main.startsWith("$pkg.")) problems += "main \"$main\" must be inside package \"$pkg\""

        permissions.filter { PluginPermission.of(it) == null }.forEach { problems += "unknown permission \"$it\"" }
        if (permissions.size != permissions.toSet().size) problems += "permissions are listed twice"

        net.filterNot { hostPattern.matches(it) }.forEach { problems += "net host \"$it\" is not a public host name" }
        if (net.isNotEmpty() && PluginPermission.NET.id !in permissions) problems += "net hosts need the \"net\" permission"

        if (problems.isNotEmpty()) throw PluginRejected(problems)
    }
}
