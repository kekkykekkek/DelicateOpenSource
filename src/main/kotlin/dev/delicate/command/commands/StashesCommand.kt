package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.world.StashFinder
import dev.delicate.util.BaritoneBridge
import dev.delicate.util.waypoint.WaypointManager
import dev.delicate.util.world.ServerStorage

class StashesCommand :
    Command(
        "stashes",
        "List, navigate to and clear found stashes",
        ".stashes <list [n]|goto [n]|count|clear>",
        "stash",
    ) {
    override val subcommands = listOf("list", "goto", "count", "clear")

    override fun execute(args: List<String>) {
        val module = ModuleManager.get<StashFinder>() ?: return error("StashFinder module not found")

        when (args.firstOrNull()?.lowercase()) {
            "list" -> list(module, args.getOrNull(1))

            "goto" -> goto(module, args.getOrNull(1))

            "count" -> {
                val count = module.count()
                chat("Tracking §f$count§r stash${if (count == 1) "" else "es"}")
            }

            "clear" -> {
                val removed = module.clearAll()
                chat("Cleared §f$removed§r stash${if (removed == 1) "" else "es"}")
            }

            else -> chat("§7Usage: §f$usage")
        }
    }

    private fun list(
        module: StashFinder,
        limitArg: String?,
    ) {
        val stashes = module.snapshot()
        if (stashes.isEmpty()) return chat("No stashes found on §f${ServerStorage.key()}§r yet")

        val limit = limitArg?.toIntOrNull()?.coerceIn(1, 50) ?: 10
        val shown = stashes.take(limit)

        chat("Top §f${shown.size}§r of §f${stashes.size}§r on §f${ServerStorage.key()}§r by score:")
        shown.forEachIndexed { index, stash ->
            chat(" §8${index + 1}.§r ${module.describe(stash)}")
        }
    }

    private fun goto(
        module: StashFinder,
        indexArg: String?,
    ) {
        if (!BaritoneBridge.isAvailable) return error("Baritone is not installed")

        val stashes = module.snapshot()
        if (stashes.isEmpty()) return error("No stashes found yet")

        val index = (indexArg?.toIntOrNull() ?: 1).coerceIn(1, stashes.size)
        val stash = stashes[index - 1]

        val here = WaypointManager.dimension()
        if (stash.dimension != here) {
            return error(
                "Stash $index is in the ${WaypointManager.dimensionName(stash.dimension)}; you are in the " +
                    WaypointManager.dimensionName(here),
            )
        }

        val command = "goto ${stash.x} ${stash.z}"
        if (BaritoneBridge.execute(command)) {
            chat("§5pathing to stash §f${stash.x}, ${stash.z}§r (score §f${stash.score}§r)")
        } else {
            error("Baritone rejected §f$command")
        }
    }
}
