package dev.delicate.plugin.api

/** A plugin's entry point, named by `main` in its manifest. */
@PluginExtensible
abstract class Plugin {
    abstract fun onLoad(ctx: PluginContext)

    open fun onUnload() {}
}

interface PluginContext {
    val id: String
    val log: PluginLog
    val modules: PluginModules
    val commands: PluginCommands
    val storage: PluginStorage
    val events: PluginEvents
    val world: PluginWorld
    val player: PluginPlayer
    val packets: PluginPackets
    val chat: PluginChat
    val net: PluginNet
}

interface PluginLog {
    fun info(message: String)

    fun warn(message: String)

    fun error(message: String)
}

@RequiresPermission("modules")
interface PluginModules {
    /** Shows [module] in the ClickGUI; call from `onLoad`. */
    fun register(module: PluginModule)
}

@RequiresPermission("commands")
interface PluginCommands {
    /** Runs as `.<plugin id> <name> args...`. */
    fun register(
        name: String,
        description: String,
        handler: (args: List<String>, out: CommandOutput) -> Unit,
    )
}

interface CommandOutput {
    fun info(text: String)

    fun error(text: String)
}

/** Up to 1 MB of strings, kept between sessions. */
@RequiresPermission("storage")
interface PluginStorage {
    fun get(key: String): String?

    fun put(
        key: String,
        value: String,
    )

    fun remove(key: String)

    fun keys(): List<String>
}
