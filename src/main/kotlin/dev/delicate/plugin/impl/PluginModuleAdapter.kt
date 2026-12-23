package dev.delicate.plugin.impl

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.plugin.PluginContextImpl
import dev.delicate.plugin.api.ModuleCategory
import dev.delicate.plugin.api.PluginModule
import dev.delicate.plugin.guard.Budget

/** A [PluginModule] as the ClickGUI, binds and config see it. */
class PluginModuleAdapter(
    val api: PluginModule,
    val ctx: PluginContextImpl,
) : Module(api.name, describe(api.description, ctx.id), category(api.category)) {
    init {
        // Saved as `<plugin id>:<module>` like every plugin module.
        pluginOwner = ctx.id
        settings.addAll(api.hostSettings)
    }

    override val info: String? get() = api.info

    override fun onEnable() {
        ctx.call(Budget.TICK) { api.onEnable() }
    }

    override fun onDisable() {
        ctx.call(Budget.TICK) { api.onDisable() }
    }

    private companion object {
        fun category(c: ModuleCategory): Category = Category.entries.first { it.name == c.name }

        fun describe(
            description: String,
            id: String,
        ) = if (description.isBlank()) "From the $id plugin" else "${Names.clean(description)} (from the $id plugin)"
    }
}
