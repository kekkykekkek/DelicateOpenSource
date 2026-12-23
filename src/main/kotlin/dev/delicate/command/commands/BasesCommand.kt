package dev.delicate.command.commands

import dev.delicate.DelicateMod
import dev.delicate.command.Command
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.world.BaseFinder
import dev.delicate.util.BaritoneBridge
import dev.delicate.util.waypoint.WaypointManager
import dev.delicate.util.world.ServerStorage

private const val WHY_LINES = 12

class BasesCommand :
    Command(
        "bases",
        "List, navigate to and clear the bases BaseFinder found",
        ".bases <list [n]|goto [n]|count|why|rescan|stats|clear>",
        "base",
    ) {
    override val subcommands = listOf("list", "goto", "count", "why", "rescan", "stats", "clear")

    override fun execute(args: List<String>) {
        val module = ModuleManager.get<BaseFinder>() ?: return error("BaseFinder module not found")

        when (args.firstOrNull()?.lowercase()) {
            "list" -> list(module, args.getOrNull(1))

            "goto" -> goto(module, args.getOrNull(1))

            "count" -> {
                val count = module.bases().size
                chat("Found §f$count§r base${if (count == 1) "" else "s"} on §f${ServerStorage.key()}")
            }

            "rescan" -> {
                if (!module.enabled) return error("BaseFinder is off")
                module.rescanLoaded()
                chat("Reading every loaded chunk again")
            }

            "stats" -> chat("BaseFinder: ${module.stats.describe()}; ${module.slowReads} over 5 ms; ${module.pendingScans()} waiting")

            "why" -> {
                val player = DelicateMod.mc.player ?: return error("Not in a world")
                val lines = module.explain(player.chunkPosition().x, player.chunkPosition().z)
                if (lines.isEmpty()) return error("This chunk is not loaded")
                lines.take(WHY_LINES).forEach { chat("§7$it") }
            }

            "clear" -> {
                val removed = module.clearAll()
                chat("Cleared §f$removed§r base${if (removed == 1) "" else "s"} and their waypoints")
            }

            else -> chat("§7Usage: §f$usage")
        }
    }

    private fun list(
        module: BaseFinder,
        limitArg: String?,
    ) {
        val bases = module.bases()
        if (bases.isEmpty()) return chat("No bases found on §f${ServerStorage.key()}§r yet")
        val limit = limitArg?.toIntOrNull()?.coerceIn(1, 50) ?: 10
        val shown = bases.take(limit)
        chat("Top §f${shown.size}§r of §f${bases.size}§r on §f${ServerStorage.key()}§r by score:")
        shown.forEachIndexed { index, base -> chat(" §8${index + 1}.§r ${module.describe(base)}") }
    }

    private fun goto(
        module: BaseFinder,
        indexArg: String?,
    ) {
        if (!BaritoneBridge.isAvailable) return error("Baritone is not installed")
        val bases = module.bases()
        if (bases.isEmpty()) return error("No bases found yet")
        val index = (indexArg?.toIntOrNull() ?: 1).coerceIn(1, bases.size)
        val base = bases[index - 1]
        val here = WaypointManager.dimension()
        if (base.dimension != here) {
            return error("Base $index is in the ${WaypointManager.dimensionName(base.dimension)}; you are in the ${WaypointManager.dimensionName(here)}")
        }
        val box = base.box()
        val command = "goto ${box.centerX()} ${box.centerZ()}"
        if (BaritoneBridge.execute(command)) chat("§5pathing to base §f#${base.id}§r at §f${box.centerX()}, ${box.centerZ()}") else error("Baritone rejected §f$command")
    }
}
