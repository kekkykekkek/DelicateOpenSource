package dev.delicate.plugin.impl

import dev.delicate.module.ModuleManager
import dev.delicate.plugin.PluginContextImpl
import dev.delicate.plugin.api.PluginModule
import dev.delicate.plugin.api.PluginModules

class ModulesImpl(
    private val ctx: PluginContextImpl,
) : PluginModules {
    private var count = 0

    override fun register(module: PluginModule) {
        require(module.owner === ctx) { "module belongs to another plugin" }
        check(module.adapter == null) { "module \"${module.name}\" is already registered" }
        check(count < MAX_MODULES) { "at most $MAX_MODULES modules" }
        ModuleManager.getByName(module.name)?.let { taken ->
            val by = taken.pluginOwner?.let { "the $it plugin" } ?: "Delicate"
            error("$by already has a module named \"${module.name}\"; rename yours")
        }
        val adapter = PluginModuleAdapter(module, ctx)
        module.adapter = adapter
        count++
        PluginRuntime.register(adapter)
        ctx.handle.onClose {
            PluginRuntime.unregister(adapter)
            module.adapter = null
        }
    }

    private companion object {
        const val MAX_MODULES = 32
    }
}
