package dev.delicate.module

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.DelicateMod
import dev.delicate.event.EventBus
import dev.delicate.module.modules.client.Notifications
import dev.delicate.module.modules.render.HudModule
import dev.delicate.module.setting.Binds
import dev.delicate.module.setting.KeybindSetting
import dev.delicate.util.ClassScanner
import net.minecraft.client.Minecraft

object ModuleManager {
    val modules = mutableListOf<Module>()

    private val byClass = HashMap<Class<*>, Module>()

    /** Modules a hold bind switched on, to switch off when the key or button goes up. */
    private val held = HashSet<Module>()

    /** Every key setting, module binds included, with its module; built once the modules and their settings exist. */
    private var keySettings: List<Pair<Module, KeybindSetting>>? = null

    /** Bumped whenever a module is added or removed, so GUI caches can notice. */
    var revision: Int = 0
        private set

    fun init() {
        modules.addAll(ClassScanner.scan("dev.delicate.module.modules", Module::class.java).sortedBy { it.name })
        modules.forEach { byClass[it.javaClass] = it }
        modules.forEach { it.onRegister() }

        get<HudModule>()?.enable()
        // On by default; a saved config still decides.
        get<Notifications>()?.enable()
    }

    /** A key went down or up, straight from the keyboard callback, so a tap shorter than a tick still counts. */
    fun onKey(
        client: Minecraft,
        code: Int,
        action: Int,
        mods: Int,
    ) = onInput(client, code, false, action, mods)

    /** A mouse button went down or up. */
    fun onMouse(
        client: Minecraft,
        button: Int,
        action: Int,
        mods: Int,
    ) = onInput(client, button, true, action, mods)

    private fun onInput(
        client: Minecraft,
        code: Int,
        mouse: Boolean,
        action: Int,
        mods: Int,
    ) {
        if (action == InputConstants.RELEASE) {
            held.removeIf { module ->
                val released = Binds.matches(module.key, code, mouse)
                if (released && module.enabled) module.disable()
                released
            }
            for ((_, setting) in keySettings()) if (Binds.matches(setting.value, code, mouse)) setting.released()
            return
        }
        if (action != InputConstants.PRESS || client.gui.screen() != null) return

        // Key settings a module reads while it runs, such as an activate key, see the press here, as binds do.
        for ((_, setting) in keySettings()) if (Binds.matches(setting.value, code, mouse)) setting.pressed()

        // A combo bound to exactly the modifiers held wins; otherwise a plain bind fires whatever is held.
        val combo = Binds.comboMods(mods)
        val exact = combo != 0 && modules.any { Binds.matches(it.key, code, mouse) && Binds.mods(it.key) == combo }
        val wanted = if (exact) combo else 0
        for (module in modules) {
            val bind = module.key
            if (!Binds.matches(bind, code, mouse) || Binds.mods(bind) != wanted) continue
            if (Binds.isHold(bind)) {
                if (!module.enabled) module.enable()
                held.add(module)
            } else {
                module.toggle()
            }
        }
    }

    /** Once a tick: a hold bind whose release never arrived, as when the window lost focus, lets go here. */
    fun tickHeld(client: Minecraft) {
        if (held.isEmpty()) return
        held.removeIf { module ->
            val gone = !module.enabled || !Binds.isHold(module.key) || !Binds.isDown(module.key)
            if (gone && module.enabled) module.disable()
            gone
        }
    }

    /**
     * Adds a plugin's module, which then behaves like a built-in one: category panel, binds, commands and saved
     * settings.
     */
    @JvmStatic
    fun register(module: Module) {
        if (modules.contains(module)) return
        val index = modules.indexOfFirst { it.name.compareTo(module.name, ignoreCase = true) > 0 }
        if (index < 0) modules.add(module) else modules.add(index, module)
        byClass.putIfAbsent(module.javaClass, module)
        revision++
        keySettings = null
        runCatching { module.onRegister() }
            .onFailure { DelicateMod.logger.error("[ModuleManager] ${module.name} failed to register", it) }
    }

    /** Removes a module; disabling it first is the caller's job. */
    @JvmStatic
    fun unregister(module: Module) {
        if (!modules.remove(module)) return
        if (byClass[module.javaClass] === module) byClass.remove(module.javaClass)
        held.remove(module)
        EventBus.unsubscribeAll(module.persistent)
        revision++
        keySettings = null
    }

    /** The module called [name], ignoring case, or that had it before a rename; see [ModuleNames.find]. */
    @JvmStatic
    fun getByName(name: String) = ModuleNames.find(modules, name)

    /** What else fires on [bind]'s key besides [except]: a module by name for its bind, "Module Setting" for another key setting. */
    fun bindClashes(
        bind: Int,
        except: KeybindSetting? = null,
    ): List<String> {
        if (!Binds.isValid(bind) || modules.isEmpty()) return emptyList()
        return keySettings().filter { (_, s) -> s !== except && Binds.sameTrigger(s.value, bind) }.map { (m, s) -> if (s === m.bind) m.name else "${m.name} ${s.name}" }
    }

    private fun keySettings(): List<Pair<Module, KeybindSetting>> {
        if (modules.isEmpty()) return emptyList()
        return keySettings ?: modules.flatMap { m -> (m.settings + listOfNotNull(m.bind)).filterIsInstance<KeybindSetting>().map { m to it } }.also { keySettings = it }
    }

    @JvmStatic
    fun <T : Module> getModule(clazz: Class<T>): T? {
        @Suppress("UNCHECKED_CAST")
        byClass[clazz]?.let { return it as T }

        @Suppress("UNCHECKED_CAST")
        return modules.firstOrNull { clazz.isInstance(it) } as? T
    }

    inline fun <reified T : Module> get(): T? = getModule(T::class.java)
}
