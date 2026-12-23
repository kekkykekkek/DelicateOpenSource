package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.command.CommandManager
import dev.delicate.config.ConfigManager
import dev.delicate.config.GlobalSettings

class PrefixCommand : Command("prefix", "Change the command prefix", ".prefix <new prefix>") {
    override fun execute(args: List<String>) {
        val next = args.getOrNull(0) ?: return chat("§7The prefix is §f${CommandManager.PREFIX}")
        if (!GlobalSettings.isValidPrefix(next)) {
            return error("A prefix is one to three characters, with no spaces, and cannot start with §f/§c, which belongs to the server")
        }
        GlobalSettings.prefix = next
        ConfigManager.markDirty()
        chat("§aThe prefix is now §f$next§a — try §f${next}help")
    }
}
