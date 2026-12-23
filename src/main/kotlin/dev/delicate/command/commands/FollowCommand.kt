package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.command.Suggest
import dev.delicate.util.BaritoneBridge

class FollowCommand :
    Command(
        "follow",
        "Follow a player with Baritone",
        ".follow <player> | players | entities | stop",
    ) {
    override fun suggest(args: List<String>) = if (args.size == 1) listOf("players", "entities", "stop") + Suggest.players() else emptyList()

    override fun execute(args: List<String>) {
        if (!BaritoneBridge.isAvailable) return error("Baritone is not installed")

        val cmd =
            when (val first = args.getOrNull(0)?.lowercase()) {
                null -> return error("Usage: $usage")

                "stop", "cancel", "off" -> "follow "

                // empty target stops follow
                "players" -> "follow players"

                "entities" -> "follow entities"

                else -> "follow player $first"
            }

        if (BaritoneBridge.execute(cmd)) {
            chat("§5follow: §f${args.joinToString(" ")}")
        } else {
            error("Baritone rejected §f$cmd")
        }
    }
}
