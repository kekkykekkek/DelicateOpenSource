package dev.delicate.command.commands

import dev.delicate.DelicateMod
import dev.delicate.command.Command
import dev.delicate.command.Suggest
import dev.delicate.config.ConfigManager
import dev.delicate.friend.FriendManager
import java.util.UUID

class FriendCommand :
    Command(
        "friend",
        "Manage friends for the active config",
        ".friend <add|remove|list> [name|uuid]",
        "friends",
        "f",
    ) {
    override val subcommands = listOf("add", "remove", "list")

    override fun suggest(args: List<String>): List<String> {
        if (args.size != 2) return super.suggest(args)
        return when (args[0].lowercase()) {
            "add" -> Suggest.players().filter { FriendManager.findByName(it) == null }
            "remove", "del", "rm" -> FriendManager.all().map { it.lastName }
            else -> emptyList()
        }
    }

    override fun execute(args: List<String>) {
        val action = args.getOrNull(0)?.lowercase() ?: return error("Usage: $usage")

        when (action) {
            "list" -> listFriends()
            "add" -> addFriend(args.getOrNull(1) ?: return error("Usage: .friend add <online name>"))
            "remove", "del", "rm" -> removeFriend(args.getOrNull(1) ?: return error("Usage: .friend remove <name|uuid>"))
            else -> error("Unknown action §f$action§c — use §fadd§c, §fremove§c or §flist")
        }
    }

    private fun listFriends() {
        val all = FriendManager.all()
        if (all.isEmpty()) {
            chat("§7No friends saved in this config")
            return
        }
        chat("§5Friends§8 (${all.size})")
        all.forEach { entry ->
            chat("§d- §f${entry.lastName} §8(${entry.uuid})")
        }
    }

    private fun addFriend(inputName: String) {
        val player =
            onlinePlayers().firstOrNull { it.name.equals(inputName, ignoreCase = true) }
                ?: return error("Player §f$inputName §cis not online")

        val isNew = FriendManager.add(player.uuid, player.name)
        ConfigManager.save(ConfigManager.activeName())
        if (isNew) {
            chat("§aAdded §f${player.name} §ato friends")
        } else {
            chat("§eUpdated friend entry for §f${player.name}")
        }
    }

    private fun removeFriend(token: String) {
        val byUuid = runCatching { UUID.fromString(token) }.getOrNull()
        val removed =
            when {
                byUuid != null -> FriendManager.remove(byUuid)
                else -> FriendManager.removeByName(token)
            }

        if (!removed) {
            error("No friend found for §f$token")
            return
        }

        ConfigManager.save(ConfigManager.activeName())
        chat("§aRemoved friend §f$token")
    }

    private data class OnlinePlayer(
        val uuid: UUID,
        val name: String,
    )

    private fun onlinePlayers(): List<OnlinePlayer> {
        val client = DelicateMod.mc
        val selfUuid = client.player?.uuid
        return client.connection
            ?.onlinePlayers
            ?.asSequence()
            ?.mapNotNull { entry ->
                val profile = entry.profile
                val uuid = profile.id ?: return@mapNotNull null
                val name = profile.name ?: return@mapNotNull null
                if (uuid == selfUuid) return@mapNotNull null
                OnlinePlayer(uuid, name)
            }?.sortedBy { it.name.lowercase() }
            ?.toList()
            ?: emptyList()
    }
}
