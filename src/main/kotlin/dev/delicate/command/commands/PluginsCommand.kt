package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.plugin.PluginAccess
import dev.delicate.plugin.PluginContainer
import dev.delicate.plugin.PluginManager
import dev.delicate.plugin.PluginSource
import dev.delicate.plugin.PluginState

class PluginsCommand :
    Command(
        "plugins",
        "List, load, unload and reload plugins",
        ".plugins [reload|load|unload|info] [name]",
        "plugin",
    ) {
    override fun execute(args: List<String>) {
        val action = args.getOrNull(0)?.lowercase() ?: return list()
        val target = args.getOrNull(1)

        when (action) {
            "list" -> list()

            "folder" -> chat("§7Plugins live in §f${PluginManager.directory}")

            "reload" -> {
                if (target == null) {
                    PluginManager.reloadAll()
                    return list()
                }
                val container = find(target) ?: return
                val fresh = PluginManager.reload(container)
                report(fresh, "reloaded")
            }

            "load" -> {
                val container = find(target ?: return error("Usage: .plugins load <name>")) ?: return
                if (container.state == PluginState.LOADED) return error("§f${container.info.name}§c is already loaded")
                PluginManager.enable(container)
                report(container, "loaded")
            }

            "unload" -> {
                val container = find(target ?: return error("Usage: .plugins unload <name>")) ?: return
                if (container.state != PluginState.LOADED) return error("§f${container.info.name}§c is not loaded")
                val gone = PluginManager.disable(container).filter { it !== container }
                chat("§f${container.info.name} §7unloaded")
                if (gone.isNotEmpty()) chat("§7Also unloaded, as they depend on it: §f${gone.joinToString("§7, §f") { it.info.name }}")
            }

            "autoreload" -> {
                when (target?.lowercase()) {
                    "on" -> PluginManager.autoReload = true
                    "off" -> PluginManager.autoReload = false
                    null -> PluginManager.autoReload = !PluginManager.autoReload
                    else -> return error("Usage: .plugins autoreload [on|off]")
                }
                chat("§7Auto reload is ${if (PluginManager.autoReload) "§aon§7: new builds dropped in the folder load by themselves" else "§coff"}")
            }

            "info" -> info(find(target ?: return error("Usage: .plugins info <name>")) ?: return)

            else -> error("Unknown action §f$action§c — use §flist§c, §fload§c, §funload§c, §freload§c or §finfo")
        }
    }

    override fun suggest(args: List<String>): List<String> = when (args.size) {
        1 -> listOf("list", "load", "unload", "reload", "info", "folder", "autoreload")
        2 -> if (args[0].lowercase() == "autoreload") listOf("on", "off") else PluginManager.plugins.map { it.info.id }
        else -> emptyList()
    }

    private fun list() {
        val plugins = PluginManager.plugins
        if (plugins.isEmpty()) {
            chat("§7No plugins installed. Drop a jar in §f${PluginManager.directory}")
            return
        }

        chat("§5Plugins §7(${plugins.count { it.state == PluginState.LOADED }}/${plugins.size} loaded)")
        plugins.forEach { container ->
            val features = container.modules.size
            val detail =
                when {
                    container.error != null -> "§c${container.error}"
                    features > 0 -> "§7$features module${if (features == 1) "" else "s"}"
                    else -> "§7${container.info.description.take(60)}"
                }
            chat(" ${state(container)} §f${container.info.name} §8${container.info.version} §8— $detail")
        }
    }

    private fun info(container: PluginContainer) {
        val info = container.info
        chat("§5${info.name} §7${info.version} ${state(container)}")
        if (info.description.isNotBlank()) chat(" §7${info.description}")
        if (info.authors.isNotEmpty()) chat(" §7by §f${info.authors.joinToString(", ")}")
        if (info.url.isNotBlank()) chat(" §7${info.url}")
        chat(" §7API §f${info.api}§7, ${if (container.source == PluginSource.FILE) "jar §f${container.file?.name}" else "Fabric mod"}")
        chat(" §7${container.access.display}${if (container.dev) "§7, from the dev folder" else ""}")
        if (container.access == PluginAccess.SANDBOXED) {
            val asked = container.permissions.joinToString(", ") { it.id }.ifEmpty { "none" }
            chat(" §7Permissions: §f$asked${if (container.netHosts.isNotEmpty()) " §7(net: ${container.netHosts.joinToString(", ")})" else ""}")
            container.warnings.forEach { chat(" §c$it") }
        }
        container.sha256?.let { chat(" §7SHA-256 §8${it.take(16)}…") }

        if (container.modules.isNotEmpty()) chat(" §7Modules: §f${container.modules.joinToString(", ") { it.name }}")
        if (container.commands.isNotEmpty()) chat(" §7Commands: §f${container.commands.joinToString(", ") { ".${it.name}" }}")
        if (container.parts.isNotEmpty()) chat(" §7HUD: §f${container.parts.joinToString(", ") { it.element.displayName }}")
        container.reasons.drop(1).take(4).forEach { chat(" §c$it") }
        container.error?.let { chat(" §c$it") }
    }

    private fun report(
        container: PluginContainer,
        verb: String,
    ) {
        if (container.state == PluginState.LOADED) {
            chat("§f${container.info.name} §7$verb")
        } else if (container.state == PluginState.AWAITING) {
            chat("§6${container.info.name} §7needs approval first: ${container.error}. Approve it on the Plugins tab of the ClickGUI")
        } else {
            error("§f${container.info.name}§c ${container.error ?: "did not load"}")
        }
    }

    /** Matches on id first, then on display name, so both `.plugins info Example` forms work. */
    private fun find(name: String): PluginContainer? {
        val container =
            PluginManager.byId(name)
                ?: PluginManager.plugins.firstOrNull { it.info.name.equals(name, ignoreCase = true) }

        if (container == null) error("No plugin called §f$name")
        return container
    }

    private fun state(container: PluginContainer): String = when (container.state) {
        PluginState.LOADED -> "§a●"
        PluginState.FAILED -> "§c●"
        PluginState.UNLOADED -> "§8●"
        PluginState.PENDING -> "§e●"
        PluginState.AWAITING -> "§6●"
        PluginState.STOPPED -> "§c●"
    }
}
