package dev.delicate.command.commands

import dev.delicate.DelicateMod
import dev.delicate.command.Command
import dev.delicate.kit.Kit
import dev.delicate.kit.KitManager

class KitCommand :
    Command(
        "kit",
        "Save your inventory as a kit, and pick the kit ChestStealer and Regear fill you back up to",
        ".kit <save|use|remove|rename|list|show> [name]",
        "kits",
    ) {
    override val subcommands = listOf("save", "use", "remove", "rename", "list", "show")

    override fun execute(args: List<String>) {
        when (args.getOrNull(0)?.lowercase()) {
            "save", "add" -> save(args)
            "use", "load", "select" -> use(args)
            "remove", "delete", "del", "rm" -> remove(args)
            "rename" -> rename(args)
            "show" -> show(args)
            "list", null -> list()
            else -> error("Usage: $usage")
        }
    }

    override fun suggest(args: List<String>): List<String> = when {
        args.size == 1 -> subcommands
        args.size == 2 && args[0].lowercase() == "use" -> KitManager.names() + NONE
        args.size == 2 && args[0].lowercase() in NAMED -> KitManager.names()
        else -> emptyList()
    }

    private fun save(args: List<String>) {
        val name = args.getOrNull(1) ?: return error("Usage: .kit save <name>")
        if (!KitManager.validName(name) || name.equals(NONE, ignoreCase = true)) {
            return error("A kit name is one word of letters, digits, dashes and underscores")
        }
        val player = DelicateMod.mc.player ?: return error("Not in a world")
        val kit = Kit.capture(name, player.inventory)
        if (kit.slots.isEmpty()) return error("Your inventory is empty")
        KitManager.put(kit)
        chat("§7Saved kit §f$name §7(${kit.slots.size} slots) and picked it")
    }

    private fun use(args: List<String>) {
        val name = args.getOrNull(1) ?: return error("Usage: .kit use <name|none>")
        if (name.equals(NONE, ignoreCase = true)) {
            KitManager.use(null)
            return chat("§7No kit picked")
        }
        if (!KitManager.use(name)) return error("No kit called §f$name")
        chat("§7Using kit §f${KitManager.current()?.name}")
    }

    private fun remove(args: List<String>) {
        val name = args.getOrNull(1) ?: return error("Usage: .kit remove <name>")
        if (!KitManager.remove(name)) return error("No kit called §f$name")
        chat("§7Removed kit §f$name")
    }

    private fun rename(args: List<String>) {
        val from = args.getOrNull(1)
        val to = args.getOrNull(2)
        if (from == null || to == null) return error("Usage: .kit rename <name> <new name>")
        if (!KitManager.validName(to) || to.equals(NONE, ignoreCase = true)) {
            return error("A kit name is one word of letters, digits, dashes and underscores")
        }
        if (KitManager.find(from) == null) return error("No kit called §f$from")
        if (!KitManager.rename(from, to)) return error("There is already a kit called §f$to")
        chat("§7Kit §f$from §7is now §f$to")
    }

    private fun show(args: List<String>) {
        val kit =
            args.getOrNull(1)?.let { KitManager.find(it) ?: return error("No kit called §f$it") }
                ?: KitManager.current()
                ?: return error("No kit picked. Usage: .kit show <name>")
        chat("§5Kit §f${kit.name}§8 (${kit.slots.size} slots)")
        kit.slots.values
            .groupingBy { it }
            .eachCount()
            .forEach { (item, slots) ->
                val potion = item.potion?.let { " §8(${it.removePrefix(NAMESPACE)})" }.orEmpty()
                chat("§d- §f${item.id.removePrefix(NAMESPACE)}$potion §7in $slots slot${if (slots == 1) "" else "s"}")
            }
    }

    private fun list() {
        val kits = KitManager.all()
        if (kits.isEmpty()) return chat("§7No kits. Save one with §f.kit save <name>")
        val current = KitManager.current()
        chat("§5Kits§8 (${kits.size})")
        kits.forEach { chat("§d- §f${it.name} §8${it.slots.size} slots${if (it === current) " §a(in use)" else ""}") }
    }

    private companion object {
        const val NONE = "none"
        const val NAMESPACE = "minecraft:"
        val NAMED = setOf("remove", "delete", "del", "rm", "rename", "show", "save")
    }
}
