package com.example.delicate

import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen

/** Sits in its category's panel, takes a bind, and saves its settings under `example-kotlin:Example`. */
class ExampleModule :
    Module(
        name = "Example",
        description = "Prints where you are, every so often",
        category = Category.MISC,
    ) {
    val greet = bool("Greet", "Say hello when you join a server", true)
    private val announce = bool("Announce", "Print your position to chat", true)
    private val interval = int("Interval", "Seconds between prints", 5, 1, 60).visibleWhen { announce.value }

    var ticks: Int = 0
        private set

    override fun onEnable() {
        ticks = 0
        // onEvent subscriptions come off when the module is disabled, and when the plugin unloads.
        onEvent<TickEvent> {
            ticks++
            if (!announce.value || ticks % (interval.value * 20) != 0) return@onEvent
            val player = mc.player ?: return@onEvent
            ExamplePlugin.chat("§7You are at §f${player.blockX}, ${player.blockY}, ${player.blockZ}")
        }
    }
}
