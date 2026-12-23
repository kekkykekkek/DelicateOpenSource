package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.command.CommandManager

class HelpCommand : Command("help", "List all commands", ".help", "?") {
    override fun execute(args: List<String>) {
        CommandManager.commands.forEach { cmd ->
            val aliases =
                if (cmd.aliases.isNotEmpty()) {
                    " §7(${cmd.aliases.joinToString(", ")})"
                } else {
                    ""
                }
            chat("§5${cmd.usage}§7$aliases §8— §r${cmd.description}")
        }
        chat("§7Any module's name works as a command too: §f${CommandManager.PREFIX}<module> [setting] [value]§7. Tab completes names and values.")
    }
}
