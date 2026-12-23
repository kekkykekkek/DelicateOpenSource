package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.command.MacroManager
import dev.delicate.config.ConfigManager

class MacroCommand :
    Command(
        "macro",
        "Bind a key to a chat message, a server command or a Delicate command",
        ".macro <add|remove|list|clear> [key] [text]",
        "macros",
    ) {
    override val subcommands = listOf("add", "remove", "list", "clear")

    override fun execute(args: List<String>) {
        when (args.getOrNull(0)?.lowercase()) {
            "add" -> add(args)

            "remove", "del", "rm" -> remove(args)

            "clear" -> {
                MacroManager.clear()
                ConfigManager.markDirty()
                chat("§7All macros removed")
            }

            "list", null -> list()

            else -> error("Usage: $usage")
        }
    }

    private fun add(args: List<String>) {
        val keyName = args.getOrNull(1) ?: return error("Usage: .macro add <key> <text>")
        val key = BindCommand.KEY_MAP[keyName.lowercase()] ?: return error("Unknown key: §f$keyName")
        val text = args.drop(2).joinToString(" ")
        if (text.isBlank()) return error("Usage: .macro add <key> <text>")
        MacroManager.add(key, text)
        ConfigManager.markDirty()
        chat("§f${keyName.lowercase()} §7now sends §f$text")
    }

    private fun remove(args: List<String>) {
        val keyName = args.getOrNull(1) ?: return error("Usage: .macro remove <key>")
        val key = BindCommand.KEY_MAP[keyName.lowercase()] ?: return error("Unknown key: §f$keyName")
        val n = MacroManager.remove(key)
        if (n == 0) return error("No macro on §f${keyName.lowercase()}")
        ConfigManager.markDirty()
        chat("§7Removed §f$n §7macro${if (n == 1) "" else "s"} from §f${keyName.lowercase()}")
    }

    private fun list() {
        val all = MacroManager.all()
        if (all.isEmpty()) return chat("§7No macros. Add one with §f.macro add <key> <text>")
        chat("§5Macros§8 (${all.size})")
        all.forEach { chat("§d- §f${BindCommand.keyName(it.key)} §8→ §7${it.text}") }
    }
}
