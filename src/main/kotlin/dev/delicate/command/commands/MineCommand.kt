package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.util.BaritoneBridge

class MineCommand :
    Command(
        "mine",
        "Start Baritone mining for the given blocks",
        ".mine [count] <block...>",
    ) {
    override fun execute(args: List<String>) {
        if (!BaritoneBridge.isAvailable) return error("Baritone is not installed")
        if (args.isEmpty()) return error("Usage: $usage")

        val cmd = "mine " + args.joinToString(" ")
        if (BaritoneBridge.execute(cmd)) {
            chat("§5mining §f${args.joinToString(" ")}")
        } else {
            error("Baritone rejected §f$cmd")
        }
    }
}
