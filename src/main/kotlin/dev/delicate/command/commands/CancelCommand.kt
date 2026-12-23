package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.util.BaritoneBridge

class CancelCommand :
    Command(
        "cancel",
        "Cancel any running Baritone task",
        ".cancel",
        "stop",
        "c",
    ) {
    override fun execute(args: List<String>) {
        if (!BaritoneBridge.isAvailable) return error("Baritone is not installed")
        if (BaritoneBridge.cancel()) {
            chat("§5pathing cancelled")
        } else {
            error("Baritone cancel failed")
        }
    }
}
