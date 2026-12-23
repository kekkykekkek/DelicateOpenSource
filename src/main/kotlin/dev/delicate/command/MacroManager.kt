package dev.delicate.command

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.module.setting.Binds
import dev.delicate.util.input.Keys
import net.minecraft.client.Minecraft

/** Keys that type something for you. */
object MacroManager {
    class Macro(
        val key: Int,
        val text: String,
    )

    private val macros = ArrayList<Macro>()

    fun all(): List<Macro> = macros

    fun add(
        key: Int,
        text: String,
    ) {
        macros.add(Macro(key, text))
    }

    /** Removes every macro on [key]. Returns how many there were. */
    fun remove(key: Int): Int {
        val before = macros.size
        macros.removeAll { it.key == key }
        return before - macros.size
    }

    fun clear() = macros.clear()

    /** A key went down, straight from the keyboard callback: every macro on it is sent. */
    fun onKey(
        client: Minecraft,
        key: Int,
        action: Int,
    ) {
        if (action != InputConstants.PRESS || macros.isEmpty() || client.screen != null || client.player == null) return
        macros.filter { it.key == key }.forEach { send(client, it.text) }
    }

    private fun send(
        client: Minecraft,
        text: String,
    ) {
        val connection = client.connection ?: return
        when {
            text.startsWith(CommandManager.PREFIX) -> CommandManager.run(text.removePrefix(CommandManager.PREFIX))
            text.startsWith("/") -> connection.sendCommand(text.drop(1))
            else -> connection.sendChat(text)
        }
    }

    fun toJson(): JsonArray {
        val arr = JsonArray()
        macros.forEach { m ->
            val o = JsonObject()
            o.addProperty("key", m.key)
            o.addProperty("text", m.text)
            arr.add(o)
        }
        return arr
    }

    /** [keyFormat] is the file's "keys" tag: "glfw" (this build), "sdl" (26.3 onwards), or null (older GLFW). */
    fun loadFromJson(
        element: JsonElement?,
        keyFormat: String?,
    ) {
        macros.clear()
        val arr = runCatching { element?.asJsonArray }.getOrNull() ?: return
        arr.forEach { item ->
            val o = runCatching { item.asJsonObject }.getOrNull() ?: return@forEach
            val saved = runCatching { o.get("key").asInt }.getOrNull() ?: return@forEach
            val key =
                when (keyFormat) {
                    Keys.SDL_FORMAT -> saved
                    Binds.SDL_TAG -> Keys.fromSdl(saved)
                    else -> Keys.fromGlfw(saved)
                }
            val text = runCatching { o.get("text").asString }.getOrNull() ?: return@forEach
            if (key != Keys.UNKNOWN && text.isNotBlank()) macros.add(Macro(key, text))
        }
    }
}
