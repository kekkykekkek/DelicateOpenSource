package dev.delicate.plugin.api

import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.StringSetting
import dev.delicate.plugin.PluginContextImpl
import dev.delicate.plugin.impl.Names
import dev.delicate.plugin.impl.PluginModuleAdapter
import dev.delicate.plugin.impl.argbToModColor
import dev.delicate.module.setting.ColorSetting as HostColorSetting
import dev.delicate.module.setting.FloatSetting as HostFloatSetting
import dev.delicate.module.setting.IntSetting as HostIntSetting

/** A module of a plugin; create settings and parts in the constructor, then register it. */
@PluginExtensible
@RequiresPermission("modules")
abstract class PluginModule(
    ctx: PluginContext,
    val name: String,
    val description: String,
    val category: ModuleCategory,
) {
    internal val owner = ctx as PluginContextImpl
    internal val hostSettings = ArrayList<Setting<*>>()
    internal val hudParts = ArrayList<PluginHudPart>()
    internal val hudListeners = ArrayList<(HudDraw) -> Unit>()
    internal val worldListeners = ArrayList<(WorldDraw) -> Unit>()
    internal var adapter: PluginModuleAdapter? = null

    init {
        Names.check("module name", name)
        Names.checkText("description", description, 200)
    }

    /** Grey text after the name in the module list. */
    var info: String? = null
        set(v) {
            field = v?.let { Names.clean(it).take(32) }
        }

    val enabled: Boolean get() = adapter?.enabled == true

    fun toggle() {
        adapter?.toggle()
    }

    open fun onEnable() {}

    open fun onDisable() {}

    /** Every client tick while on. */
    open fun onTick() {}

    /** While on, every frame, over the HUD. */
    @RequiresPermission("render.hud")
    protected fun onRenderHud(listener: (HudDraw) -> Unit) {
        beforeRegister()
        require(hudListeners.size < MAX_LISTENERS) { "at most $MAX_LISTENERS HUD listeners" }
        hudListeners += listener
    }

    /** While on, every frame, in the world. */
    @RequiresPermission("render.world")
    protected fun onRenderWorld(listener: (WorldDraw) -> Unit) {
        beforeRegister()
        require(worldListeners.size < MAX_LISTENERS) { "at most $MAX_LISTENERS world listeners" }
        worldListeners += listener
    }

    protected fun bool(
        name: String,
        default: Boolean,
    ): BoolSetting = bool(name, "", default)

    protected fun bool(
        name: String,
        description: String,
        default: Boolean,
    ): BoolSetting = BoolSetting(add(BooleanSetting(name, description, default)))

    protected fun int(
        name: String,
        default: Int,
        min: Int,
        max: Int,
    ): IntSetting = int(name, "", default, min, max)

    protected fun int(
        name: String,
        description: String,
        default: Int,
        min: Int,
        max: Int,
    ): IntSetting {
        require(min < max) { "min must be below max" }
        return IntSetting(add(HostIntSetting(name, description, default.coerceIn(min, max), min, max)))
    }

    protected fun float(
        name: String,
        default: Float,
        min: Float,
        max: Float,
    ): FloatSetting = float(name, "", default, min, max)

    protected fun float(
        name: String,
        description: String,
        default: Float,
        min: Float,
        max: Float,
    ): FloatSetting {
        require(min < max && !min.isNaN() && !max.isNaN()) { "min must be below max" }
        return FloatSetting(add(HostFloatSetting(name, description, default.coerceIn(min, max), min, max)))
    }

    protected fun choice(
        name: String,
        options: List<String>,
        default: String,
    ): ChoiceSetting = choice(name, "", options, default)

    protected fun choice(
        name: String,
        description: String,
        options: List<String>,
        default: String,
    ): ChoiceSetting {
        require(options.size in 1..32 && default in options) { "1-32 options, including the default" }
        val copy = options.map { Names.clean(it).take(24) }
        return ChoiceSetting(add(EnumSetting(name, description, copy.toTypedArray(), copy.indexOf(Names.clean(default).take(24)).coerceAtLeast(0))))
    }

    protected fun color(
        name: String,
        default: Int,
    ): ColorSetting = color(name, "", default)

    protected fun color(
        name: String,
        description: String,
        default: Int,
    ): ColorSetting = ColorSetting(add(HostColorSetting(name, description, argbToModColor(default))))

    protected fun text(
        name: String,
        default: String,
    ): TextSetting = text(name, "", default)

    protected fun text(
        name: String,
        description: String,
        default: String,
    ): TextSetting = TextSetting(add(StringSetting(name, description, Names.clean(default), 128)))

    // - The host iterates these lists every frame
    internal fun beforeRegister() = check(adapter == null) { "set the module up before registering it" }

    private fun <S : Setting<*>> add(setting: S): S {
        beforeRegister()
        Names.check("setting name", setting.name)
        Names.checkText("description", setting.description, 200)
        require(hostSettings.size < MAX_SETTINGS) { "at most $MAX_SETTINGS settings" }
        require(hostSettings.none { it.name.equals(setting.name, ignoreCase = true) }) { "setting \"${setting.name}\" exists" }
        hostSettings += setting
        return setting
    }

    // - Host collections never run plugin code through these
    final override fun equals(other: Any?): Boolean = this === other

    final override fun hashCode(): Int = System.identityHashCode(this)

    final override fun toString(): String = "PluginModule($name)"

    private companion object {
        const val MAX_SETTINGS = 64
        const val MAX_LISTENERS = 16
    }
}

/** A HUD element of a module, placed in the HUD editor. */
@PluginExtensible
@RequiresPermission("render.hud")
abstract class PluginHudPart(
    module: PluginModule,
    val id: String,
    val name: String,
) {
    internal val hostModule = module
    internal val toggle: BooleanSetting

    /** Size of the part; set it in [render]. */
    var width: Int = 60
        set(v) {
            field = v.coerceIn(1, 1000)
        }
    var height: Int = 10
        set(v) {
            field = v.coerceIn(1, 1000)
        }

    init {
        require(Regex("[a-z0-9-]{1,24}").matches(id)) { "part id must be 1-24 of a-z, 0-9, -" }
        Names.check("part name", name)
        module.beforeRegister()
        require(module.hostSettings.none { it.name.equals(name, ignoreCase = true) }) { "setting \"$name\" exists" }
        require(module.hudParts.none { it.id == id }) { "part \"$id\" exists" }
        require(module.hudParts.size < 8) { "at most 8 parts per module" }
        toggle = BooleanSetting(name, "Show the ${name.lowercase()} element", true)
        module.hudParts += this
        module.hostSettings += toggle
    }

    /** Draw at 0,0 to [width] x [height]. */
    abstract fun render(draw: HudDraw)

    final override fun equals(other: Any?): Boolean = this === other

    final override fun hashCode(): Int = System.identityHashCode(this)

    final override fun toString(): String = "PluginHudPart($id)"
}
