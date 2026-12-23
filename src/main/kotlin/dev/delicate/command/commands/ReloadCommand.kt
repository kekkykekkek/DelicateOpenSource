package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.config.ConfigManager

/** Reads the active config back from disk, for edits made to the file by hand. */
class ReloadCommand : Command("reload", "Reload the active config from disk", ".reload") {
    override fun execute(args: List<String>) {
        val name = ConfigManager.activeName()
        ConfigManager.load(name)
        chat("§aReloaded §f$name")
    }
}
