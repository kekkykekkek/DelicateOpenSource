package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.util.BaritoneBridge

class BaritoneCommand :
    Command(
        "baritone",
        "Forward a raw command to Baritone",
        ".baritone <command...>",
        "b",
    ) {
    override fun execute(args: List<String>) {
        if (!BaritoneBridge.isAvailable) return error("Baritone is not installed")
        if (args.isEmpty()) return error("Usage: $usage")

        val cmd = args.joinToString(" ")
        if (BaritoneBridge.execute(cmd)) {
            chat("§5» §7$cmd")
        } else {
            error("Baritone rejected command: §f$cmd")
        }
    }
}
