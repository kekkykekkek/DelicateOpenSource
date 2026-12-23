package com.example.delicate

import dev.delicate.event.events.ConnectionJoinEvent
import dev.delicate.plugin.DelicatePlugin

/**
 * The plugin's main class, named by "main" in `delicate.plugin.json`. A Kotlin `object` is loaded through its INSTANCE;
 * a class with a no-argument constructor works too. Everything registered here comes off again on unload.
 */
object ExamplePlugin : DelicatePlugin() {
    lateinit var module: ExampleModule
        private set

    override fun onLoad() {
        module = ExampleModule()
        register(module)
        register(ExampleCommand())
        register(ExampleHud(module))

        // For as long as the plugin is loaded. A listener only needed while a module is on belongs in the module.
        on<ConnectionJoinEvent> {
            val joins = (data.get("joins")?.asInt ?: 0) + 1
            data.addProperty("joins", joins)
            markDirty()
            if (module.greet.value) chat("§7Server number §f$joins §7with this config. Hello.")
        }
        logger.info("Example plugin loaded")
    }

    override fun onUnload() {
        logger.info("Example plugin unloaded")
    }
}
