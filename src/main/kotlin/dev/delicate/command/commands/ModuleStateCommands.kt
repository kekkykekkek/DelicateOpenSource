package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.command.ModuleSettings
import dev.delicate.command.Suggest
import dev.delicate.module.ModuleManager

class DrawnCommand : Command("drawn", "Show or hide a module in the HUD module list", ".drawn <module>", "hide") {
    override fun execute(args: List<String>) {
        val name = args.getOrNull(0) ?: return listHidden()
        val module = ModuleManager.getByName(name) ?: return error("Unknown module: §f$name")
        module.drawn = !module.drawn
        chat("§f${module.name} §7is ${if (module.drawn) "§ashown" else "§chidden"} §7in the module list")
    }

    override fun suggest(args: List<String>) = if (args.size == 1) Suggest.modules() else emptyList()

    private fun listHidden() {
        val hidden = ModuleManager.modules.filter { !it.drawn }
        if (hidden.isEmpty()) return chat("§7Every module is shown in the module list")
        chat("§7Hidden: §f${hidden.joinToString("§7, §f") { it.name }}")
    }
}

class ResetCommand :
    Command(
        "reset",
        "Put a module's settings, or one setting of a module or the global ones, back to the default",
        ".reset <module> [setting] | .reset global <setting>",
    ) {
    override fun execute(args: List<String>) {
        val name = args.getOrNull(0) ?: return error("Usage: $usage")
        val target = ModuleSettings.target(name) ?: return error("Unknown module: §f$name")
        val settingName = args.getOrNull(1)
        if (settingName == null) {
            // The global settings hold the theme, so they are only ever reset one at a time.
            val module = ModuleManager.getByName(name) ?: return error("Name the global setting to reset")
            module.resetSettings()
            return chat("§f${module.name} §7settings reset to defaults")
        }
        val setting = ModuleSettings.find(target, settingName) ?: return error("${target.name} has no setting §f$settingName")
        setting.reset()
        chat("§5${target.name} §7› ${setting.name} reset to §f${setting.format()}")
    }

    override fun suggest(args: List<String>): List<String> {
        if (args.size == 1) return listOf(ModuleSettings.GLOBAL) + Suggest.modules()
        val target = ModuleSettings.target(args[0]) ?: return emptyList()
        return if (args.size == 2) target.settings.map { ModuleSettings.token(it.name) } else emptyList()
    }
}
