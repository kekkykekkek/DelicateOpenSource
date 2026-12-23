package dev.delicate.command

import dev.delicate.config.GlobalSettings
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.ColorSetting
import dev.delicate.module.setting.EntityListSetting
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.FloatSetting
import dev.delicate.module.setting.IntSetting
import dev.delicate.module.setting.KeybindSetting
import dev.delicate.module.setting.RangeSetting
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.StringSetting
import dev.delicate.render.ColorSource
import dev.delicate.util.trimmedDecimal

/** Reading and changing settings from chat: `.set <module|global> ...` and `.<module> ...` all land here. */
object ModuleSettings {
    /** What `.set` can reach: a module's settings, or the global ones; [on] is the module's state, null for global. */
    class Target(
        val name: String,
        val settings: List<Setting<*>>,
        val on: Boolean?,
    )

    /** The word `.set` takes for the global settings. */
    const val GLOBAL = "global"

    val global: Target get() = Target("Global", GlobalSettings.settings, null)

    fun target(module: Module) = Target(module.name, all(module), module.enabled)

    /** A module by its name, or the global settings by [GLOBAL]. */
    fun target(name: String): Target? = if (name.equals(GLOBAL, ignoreCase = true)) global else ModuleManager.getByName(name)?.let { target(it) }

    /** Everything the ClickGUI shows for [module], hidden pages included. */
    fun all(module: Module): List<Setting<*>> = module.settings + listOfNotNull(module.hide, module.bind)

    /** A setting's name as typed: "Place Range" is place-range. */
    fun token(name: String): String = name.lowercase().replace(' ', '-')

    fun find(
        target: Target,
        typed: String,
    ): Setting<*>? {
        val wanted = Setting.normalize(typed)
        return target.settings.firstOrNull { Setting.normalize(it.name) == wanted }
            ?: target.settings.firstOrNull { setting -> setting.aliases.any { Setting.normalize(it) == wanted } }
    }

    fun find(
        module: Module,
        typed: String,
    ) = find(target(module), typed)

    /** No arguments lists the settings, one shows it, more sets it to the rest of the line. */
    fun run(
        target: Target,
        args: List<String>,
    ) {
        if (args.isEmpty()) return list(target)
        val setting = find(target, args[0]) ?: return CommandManager.chat("§c${target.name} has no setting §f${args[0]}§c — try §f${CommandManager.PREFIX}set ${target.name.lowercase()}")
        if (args.size == 1) return show(target, setting)

        val before = setting.format()
        val problem = setting.parse(args.drop(1).joinToString(" "))
        if (problem != null) return CommandManager.chat("§c$problem")
        CommandManager.chat("§5${target.name} §7› ${setting.name}: §f$before §7→ §f${setting.format()}")
    }

    fun run(
        module: Module,
        args: List<String>,
    ) = run(target(module), args)

    fun suggest(
        target: Target,
        args: List<String>,
    ): List<String> {
        if (args.size <= 1) return target.settings.map { token(it.name) }
        val setting = find(target, args[0]) ?: return emptyList()
        return if (args.size == 2) values(setting) else emptyList()
    }

    fun suggest(
        module: Module,
        args: List<String>,
    ) = suggest(target(module), args)

    /** Values worth offering for [setting]: its options, its current value, or its bounds. */
    fun values(setting: Setting<*>): List<String> = when (setting) {
        is BooleanSetting -> listOf("on", "off", "toggle")

        is EnumSetting -> setting.values.map { token(it) }

        is IntSetting -> listOf(setting.format(), setting.min.toString(), setting.max.toString()).distinct()

        is FloatSetting -> listOf(setting.format(), trimmedDecimal(setting.min), trimmedDecimal(setting.max)).distinct()

        is RangeSetting -> listOf(setting.format(), "${setting.lowest}-${setting.lowest}", "${setting.lowest}-${setting.highest}").distinct()

        is ColorSetting -> {
            val hex = listOf(setting.format().takeIf { it.startsWith("#") } ?: "#FFFFFF")
            if (setting.syncable) hex + ColorSource.entries.map { it.display.lowercase() } else hex
        }

        is KeybindSetting -> listOf("none")

        // A secret is never offered back: a suggestion would print it in the chat box.
        is StringSetting -> if (setting.secret) listOf("clear") else listOf(setting.value).filter { it.isNotEmpty() }

        is EntityListSetting -> {
            val shown = setting.value.map { "-" + it.removePrefix("minecraft:") }
            listOf("clear") + shown + setting.registryIds().filter { it !in setting.value }.map { "+" + it.removePrefix("minecraft:") }
        }
    }

    /** The settings the ClickGUI shows right now, so a paged module lists its open page; capped so chat stays readable. */
    private fun list(target: Target) {
        val state = when (target.on) {
            true -> " §7(§aon§7)"
            false -> " §7(§coff§7)"
            null -> ""
        }
        val shown = target.settings.filter { it.isVisible }
        val pairs = shown.take(MAX_LISTED).joinToString("§7, ") { "§f${token(it.name)} §7${it.format()}" }
        val rest = target.settings.size - minOf(shown.size, MAX_LISTED)
        val more = if (rest > 0) " §8(+$rest more: Tab after the name lists them all)" else ""
        CommandManager.chat("§5${target.name}$state§7: $pairs$more")
    }

    private const val MAX_LISTED = 30

    private fun show(
        target: Target,
        setting: Setting<*>,
    ) {
        val range =
            when (setting) {
                is IntSetting -> " §8(${setting.min} to ${setting.max})"
                is FloatSetting -> " §8(${trimmedDecimal(setting.min)} to ${trimmedDecimal(setting.max)})"
                is RangeSetting -> " §8(low-high, each ${setting.lowest} to ${setting.highest})"
                is EnumSetting -> " §8(${setting.values.joinToString(", ")})"
                else -> ""
            }
        val about = setting.description.takeIf { it.isNotBlank() }?.let { " §7— $it" } ?: ""
        CommandManager.chat("§5${target.name} §7› ${setting.name}: §f${setting.format()}$range$about")
    }
}
