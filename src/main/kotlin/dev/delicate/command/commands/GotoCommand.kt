package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.util.BaritoneBridge

class GotoCommand :
    Command(
        "goto",
        "Path to a coordinate with Baritone",
        ".goto <x> <y> <z> | <x> <z> | <y>",
        "g",
    ) {
    override fun execute(args: List<String>) {
        if (!BaritoneBridge.isAvailable) return error("Baritone is not installed")
        if (args.isEmpty()) return error("Usage: $usage")

        args.forEach {
            if (it.toDoubleOrNull() == null) return error("§f$it§c is not a number")
        }
        if (args.size !in 1..3) return error("Usage: $usage")

        val cmd = "goto " + args.joinToString(" ")
        if (BaritoneBridge.execute(cmd)) {
            chat("§5pathing to §f${args.joinToString(" ")}")
        } else {
            error("Baritone rejected §f$cmd")
        }
    }
}
