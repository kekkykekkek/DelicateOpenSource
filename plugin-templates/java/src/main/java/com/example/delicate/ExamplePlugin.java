package com.example.delicate;

import dev.delicate.event.events.ConnectionJoinEvent;
import dev.delicate.plugin.DelicatePlugin;

/**
 * The plugin's main class, named by "main" in delicate.plugin.json. Delicate creates it with its public no-argument
 * constructor and calls onLoad; everything registered here comes off again on unload.
 */
public final class ExamplePlugin extends DelicatePlugin {
    private ExampleModule module;

    @Override
    public void onLoad() {
        module = new ExampleModule();
        register(module);
        register(new ExampleCommand(module));

        // For as long as the plugin is loaded. A listener only needed while a module is on belongs in the module.
        on(ConnectionJoinEvent.class, event -> {
            int joins = getData().has("joins") ? getData().get("joins").getAsInt() + 1 : 1;
            getData().addProperty("joins", joins);
            markDirty();
            if (module.greet.getValue()) chat("§7Server number §f" + joins + " §7with this config. Hello.");
        });
        getLogger().info("Example plugin loaded");
    }

    @Override
    public void onUnload() {
        getLogger().info("Example plugin unloaded");
    }
}
