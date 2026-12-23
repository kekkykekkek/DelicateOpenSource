package dev.delicate.plugin

import dev.delicate.plugin.verify.PluginManifest

enum class Risk { NONE, LOW, MEDIUM, HIGH }

enum class PluginPermission(
    val id: String,
    /** What it lets a plugin do, for the consent screen. */
    val label: String,
    val risk: Risk,
) {
    MODULES("modules", "Add modules, settings and binds", Risk.NONE),
    RENDER_HUD("render.hud", "Draw on your HUD", Risk.LOW),
    RENDER_WORLD("render.world", "Draw boxes, lines and text in the world", Risk.LOW),
    WORLD_READ("world.read", "See where you are, and the players, entities and blocks near you", Risk.MEDIUM),
    PLAYER_CONTROL("player.control", "Act as you: rotate, move, attack, use items, switch slots", Risk.MEDIUM),
    PACKETS_READ("packets.read", "Read packets the server sends you", Risk.MEDIUM),
    PACKETS_MODIFY("packets.modify", "Cancel, change and send packets", Risk.HIGH),
    CHAT_READ("chat.read", "Read incoming chat, including private messages", Risk.MEDIUM),
    CHAT_SEND("chat.send", "Type in chat and run server commands as you", Risk.HIGH),
    COMMANDS("commands", "Add its own Delicate commands", Risk.LOW),
    STORAGE("storage", "Keep up to 1 MB of its own data", Risk.LOW),
    NET("net", "Connect to the internet", Risk.HIGH),
    ;

    companion object {
        private val byId = entries.associateBy { it.id }

        fun of(id: String): PluginPermission? = byId[id]

        /** - Leaks the consent screen must spell out */
        fun warnings(manifest: PluginManifest): List<String> {
            val granted = manifest.granted
            if (PluginPermission.NET !in granted) return emptyList()
            val hosts = manifest.net.joinToString(", ")
            return buildList {
                if (WORLD_READ in granted) add("This plugin can send your coordinates to $hosts")
                if (CHAT_READ in granted) add("This plugin can send your messages to $hosts")
                if (PACKETS_READ in granted) add("This plugin can send what the server tells you to $hosts")
            }
        }
    }
}
