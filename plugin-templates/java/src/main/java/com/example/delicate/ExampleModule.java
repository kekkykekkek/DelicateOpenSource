package com.example.delicate;

import dev.delicate.command.CommandManager;
import dev.delicate.event.events.TickEvent;
import dev.delicate.module.Category;
import dev.delicate.module.Module;
import dev.delicate.module.setting.BooleanSetting;
import dev.delicate.module.setting.IntSetting;
import net.minecraft.client.player.LocalPlayer;

/**
 * Sits in its category's panel, takes a bind, and saves its settings under "example-java:Example (Java)".
 * The setting helpers int, float and enum are Java keywords, so from Java they are intSetting, floatSetting and
 * enumSetting.
 */
public final class ExampleModule extends Module {
    final BooleanSetting greet = bool("Greet", "Say hello when you join a server", true);
    private final BooleanSetting announce = bool("Announce", "Print your position to chat", true);
    private final IntSetting interval = intSetting("Interval", "Seconds between prints", 5, 1, 60);

    int ticks;

    public ExampleModule() {
        super("Example (Java)", "Prints where you are, every so often", Category.MISC);
        interval.setVisibility(announce::getValue);
    }

    @Override
    public void onEnable() {
        ticks = 0;
        // Subscriptions made here come off when the module is disabled, and when the plugin unloads.
        onEvent(TickEvent.class, event -> {
            ticks++;
            if (!announce.getValue() || ticks % (interval.getValue() * 20) != 0) return;
            LocalPlayer player = getMc().player;
            if (player == null) return;
            CommandManager.chat("§7You are at §f" + player.getBlockX() + ", " + player.getBlockY() + ", " + player.getBlockZ());
        });
    }
}
