package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.world.NewChunks
import dev.delicate.util.waypoint.WaypointManager

class NewChunksCommand : Command("newchunks", "Manage tracked new chunks", ".newchunks <clear|count>", "nc") {
    override val subcommands = listOf("clear", "count")

    override fun execute(args: List<String>) {
        val module = ModuleManager.get<NewChunks>() ?: return error("NewChunks module not found")
        val here = WaypointManager.dimensionName(WaypointManager.dimension())

        when (args.firstOrNull()?.lowercase()) {
            "clear" -> {
                val count = module.clear()
                chat("Cleared §f$count§r tracked chunk${if (count == 1) "" else "s"} in the $here, saved ones too")
            }

            "count" -> {
                val count = module.count()
                val old = module.oldCount()
                chat("Tracking §f$count§r new chunk${if (count == 1) "" else "s"} and §f$old§r old in the $here")
            }

            else -> chat("§7Usage: §f$usage")
        }
    }
}
