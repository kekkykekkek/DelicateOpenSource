package dev.delicate.command.commands

import dev.delicate.DelicateMod
import dev.delicate.command.Command
import kotlin.math.floor

class CoordsCommand : Command("coords", "Copy your coordinates to the clipboard", ".coords", "copycoords") {
    override fun execute(args: List<String>) {
        val player = DelicateMod.mc.player ?: return error("Not in a world")
        val text = "${floor(player.x).toInt()} ${floor(player.y).toInt()} ${floor(player.z).toInt()}"
        DelicateMod.mc.keyboardHandler.clipboard = text
        chat("§7Copied §f$text")
    }
}
