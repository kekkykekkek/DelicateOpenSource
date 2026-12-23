package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.module.ModuleManager

class PanicCommand : Command("panic", "Switch off every module at once", ".panic") {
    override fun execute(args: List<String>) {
        val on = ModuleManager.modules.filter { it.enabled && it.bindable }
        on.forEach { it.disable() }
        chat(if (on.isEmpty()) "§7Nothing was on" else "§cSwitched off §f${on.size} §cmodules")
    }
}
