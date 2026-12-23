package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.command.Suggest
import dev.delicate.module.ModuleManager
import dev.delicate.util.input.Keys

class UnbindCommand : Command("unbind", "Remove a module's keybind", ".unbind <module>") {
    override fun execute(args: List<String>) {
        val moduleName = args.getOrNull(0) ?: return error("Usage: $usage")
        val module = ModuleManager.getByName(moduleName) ?: return error("Unknown module: §f$moduleName")
        val hadKey = module.key != Keys.UNKNOWN
        module.key = Keys.UNKNOWN
        chat(if (hadKey) "§5${module.name} §runbound" else "§5${module.name} §7had no binding")
    }

    override fun suggest(args: List<String>) = if (args.size == 1) Suggest.bindableModules() else emptyList()
}
