package dev.delicate.plugin

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.InputStream

/**
 * What a plugin says about itself, read from the `delicate.plugin.json` at the root of its jar (or from
 * `fabric.mod.json` when it ships as a Fabric mod).
 *
 * [api] decides whether a plugin may run at all, and [mainClass] is the class extending [DelicatePlugin].
 */
data class PluginInfo(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val authors: List<String>,
    val url: String,
    val mainClass: String,
    val api: Int,
    val depends: List<String>,
    /** Minecraft versions it runs on, as "26.2" (which also takes 26.2.x); empty takes any. */
    val minecraft: List<String> = emptyList(),
) {
    override fun toString() = "$name $version"

    companion object {
        const val FILE_NAME = "delicate.plugin.json"

        /** Text from a plugin, without control or formatting characters, so it cannot pass for the client's own. */
        @JvmStatic
        fun clean(text: String): String = text.map { if (it < ' ' || it == '\u007f' || it == '§') ' ' else it }.joinToString("")

        /** Ids are used as config keys and typed in commands, so they stay to this shape. */
        private val ID_PATTERN = Regex("[a-z0-9][a-z0-9_-]{1,31}")

        fun read(stream: InputStream): PluginInfo {
            val json =
                stream.reader().use {
                    JsonParser.parseReader(it) as? JsonObject
                        ?: throw PluginException("$FILE_NAME is not a JSON object")
                }
            return fromJson(json)
        }

        fun fromJson(json: JsonObject): PluginInfo {
            val id = json.string("id") ?: throw PluginException("$FILE_NAME is missing \"id\"")
            if (!ID_PATTERN.matches(id)) {
                throw PluginException("Plugin id \"$id\" must be 2-32 characters of a-z, 0-9, - or _")
            }

            val main = json.string("main") ?: throw PluginException("$FILE_NAME is missing \"main\"")

            val api =
                json.get("api")?.takeIf { it.isJsonPrimitive }?.asInt
                    ?: throw PluginException("$FILE_NAME is missing \"api\" (this client serves API ${PluginApi.VERSION})")

            return PluginInfo(
                id = id,
                name = clean(json.string("name") ?: id).take(48),
                version = clean(json.string("version") ?: "0.0.0").take(32),
                description = clean(json.string("description") ?: "").take(200),
                authors = json.strings("authors").map { clean(it).take(32) }.take(8),
                url = clean(json.string("url") ?: "").take(200),
                mainClass = main,
                api = api,
                depends = json.strings("depends"),
                minecraft = json.get("minecraft")?.takeIf { it.isJsonPrimitive }?.let { listOf(it.asString) } ?: json.strings("minecraft"),
            )
        }

        private fun JsonObject.string(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }

        private fun JsonObject.strings(key: String): List<String> = get(key)
            ?.takeIf { it.isJsonArray }
            ?.asJsonArray
            ?.mapNotNull { it.takeIf { e -> e.isJsonPrimitive }?.asString }
            ?: emptyList()
    }
}

/** A plugin was rejected for a reason worth showing the user in one line. */
class PluginException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
