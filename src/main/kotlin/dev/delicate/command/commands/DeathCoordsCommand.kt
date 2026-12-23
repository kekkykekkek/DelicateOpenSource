package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.module.modules.misc.CoordLogger

class DeathCoordsCommand : Command("deathcoords", "Show where you last died this session", ".deathcoords", "lastdeath") {
    override fun execute(args: List<String>) {
        val last = CoordLogger.lastDeath ?: return chat("§7No death recorded this session. CoordLogger records them while it is on")
        chat("§7Last death: §f$last")
    }
}
