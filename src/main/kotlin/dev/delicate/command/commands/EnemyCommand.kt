package dev.delicate.command.commands

import dev.delicate.DelicateMod
import dev.delicate.command.Command
import dev.delicate.command.Suggest
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import java.util.UUID

class EnemyCommand :
    Command(
        "enemy",
        "Mark players as enemies: their own colour, their own alerts, and a trigger for AutoLog",
        ".enemy <add|remove|list|clear> [name|uuid]",
        "enemies",
    ) {
    override val subcommands = listOf("add", "remove", "list", "clear")

    override fun suggest(args: List<String>): List<String> {
        if (args.size != 2) return super.suggest(args)
        return when (args[0].lowercase()) {
            "add" -> Suggest.players().filter { EnemyManager.findByName(it) == null }
            "remove", "del", "rm" -> EnemyManager.all().map { it.lastName }
            else -> emptyList()
        }
    }

    override fun execute(args: List<String>) {
        when (args.getOrNull(0)?.lowercase()) {
            "list", null -> list()

            "add" -> add(args.getOrNull(1) ?: return error("Usage: .enemy add <online name>"))

            "remove", "del", "rm" -> remove(args.getOrNull(1) ?: return error("Usage: .enemy remove <name|uuid>"))

            "clear" -> {
                EnemyManager.clear()
                chat("§7Enemy list cleared")
            }

            else -> error("Usage: $usage")
        }
    }

    private fun list() {
        val all = EnemyManager.all()
        if (all.isEmpty()) return chat("§7No enemies. Mark one with §f.enemy add <name>")
        chat("§cEnemies§8 (${all.size})")
        all.forEach { chat("§c- §f${it.lastName} §8(${it.uuid})") }
    }

    private fun add(name: String) {
        val selfUuid = DelicateMod.mc.player?.uuid
        val profile =
            DelicateMod.mc.connection
                ?.onlinePlayers
                ?.map { it.profile }
                ?.firstOrNull { it.id != selfUuid && it.name.equals(name, ignoreCase = true) }
                ?: return error("Player §f$name §cis not online")
        val wasFriend = FriendManager.isFriend(profile.id)
        val isNew = EnemyManager.add(profile.id, profile.name)
        when {
            wasFriend -> chat("§f${profile.name} §7moved from friends to enemies")
            isNew -> chat("§7Marked §f${profile.name} §7as an enemy")
            else -> chat("§7Updated enemy entry for §f${profile.name}")
        }
    }

    private fun remove(token: String) {
        val byUuid = runCatching { UUID.fromString(token) }.getOrNull()
        val removed = if (byUuid != null) EnemyManager.remove(byUuid) else EnemyManager.removeByName(token)
        if (!removed) return error("No enemy found for §f$token")
        chat("§7Removed §f$token §7from enemies")
    }
}
