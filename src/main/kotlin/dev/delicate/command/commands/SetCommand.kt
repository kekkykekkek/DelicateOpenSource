package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.command.ModuleSettings
import dev.delicate.command.Suggest

class SetCommand :
    Command(
        "set",
        "List a module's settings, or the global ones, show one, or change it; `.<module> ...` does the same",
        ".set <module|global> [setting] [value]",
        "setting",
    ) {
    override fun execute(args: List<String>) {
        val name = args.getOrNull(0) ?: return error("Usage: $usage")
        val target = ModuleSettings.target(name) ?: return error("Unknown module: §f$name")
        ModuleSettings.run(target, args.drop(1))
    }

    override fun suggest(args: List<String>): List<String> {
        if (args.size == 1) return listOf(ModuleSettings.GLOBAL) + Suggest.modules()
        val target = ModuleSettings.target(args[0]) ?: return emptyList()
        return ModuleSettings.suggest(target, args.drop(1))
    }
}
