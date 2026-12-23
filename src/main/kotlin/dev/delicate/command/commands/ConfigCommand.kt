package dev.delicate.command.commands

import dev.delicate.command.ChatAction
import dev.delicate.command.Command
import dev.delicate.command.CommandManager
import dev.delicate.config.ConfigManager
import dev.delicate.config.ConfigShare
import dev.delicate.config.ImportRequest
import dev.delicate.config.ImportSource
import dev.delicate.config.ShareCloud
import dev.delicate.module.ModuleManager
import java.io.File

class ConfigCommand :
    Command(
        "config",
        "Save, load, list and share configs",
        ".config <save|load|list> [name] | share [modules...] [binds] | export <file> [modules...] [binds] | import [code|file] [confirm] | unshare <code>",
        "cfg",
    ) {
    override val subcommands = listOf("save", "load", "list", "share", "export", "import", "unshare")

    override fun suggest(args: List<String>): List<String> {
        if (args.size == 2 && args[0].lowercase() in setOf("save", "load")) return ConfigManager.list()
        if (args.size == 2 && args[0].lowercase() == "unshare") return ConfigShare.sharedCodes()
        return super.suggest(args)
    }

    override fun execute(args: List<String>) {
        val action = args.getOrNull(0) ?: return error("Usage: $usage")
        val name = args.getOrNull(1) ?: "default"

        when (action.lowercase()) {
            "save" -> {
                if (!ConfigManager.save(name)) return error("§f$name§c is one of Delicate's own files; pick another name")
                chat("§5Config §f$name §rsaved")
            }

            "load" -> {
                if (!ConfigManager.load(name)) return error("No config called §f$name§c could be loaded")
                chat("§5Config §f$name §rloaded")
            }

            "list" -> {
                val names = ConfigManager.list()
                if (names.isEmpty()) {
                    chat("§7No configs saved yet")
                } else {
                    chat("§5Configs§r: " + names.joinToString("§7, §f", "§f"))
                }
            }

            // The whole config, or only the modules named: `.config share AutoCrystal Offhand`. A short code from the share server.
            "share" -> {
                if (ShareCloud.busy) return error("A share is already on its way")
                val options = options(args.drop(1)) ?: return
                chat("§7Sharing...")
                ConfigShare.share(options) { chat(ConfigShare.shareLine(it)) }
            }

            // Takes a code this PC shared off the server, with the delete key kept when it was shared.
            "unshare" -> {
                val code = args.getOrNull(1)?.let(ShareCloud::parseShortCode) ?: return error("Write the code as XXXX-XXXX")
                ConfigShare.unshare(code) { _, line -> chat(line) }
            }

            // The full code to a file under config/delicate/shared, for sharing without the server.
            "export" -> {
                val file = args.getOrNull(1) ?: return error("Usage: .config export <file> [modules...] [binds]")
                val options = options(args.drop(2)) ?: return
                chat(ConfigShare.shareToClipboard(options, file))
            }

            // A short code, a file under config/delicate/shared, or else the clipboard: previewed first, applied on confirm.
            "import" -> import(args.drop(1))

            else -> error("Unknown action §f$action§c — use §fsave§c, §fload§c, §flist§c, §fshare§c, §fexport§c, §fimport§c or §funshare")
        }
    }

    /**
     * `.config import [code|file] [confirm [id]]`. A confirm naming the waiting preview applies it; anything else is
     * read, checked and previewed without changing anything.
     */
    private fun import(words: List<String>) {
        val request = ImportRequest.of(words) { File(ConfigShare.sharedDir, "$it.txt").isFile }
        if (request.confirm) {
            ConfigShare.confirm(request.source, request.id)?.let { pending ->
                ConfigShare
                    .apply(pending)
                    .onSuccess {
                        chat("§5Imported§r ${it.modules} modules, ${it.settings} settings as §f${it.profile}§r. Your previous config is still saved as §f${it.previous}§r.")
                    }.onFailure { chat("§cCould not import: ${it.message}") }
                return
            }
        }
        val arg =
            when (val source = request.source) {
                is ImportSource.ShortCode -> ShareCloud.pretty(source.code)
                is ImportSource.SharedFile -> source.name
                is ImportSource.Clipboard -> source.profile
                is ImportSource.Pasted -> null
            }
        ConfigShare.prepare(request.source) { result ->
            result
                .onSuccess { pending ->
                    if (request.confirm) chat("§7Check what this code does first, then confirm again.")
                    pending.preview.lines(colours = true).forEach(::chat)
                    val confirm = confirmLine(arg, pending.id)
                    CommandManager.chat("§7Check the list above.", ChatAction("Apply", confirm, "Fills in $confirm; press Enter to apply"))
                }.onFailure { chat("§cCould not import: ${it.message}") }
        }
    }

    /** What to share from the words after the action; null once it has said a module doesn't exist. */
    private fun options(words: List<String>): ConfigShare.Options? {
        val binds = words.any { it.equals("binds", ignoreCase = true) }
        val names = words.filterNot { it.equals("binds", ignoreCase = true) }
        val modules =
            names.map {
                ModuleManager.getByName(it) ?: run {
                    error("No module called §f$it")
                    return null
                }
            }
        return ConfigShare.Options(modules.ifEmpty { null }, binds)
    }

    companion object {
        /** The command the chat's Apply link fills in, with the player's own prefix. */
        fun confirmLine(
            arg: String?,
            id: String,
        ): String = "${CommandManager.PREFIX}config import ${arg?.let { "$it " }.orEmpty()}confirm $id"
    }
}
