package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.command.Suggest
import dev.delicate.config.ConfigManager
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.Search
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier

class SearchCommand :
    Command(
        "search",
        "Manage blocks for Search module",
        ".search <add|remove|list|clear> [block]",
        "blocksearch",
    ) {
    override val subcommands = listOf("add", "remove", "list", "clear")

    override fun suggest(args: List<String>): List<String> {
        if (args.size != 2) return super.suggest(args)
        val mod = ModuleManager.get<Search>() ?: return emptyList()
        return when (args[0].lowercase()) {
            "add" -> Suggest.blocks()
            "remove", "rm", "del" -> mod.blocks.value.map { it.removePrefix("minecraft:") }.sorted()
            else -> emptyList()
        }
    }

    override fun execute(args: List<String>) {
        val mod = ModuleManager.get<Search>() ?: return error("Search module not found")
        val action = args.getOrNull(0)?.lowercase() ?: return error("Usage: $usage")

        when (action) {
            "add" -> add(mod, args.getOrNull(1) ?: return error("Usage: .search add <block>"))
            "remove", "rm", "del" -> remove(mod, args.getOrNull(1) ?: return error("Usage: .search remove <block>"))
            "list" -> list(mod)
            "clear" -> clear(mod)
            else -> error("Unknown action §f$action§c — use §fadd§c, §fremove§c, §flist§c or §fclear")
        }
    }

    private fun add(
        mod: Search,
        input: String,
    ) {
        val id = resolveBlockId(input) ?: return error("Unknown block §f$input")

        if (id in mod.blocks) {
            chat("§e$id §7is already in the search list")
            return
        }

        mod.blocks.toggle(id)
        chat("§aAdded §f$id §ato search list")
    }

    private fun remove(
        mod: Search,
        input: String,
    ) {
        val id = resolveBlockId(input) ?: input

        if (id !in mod.blocks) {
            error("§f$id §cis not in the search list")
            return
        }

        mod.blocks.toggle(id)
        chat("§aRemoved §f$id §afrom search list")
    }

    private fun list(mod: Search) {
        val ids = mod.blocks.value
        if (ids.isEmpty()) {
            chat("§7Search list is empty. Use §f.search add <block>")
            return
        }
        chat("§5Search list§8 (${ids.size})")
        ids.sorted().forEach { chat("§d- §f$it") }
    }

    private fun clear(mod: Search) {
        mod.blocks.value = emptySet()
        chat("§aCleared search list")
    }

    private fun resolveBlockId(input: String): String? {
        val id = if (input.contains(":")) input else "minecraft:$input"
        val identifier = Identifier.tryParse(id) ?: return null
        val block = BuiltInRegistries.BLOCK.getOptional(identifier).orElse(null) ?: return null
        return BuiltInRegistries.BLOCK.getKey(block).toString()
    }
}
