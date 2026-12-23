package dev.delicate.module

import dev.delicate.DelicateMod
import dev.delicate.config.ConfigManager
import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.ModuleToggleEvent
import dev.delicate.gui.kit.Icons
import dev.delicate.module.setting.*
import dev.delicate.module.setting.ListKind
import dev.delicate.plugin.PluginManager
import dev.delicate.render.ColorSource
import dev.delicate.util.ActionScheduler
import dev.delicate.util.input.Keys
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.Minecraft
import java.util.function.Consumer

/** A panel modules sit in: the client's nine, then any plugins add with `DelicatePlugin.category`. */
class Category private constructor(
    /** What the config saves the panel under: the built-ins' own names, `plugin:<name>` for a plugin's. */
    val name: String,
    val displayName: String,
    /** A glyph from the client's icon font (`gui.kit.Icons`), drawn in the panel header. */
    val icon: Char,
    /** One of the client's nine. */
    val builtIn: Boolean,
) {
    /** Ids of the plugins using it; a plugin's category goes when the last of them unloads. */
    val plugins: Set<String> get() = holders

    private val holders = LinkedHashSet<String>()

    override fun toString() = displayName

    companion object {
        @JvmField val MOVEMENT = Category("MOVEMENT", "Movement", Icons.MOVEMENT, true)

        @JvmField val COMBAT = Category("COMBAT", "Combat", Icons.COMBAT, true)

        /** Legit modules: they act only on what the crosshair is already on and never turn you. */
        @JvmField val GHOST = Category("GHOST", "Ghost", Icons.GHOST, true)

        @JvmField val EXPLOITS = Category("EXPLOITS", "Exploits", Icons.EXPLOITS, true)

        @JvmField val RENDER = Category("RENDER", "Render", Icons.RENDER, true)

        @JvmField val PLAYER = Category("PLAYER", "Player", Icons.PLAYER, true)

        @JvmField val WORLD = Category("WORLD", "World", Icons.WORLD, true)

        @JvmField val MISC = Category("MISC", "Misc", Icons.MISC, true)

        @JvmField val CLIENT = Category("CLIENT", "Client", Icons.CLIENT, true)

        private val builtIns = listOf(MOVEMENT, COMBAT, GHOST, EXPLOITS, RENDER, PLAYER, WORLD, MISC, CLIENT)
        private val added = ArrayList<Category>()

        /** Bumped when a plugin adds or removes a category, so the GUI's panels follow. */
        @JvmStatic
        var revision = 0
            private set

        /** The client's categories, then plugins' in the order they were added. */
        @JvmStatic
        val entries: List<Category> get() = if (added.isEmpty()) builtIns else builtIns + added

        /**
         * The category called [displayName], ignoring case: a built-in one, a panel another plugin made, or a new one
         * with [icon].
         */
        internal fun add(
            plugin: String,
            displayName: String,
            icon: Char,
        ): Category {
            val clean = displayName.trim()
            require(clean.isNotEmpty()) { "a category needs a name" }
            builtIns.firstOrNull { it.displayName.equals(clean, ignoreCase = true) }?.let { return it }
            val category =
                added.firstOrNull { it.displayName.equals(clean, ignoreCase = true) }
                    ?: Category("plugin:$clean", clean, icon, false).also {
                        added.add(it)
                        revision++
                    }
            category.holders.add(plugin)
            return category
        }

        /** [plugin] no longer uses [category]; it goes once no plugin does. */
        internal fun release(
            plugin: String,
            category: Category,
        ) {
            if (category.builtIn || !category.holders.remove(plugin)) return
            if (category.holders.isEmpty() && added.remove(category)) revision++
        }
    }
}

abstract class Module
@JvmOverloads
constructor(
    val name: String,
    val description: String,
    val category: Category,
    key: Int = Keys.UNKNOWN,
    /** Whether a key may toggle this module. */
    val bindable: Boolean = true,
    /** Whether [hide] starts on, for modules that are always on and say nothing in the list. */
    hidden: Boolean = false,
) {
    val mc: Minecraft get() = DelicateMod.mc

    /** The id of the plugin that registered this module, or null for the client's own; plugin modules save under it. */
    var pluginOwner: String? = null
        internal set
    val settings = mutableListOf<Setting<*>>()

    /** Names configs, share codes and binds used for this module before a rename. Read it only after construction. */
    open val oldNames: List<String> = emptyList()

    /** The bind, or null when this module is not worth binding. */
    val bind: KeybindSetting? =
        if (bindable) {
            KeybindSetting(
                "Bind",
                "Toggles $name. Click, then press a key or a mouse side button; hold Ctrl, Shift or Alt for a combo. " +
                    "Right-click clears it, middle-click switches between toggle and hold",
                key,
                combos = true,
            )
        } else {
            null
        }

    /** The bind that toggles this module, packed as [dev.delicate.module.setting.Binds] describes, or [Keys.UNKNOWN] for none. */
    var key: Int
        get() = bind?.value ?: Keys.UNKNOWN
        set(value) {
            bind?.value = value
        }

    /** Keeps this module out of the HUD's module list; saved as the module's `drawn` flag, outside [settings]. */
    val hide = BooleanSetting("Hide", "Leave $name out of the HUD's module list while it is on", hidden)

    /** Settings currently shown in the GUI. */
    fun visibleSettings(): List<Setting<*>> {
        val shown = settings.filter { it.isVisible } + hide
        return if (bind == null) shown else shown + bind
    }

    var enabled: Boolean = false
        private set

    /** Whether the HUD's module list shows this module while it is on. */
    var drawn: Boolean
        get() = !hide.value
        set(value) {
            hide.value = !value
        }

    /** What the ArrayList shows after the name, in grey. */
    open val info: String?
        get() = (settings.firstOrNull { it is EnumSetting && it.name == "Mode" } as EnumSetting?)?.current

    /** [info] for the module list; a plugin's override that throws shows nothing rather than breaking the HUD. */
    fun infoOrNull(): String? = if (pluginOwner == null) {
        info
    } else {
        try {
            info
        } catch (_: Throwable) {
            null
        }
    }

    open fun onRegister() {}

    open fun onEnable() {}

    open fun onDisable() {}

    open fun onReset(reason: ResetReason) {}

    fun toggle() {
        if (enabled) disable() else enable()
    }

    /** Switches on. If [onEnable] throws, whatever it set up is undone and the module stays off. */
    fun enable() {
        if (enabled) return
        enabled = true
        try {
            onEnable()
        } catch (t: Throwable) {
            enabled = false
            EventBus.unsubscribeAll(this)
            releaseShared()
            if (pluginOwner != null) PluginManager.moduleFailed(this, "turning on", t) else Faults.failedToStart(this, t)
            return
        }
        // onEnable can switch it straight back off when it has nothing to work with; then it never came on.
        if (!enabled) return
        ConfigManager.markDirty()
        EventBus.post(ModuleToggleEvent(this, true))
    }

    /** Switches off. Listeners and held rotations, slots and actions are released even if [onDisable] throws. */
    fun disable() {
        if (!enabled) return
        enabled = false
        try {
            onDisable()
        } catch (t: Throwable) {
            if (pluginOwner != null) PluginManager.moduleFailed(this, "turning off", t) else Faults.report(this, t)
        }
        EventBus.unsubscribeAll(this)
        releaseShared()
        ConfigManager.markDirty()
        EventBus.post(ModuleToggleEvent(this, false))
    }

    /** Puts every setting back to its default. The bind, Hide and the on/off state are left alone. */
    fun resetSettings() {
        settings.forEach { it.reset() }
        ConfigManager.markDirty()
    }

    /** Releases rotation, hotbar (on screen and server-only) and queued actions held for this module. Runs after [onDisable]. */
    private fun releaseShared() {
        ActionScheduler.cancel(this)
        RotationManager.withdraw(this)
        InventoryManager.releaseSlot(this)
        InventoryManager.releaseServerSlot(this)
    }

    /** Subscribe to an event, automatically unsubscribed when the module is disabled. */
    protected inline fun <reified T : Any> onEvent(
        priority: Int = EventBus.Priority.NORMAL,
        noinline listener: (T) -> Unit,
    ) {
        EventBus.on(this, priority, listener)
    }

    /** Runs [action] whenever any of [watched] changes, from the GUI, a command or a config load. */
    protected fun watch(
        vararg watched: Setting<*>,
        action: () -> Unit,
    ) {
        for (setting in watched) setting.onChange(action)
    }

    /** [onEvent] for Java: subscribed while the module is enabled. */
    protected fun <T : Any> onEvent(
        type: Class<T>,
        listener: Consumer<T>,
    ) = onEvent(type, EventBus.Priority.NORMAL, listener)

    protected fun <T : Any> onEvent(
        type: Class<T>,
        priority: Int,
        listener: Consumer<T>,
    ) = EventBus.subscribe(this, type.kotlin, priority) { listener.accept(it) }

    /** Subscribe for as long as the module is registered, on or off; a plugin's come off when it unloads. */
    protected inline fun <reified T : Any> onEventPersistent(
        priority: Int = EventBus.Priority.NORMAL,
        noinline listener: (T) -> Unit,
    ) {
        EventBus.on(persistent, priority, listener)
    }

    /** [onEventPersistent] for Java. */
    protected fun <T : Any> onEventPersistent(
        type: Class<T>,
        listener: Consumer<T>,
    ) = onEventPersistent(type, EventBus.Priority.NORMAL, listener)

    protected fun <T : Any> onEventPersistent(
        type: Class<T>,
        priority: Int,
        listener: Consumer<T>,
    ) = EventBus.subscribe(persistent, type.kotlin, priority) { listener.accept(it) }

    /** Owns the module's [onEventPersistent] listeners, which stay through disable and go with [ModuleManager.unregister]. */
    class Persistent internal constructor(
        val module: Module,
    ) {
        override fun toString() = "${module.name} (persistent)"
    }

    @PublishedApi
    internal val persistent = Persistent(this)

    @JvmOverloads
    protected fun bool(
        name: String,
        description: String = "",
        default: Boolean = false,
    ) = BooleanSetting(name, description, default).also { settings.add(it) }

    @JvmOverloads
    @JvmName("intSetting")
    protected fun int(
        name: String,
        description: String = "",
        default: Int,
        min: Int,
        max: Int,
    ) = IntSetting(name, description, default, min, max).also { settings.add(it) }

    @JvmOverloads
    @JvmName("floatSetting")
    protected fun float(
        name: String,
        description: String = "",
        default: Float,
        min: Float,
        max: Float,
    ) = FloatSetting(name, description, default, min, max).also { settings.add(it) }

    /** A span from [lowest] to [highest] set with two handles, starting at [defaultMin] to [defaultMax]. */
    protected fun range(
        name: String,
        description: String = "",
        defaultMin: Int,
        defaultMax: Int,
        lowest: Int,
        highest: Int,
    ) = RangeSetting(name, description, defaultMin, defaultMax, lowest, highest).also { settings.add(it) }

    @JvmOverloads
    protected fun color(
        name: String,
        description: String = "",
        default: ModColor = ModColor(),
        sync: ColorSource = ColorSource.CUSTOM,
    ) = ColorSetting(name, description, default, sync).also { settings.add(it) }

    @JvmOverloads
    protected fun text(
        name: String,
        description: String = "",
        default: String = "",
        maxLength: Int = 128,
        /** Sealed when saved and hidden on screen, as for a webhook address or a token. */
        secret: Boolean = false,
    ) = StringSetting(name, description, default, maxLength, secret).also { settings.add(it) }

    @JvmOverloads
    @JvmName("enumSetting")
    protected fun enum(
        name: String,
        values: List<String>,
        default: Int = 0,
        description: String = "",
    ) = EnumSetting(name, description, values.toTypedArray(), default).also { settings.add(it) }

    /** A Page selector: declare it before the settings, then place each with `.on(page, section)`. */
    protected fun pages(vararg sections: String) = enum("Page", sections.toList(), 0, "Which group of settings to show")

    @JvmOverloads
    protected fun entities(
        name: String,
        description: String = "",
        default: Set<String> = emptySet(),
    ) = EntityListSetting(name, description, default).also { settings.add(it) }

    /** A block picker, saved as registry ids. */
    @JvmOverloads
    protected fun blocks(
        name: String,
        description: String = "",
        default: Set<String> = emptySet(),
    ) = EntityListSetting(name, description, default, ListKind.BLOCKS).also { settings.add(it) }

    /** An item picker, saved as registry ids. */
    @JvmOverloads
    protected fun items(
        name: String,
        description: String = "",
        default: Set<String> = emptySet(),
    ) = EntityListSetting(name, description, default, ListKind.ITEMS).also { settings.add(it) }

    /**
     * The shared "switch off when..." settings: an Auto Disable switch and one toggle per [DisableTrigger]. [defaults]
     * start on; [visible] gates them all.
     */
    @JvmOverloads
    protected fun disableTriggers(
        enabledByDefault: Boolean = false,
        defaults: Set<DisableTrigger> = setOf(DisableTrigger.LEAVE, DisableTrigger.DEATH),
        visible: () -> Boolean = { true },
    ): DisableTriggers {
        val master =
            bool("Auto Disable", "Switch off by itself when one of the conditions below happens", enabledByDefault).visibleWhen(visible)
        val triggers =
            DisableTrigger.entries.associateWith { trigger ->
                bool(trigger.label, trigger.description, trigger in defaults).visibleWhen { visible() && master.value }
            }
        return DisableTriggers(master, triggers)
    }

    /** A key the module reads while it runs, as opposed to [bind], which toggles it. */
    @JvmOverloads
    protected fun keybind(
        name: String,
        description: String = "",
        default: Int = Keys.UNKNOWN,
    ) = KeybindSetting(name, if (description.isEmpty()) "Right-click clears it" else "$description; right-click clears it", default)
        .also { settings.add(it) }

    override fun toString() = name
}
