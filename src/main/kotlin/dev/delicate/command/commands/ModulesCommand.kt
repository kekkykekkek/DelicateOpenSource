package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.module.Category
import dev.delicate.module.ModuleManager

class ModulesCommand : Command("modules", "List all modules", ".modules", "mods") {
    override fun execute(args: List<String>) {
        Category.entries.forEach { cat ->
            val mods = ModuleManager.modules.filter { it.category == cat }
            if (mods.isEmpty()) return@forEach
            val list =
                mods.joinToString("§8, §r") {
                    if (it.enabled) "§a${it.name}" else it.name
                }
            chat("§5${cat.displayName}§8: §r$list")
        }
    }
}
