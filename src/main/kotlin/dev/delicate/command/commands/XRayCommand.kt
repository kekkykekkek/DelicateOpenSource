package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.command.Suggest
import dev.delicate.config.ConfigManager
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.XRay
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier

class XRayCommand :
    Command(
        "xray",
        "Manage blocks for XRay module",
        ".xray <add|remove|list|clear|reset> [block]",
    ) {
    override val subcommands = listOf("add", "remove", "list", "clear", "reset")

    override fun suggest(args: List<String>): List<String> {
        if (args.size != 2) return super.suggest(args)
        val mod = ModuleManager.get<XRay>() ?: return emptyList()
        return when (args[0].lowercase()) {
            "add" -> Suggest.blocks()
            "remove", "rm", "del" -> mod.blocks.value.map { it.removePrefix("minecraft:") }.sorted()
            else -> emptyList()
        }
    }

    override fun execute(args: List<String>) {
        val mod = ModuleManager.get<XRay>() ?: return error("XRay module not found")
        val action = args.getOrNull(0)?.lowercase() ?: return error("Usage: $usage")

        when (action) {
            "add" -> add(mod, args.getOrNull(1) ?: return error("Usage: .xray add <block>"))
            "remove", "rm", "del" -> remove(mod, args.getOrNull(1) ?: return error("Usage: .xray remove <block>"))
            "list" -> list(mod)
            "clear" -> clear(mod)
            "reset" -> reset(mod)
            else -> error("Unknown action §f$action§c — use §fadd§c, §fremove§c, §flist§c, §fclear§c or §freset")
        }
    }

    private fun add(
        mod: XRay,
        input: String,
    ) {
        val id = resolveBlockId(input) ?: return error("Unknown block §f$input")
        if (id in mod.blocks) return chat("§e$id §7is already in the xray list")
        mod.blocks.toggle(id)
        chat("§aAdded §f$id §ato xray list")
    }

    private fun remove(
        mod: XRay,
        input: String,
    ) {
        val id = resolveBlockId(input) ?: input
        if (id !in mod.blocks) return error("§f$id §cis not in the xray list")
        mod.blocks.toggle(id)
        chat("§aRemoved §f$id §afrom xray list")
    }

    private fun list(mod: XRay) {
        val ids = mod.blocks.value
        if (ids.isEmpty()) return chat("§7XRay list is empty. Use §f.xray add <block>")
        chat("§5XRay list§8 (${ids.size})")
        ids.sorted().forEach { chat("§d- §f$it") }
    }

    private fun clear(mod: XRay) {
        mod.blocks.value = emptySet()
        chat("§aCleared xray list")
    }

    private fun reset(mod: XRay) {
        mod.blocks.reset()
        chat("§aReset xray list to defaults")
    }

    private fun resolveBlockId(input: String): String? {
        val id = if (input.contains(":")) input else "minecraft:$input"
        val identifier = Identifier.tryParse(id) ?: return null
        val block = BuiltInRegistries.BLOCK.getOptional(identifier).orElse(null) ?: return null
        return BuiltInRegistries.BLOCK.getKey(block).toString()
    }
}
