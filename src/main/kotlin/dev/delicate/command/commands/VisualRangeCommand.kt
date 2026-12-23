package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.misc.VisualRange

class VisualRangeCommand : Command("visualrange", "Manage logout spots", ".visualrange <list|clear>", "vr") {
    override val subcommands = listOf("list", "clear")

    override fun execute(args: List<String>) {
        val module = ModuleManager.get<VisualRange>() ?: return error("VisualRange module not found")

        when (args.firstOrNull()?.lowercase()) {
            "clear" -> {
                val count = module.spotCount()
                module.clearSpots()
                chat("Cleared §f$count§r logout spot${if (count == 1) "" else "s"}")
            }

            "list" -> {
                val spots = module.listSpots()
                if (spots.isEmpty()) {
                    chat("No logout spots recorded")
                    return
                }

                chat("§f${spots.size}§r logout spot${if (spots.size == 1) "" else "s"}:")
                spots.forEach { chat("  $it") }
            }

            else -> chat("§7Usage: §f$usage")
        }
    }
}
