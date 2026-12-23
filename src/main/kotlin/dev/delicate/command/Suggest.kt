package dev.delicate.command

import dev.delicate.DelicateMod
import dev.delicate.command.commands.BindCommand
import dev.delicate.module.ModuleManager
import net.minecraft.core.registries.BuiltInRegistries

/** Lists commands offer while their arguments are typed. */
object Suggest {
    fun modules(): List<String> = ModuleManager.modules.map { it.name.lowercase() }

    fun bindableModules(): List<String> = ModuleManager.modules.filter { it.bindable }.map { it.name.lowercase() }

    /** Key names a bind accepts, plus "none". */
    fun keys(): List<String> = listOf("none") + BindCommand.KEY_MAP.keys.sorted() + (3..8).map { "mouse$it" }

    fun blocks(): List<String> = BuiltInRegistries.BLOCK.keySet().map { it.path }.sorted()

    /** Players on the tab list. */
    fun players(): List<String> = DelicateMod.mc.connection?.onlinePlayers?.map { it.profile.name }?.sorted() ?: emptyList()
}
