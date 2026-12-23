package dev.delicate.plugin

import com.google.gson.JsonObject
import dev.delicate.command.Command
import dev.delicate.command.CommandManager
import dev.delicate.event.EventBus
import dev.delicate.gui.HudEditor
import dev.delicate.hud.HudPart
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.HudModule
import dev.delicate.plugin.api.Plugin
import dev.delicate.plugin.guard.GuardedPlugin
import dev.delicate.plugin.verify.PreparedPlugin
import org.slf4j.LoggerFactory
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path

enum class PluginState(
    val display: String,
) {
    /** Read off disk, not loaded yet. */
    PENDING("Pending"),

    LOADED("Loaded"),

    /** Unloaded by hand; its file is still there and it can be loaded again. */
    UNLOADED("Unloaded"),

    /** Threw while loading, or was turned away. [PluginContainer.error] says why. */
    FAILED("Failed"),

    /** New, changed, or asking for more: waits until the user approves it in the Plugins window. */
    AWAITING("Needs approval"),

    /** A sandboxed plugin its guard switched off, for running too long or failing too often. */
    STOPPED("Stopped"),
}

/** What a plugin may reach, decided by the class its main class extends. */
enum class PluginAccess(
    val display: String,
) {
    /** Extends [DelicatePlugin]: everything Delicate and Minecraft can do, as a mod can. */
    FULL("Full access"),

    /** Extends `dev.delicate.plugin.api.Plugin`: checked before it runs, and limited to the permissions it lists. */
    SANDBOXED("Sandboxed"),
}

/** Where a plugin came from, which decides what reloading it can do. */
enum class PluginSource {
    /** A jar in `delicate/plugins/`: loaded, unloaded and reloaded in game. */
    FILE,

    /** A Fabric mod with a `delicate` entrypoint. Its mixins are already applied; only its features come and go. */
    MOD,
}

/**
 * One plugin as the client knows it: what it says about itself, where it came from, and everything it registered.
 *
 * Registration goes through here rather than the managers directly, so unloading stays the exact inverse of loading:
 * a new kind of registerable thing is added next to [addModule] and removed in [unregisterAll], with nowhere else to
 * forget it.
 */
class PluginContainer(
    val info: PluginInfo,
    val source: PluginSource,
    val file: File?,
    classLoader: URLClassLoader?,
    val access: PluginAccess = PluginAccess.FULL,
    /** From the dev folder: loaded without approval and reloaded when its jar changes. */
    val dev: Boolean = false,
) {
    /** Null for a mod plugin, and for a file plugin while it is unloaded and its jar released. */
    internal var classLoader: URLClassLoader? = classLoader

    /** The plugin whose unload took this one down with it, so loading that one brings this back. */
    internal var heldBy: String? = null

    /** The copy of [file] the loaded classes come from, so the jar itself can be replaced while it runs. */
    internal var copy: Path? = null

    /** [file]'s size and time when it was last read, for noticing a new build. */
    internal var stamp: Long = 0

    /** The jar's SHA-256, which an approval is for. */
    var sha256: String? = null
        internal set

    /** Every reason it is not running, for the Plugins window; [error] is the first. */
    var reasons: List<String> = emptyList()
        internal set(value) {
            field = value.map(PluginInfo::clean)
        }

    // ---- a sandboxed plugin ----

    /** Its verified, instrumented classes, ready to load. */
    internal var prepared: PreparedPlugin? = null

    /** Its strikes and stop state while it runs; kept after a stop for the window's "recent problems". */
    var guard: GuardedPlugin? = null
        internal set

    internal var handle: PluginHandle? = null
    internal var context: PluginContextImpl? = null
    internal var sandboxed: Plugin? = null

    /** The permissions it asks for, in its manifest. */
    val permissions: List<PluginPermission> get() = prepared?.manifest?.granted.orEmpty().sortedBy { it.ordinal }

    val netHosts: List<String> get() = prepared?.manifest?.net.orEmpty()

    /** Leaks the approval must spell out, such as coordinates sent to a host. */
    val warnings: List<String> get() = prepared?.manifest?.let(PluginPermission::warnings).orEmpty()

    /** HUD elements of its sandboxed parts, drawn by the sandbox runtime. */
    val elements = mutableListOf<HudEditor.HudElement>()

    val logger = LoggerFactory.getLogger("Delicate/${info.name}")!!

    var state: PluginState = PluginState.PENDING
        internal set

    /** One line saying why the plugin is not running, shown in the GUI and in chat. */
    var error: String? = null
        internal set

    var instance: DelicatePlugin? = null
        internal set

    /** Persisted with the config under this plugin's id; see [DelicatePlugin.data]. */
    var data: JsonObject = JsonObject()
        internal set

    val modules = mutableListOf<Module>()
    val commands = mutableListOf<Command>()
    val parts = mutableListOf<HudPart>()
    val categories = mutableListOf<Category>()

    val folder: Path
        get() =
            PluginManager.directory.resolve(info.id).also {
                if (!Files.exists(it)) runCatching { Files.createDirectories(it) }
            }

    internal fun addModule(module: Module) {
        module.pluginOwner = info.id
        modules.add(module)
        ModuleManager.register(module)
    }

    internal fun addCommand(command: Command) {
        val refused = CommandManager.register(command)
        if (refused != null) {
            logger.warn("Command .${command.name} was not added: $refused")
            return
        }
        commands.add(command)
    }

    internal fun addCategory(
        name: String,
        icon: Char,
    ): Category = Category.add(info.id, name, icon).also { if (!it.builtIn && it !in categories) categories.add(it) }

    internal fun addPart(part: HudPart) {
        if (!part.element.id.startsWith("${info.id}:")) {
            logger.warn("HUD part \"${part.element.id}\" should be named \"${info.id}:...\" so its place is kept while the plugin is out")
        }
        parts.add(part)
        ModuleManager.get<HudModule>()?.addPluginPart(part)
    }

    /** Takes back everything the plugin registered. Safe to call on a half-loaded plugin. */
    internal fun unregisterAll() {
        val hud = ModuleManager.get<HudModule>()
        parts.forEach { hud?.removePluginPart(it) }
        modules.forEach { module ->
            runCatching { module.disable() }
                .onFailure { logger.error("[${info.name}] ${module.name} threw while being disabled", it) }
            ModuleManager.unregister(module)
        }
        commands.forEach(CommandManager::unregister)

        instance?.let { EventBus.unsubscribeAll(it) }
        categories.forEach { Category.release(info.id, it) }
        elements.forEach(HudEditor::unregister)
        elements.clear()
        // A HUD part joins the editor when it is built, so one built and never registered is swept up by its id.
        HudEditor.all.filter { it.id.startsWith("${info.id}:") }.forEach(HudEditor::unregister)

        categories.clear()
        parts.clear()
        modules.clear()
        commands.clear()
    }

    override fun toString() = "${info.name} ${info.version}"
}
