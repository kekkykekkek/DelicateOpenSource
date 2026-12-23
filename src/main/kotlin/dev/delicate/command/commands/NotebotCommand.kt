package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.misc.Notebot

class NotebotCommand :
    Command(
        "notebot",
        "List and play songs from config/delicate/songs",
        ".notebot <list|play <file>|stop>",
        "nb",
    ) {
    override val subcommands = listOf("list", "play", "stop")

    override fun execute(args: List<String>) {
        val module = ModuleManager.get<Notebot>() ?: return error("Notebot module not found")
        when (args.getOrNull(0)?.lowercase()) {
            "list" -> {
                val songs = Notebot.songsFolder().listFiles { f -> f.isFile && f.extension.lowercase() in setOf("nbs", "txt") }.orEmpty()
                if (songs.isEmpty()) return chat("§7No songs in §f${Notebot.songsFolder().path}")
                chat("§7Songs: §f" + songs.sortedBy { it.name.lowercase() }.joinToString("§7, §f") { it.name })
            }

            "play" -> {
                val name = args.drop(1).joinToString(" ").ifBlank { return error("Usage: .notebot play <file>") }
                module.song.value = name
                if (module.enabled) module.disable()
                module.enable()
            }

            "stop" -> module.disable()

            else -> error("Usage: $usage")
        }
    }
}
