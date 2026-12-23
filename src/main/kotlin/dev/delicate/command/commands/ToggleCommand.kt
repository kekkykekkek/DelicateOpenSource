package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.command.Suggest
import dev.delicate.module.ModuleManager

class ToggleCommand : Command("toggle", "Toggle a module on or off", ".toggle <module>", "t") {
    override fun execute(args: List<String>) {
        val name = args.getOrNull(0) ?: return error("Usage: $usage")
        val module = ModuleManager.getByName(name) ?: return error("Unknown module: §f$name")
        module.toggle()
        chat("${module.name} ${if (module.enabled) "§aenabled" else "§cdisabled"}")
    }

    override fun suggest(args: List<String>) = if (args.size == 1) Suggest.modules() else emptyList()
}
