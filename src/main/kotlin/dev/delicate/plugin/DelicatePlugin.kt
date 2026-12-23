package dev.delicate.plugin

import com.google.gson.JsonObject
import dev.delicate.command.Command
import dev.delicate.command.CommandManager
import dev.delicate.config.ConfigManager
import dev.delicate.event.EventBus
import dev.delicate.gui.kit.Icons
import dev.delicate.hud.HudPart
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.client.Minecraft
import org.slf4j.Logger
import java.nio.file.Path
import java.util.function.Consumer

/**
 * The class a plugin's main class extends, in Kotlin or Java.
 *
 * Delicate constructs it once (a Kotlin `object`'s `INSTANCE`, or the public no-argument constructor) and calls
 * [onLoad]. Everything registered through it is tracked and taken back down on unload, so a plugin can be swapped
 * out mid-game without leaving a module in the GUI, a listener on the bus or a name in the command list.
 *
 * ```kotlin
 * object ExamplePlugin : DelicatePlugin() {
 *     override fun onLoad() {
 *         register(ExampleModule())
 *         on<ClientTickEvent> { logger.info("tick") }
 *     }
 * }
 * ```
 *
 * ```java
 * public final class ExamplePlugin extends DelicatePlugin {
 *     @Override public void onLoad() {
 *         register(new ExampleModule());
 *         on(ClientTickEvent.class, event -> getLogger().info("tick"));
 *     }
 * }
 * ```
 */
abstract class DelicatePlugin {
    internal lateinit var container: PluginContainer

    val mc: Minecraft get() = Minecraft.getInstance()

    val info: PluginInfo get() = container.info

    val id: String get() = container.info.id

    /** Logs as `Delicate/<plugin name>`, so a plugin's output is traceable to it. */
    val logger: Logger get() = container.logger

    /** A folder of the plugin's own, `delicate/plugins/<id>/`, created on first use. */
    val folder: Path get() = container.folder

    /**
     * Free-form state saved in the active config under this plugin's id. It travels with the config profile and is
     * kept while the plugin is uninstalled. Call [markDirty] after changing it.
     */
    val data: JsonObject get() = container.data

    /** Called once when the plugin is loaded. Register everything here. */
    open fun onLoad() {}

    /** Called when the plugin is unloaded, before its features are removed. */
    open fun onUnload() {}

    protected fun register(vararg modules: Module) = modules.forEach(container::addModule)

    protected fun register(vararg commands: Command) = commands.forEach(container::addCommand)

    /**
     * A category with a panel in the ClickGUI, for the plugin's modules to use. [icon] is a glyph from
     * `dev.delicate.gui.kit.Icons`. Names are shared: one of the client's own names gives that category, and plugins
     * asking for the same name share one panel, which goes when the last of them unloads.
     */
    @JvmOverloads
    protected fun category(
        name: String,
        icon: Char = Icons.LIST,
    ): Category = container.addCategory(name, icon)

    /** HUD parts are owned by one of the plugin's modules and drawn with the client's HUD theme. */
    protected fun register(vararg parts: HudPart) = parts.forEach(container::addPart)

    /**
     * Subscribes for as long as the plugin is loaded. Listeners a module needs only while it is enabled belong in the
     * module instead, where they come off on disable.
     */
    protected inline fun <reified T : Any> on(
        priority: Int = EventBus.Priority.NORMAL,
        noinline listener: (T) -> Unit,
    ) {
        EventBus.on(this, priority, listener)
    }

    /** [on] for Java: `on(ClientTickEvent.class, event -> ...)`. */
    protected fun <T : Any> on(
        type: Class<T>,
        listener: Consumer<T>,
    ) = on(type, EventBus.Priority.NORMAL, listener)

    protected fun <T : Any> on(
        type: Class<T>,
        priority: Int,
        listener: Consumer<T>,
    ) = EventBus.subscribe(this, type.kotlin, priority) { listener.accept(it) }

    /** Prints to chat with the client's prefix. */
    fun chat(message: String) = CommandManager.chat(message)

    /** Marks the config dirty so changed settings or [data] reach disk. */
    fun markDirty() = ConfigManager.markDirty()

    override fun toString() = if (::container.isInitialized) container.info.toString() else javaClass.simpleName
}
