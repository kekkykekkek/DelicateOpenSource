package com.example.delicate

import dev.delicate.command.Command

/** Answers to `.example` with whatever prefix is set. */
class ExampleCommand : Command("example", "Shows what the example plugin is doing", ".example [reset]", "ex") {
    override fun execute(args: List<String>) {
        if (args.firstOrNull()?.lowercase() == "reset") {
            ExamplePlugin.data.addProperty("joins", 0)
            ExamplePlugin.markDirty()
            return chat("§7Join counter reset")
        }
        val module = ExamplePlugin.module
        chat("§5Example §7module is ${if (module.enabled) "§aon" else "§coff"}§7, ${module.ticks} ticks since it was turned on")
        chat("§7Servers joined with this config: §f${ExamplePlugin.data.get("joins")?.asInt ?: 0}")
    }

    /** What Tab offers after the name; the chat box keeps those starting with what is typed. */
    override fun suggest(args: List<String>) = if (args.size == 1) listOf("reset") else emptyList()
}
