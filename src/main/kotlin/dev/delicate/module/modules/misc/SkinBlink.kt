package dev.delicate.module.modules.misc

import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.client.Options
import net.minecraft.world.entity.player.PlayerModelPart
import kotlin.random.Random

/** Flickers the outer layers of your skin for everyone who can see you. */
class SkinBlink :
    Module(
        name = "SkinBlink",
        description = "Flickers your skin layers on and off",
        category = Category.MISC,
    ) {
    private val mode = enum("Mode", listOf("All", "Random", "Wave"), 0, "All blinks every layer together; Random picks layers at random; Wave runs through them in turn")
    private val delay = int("Delay", "Ticks between changes. The server sees every change, so keep it above a few", 10, 2, 40)
    private val cape = bool("Cape", "Include the cape", false)

    /** The layers you had on, read on the first tick: a config can turn this on at launch, before the game has options. */
    private var saved: Set<PlayerModelPart>? = null
    private var ticks = 0
    private var step = 0

    override fun onEnable() {
        saved = null
        ticks = 0
        step = 0

        onEvent<TickEvent> { event ->
            if (event.mc.player == null) return@onEvent
            if (saved == null) saved = PlayerModelPart.entries.filter { event.mc.options.isModelPartEnabled(it) }.toSet()
            if (++ticks < delay.value) return@onEvent
            ticks = 0
            step++

            val parts = PlayerModelPart.entries.filter { it != PlayerModelPart.CAPE || cape.value }
            for ((i, part) in parts.withIndex()) {
                val on =
                    when (mode.value) {
                        0 -> step % 2 == 0
                        1 -> Random.nextBoolean()
                        else -> i == step % parts.size
                    }
                event.mc.options.setModelPart(part, on)
            }
            event.mc.options.broadcastOptions()
        }
    }

    override fun onDisable() {
        val layers = saved ?: return
        saved = null
        val options: Options = mc.options
        for (part in PlayerModelPart.entries) options.setModelPart(part, part in layers)
        if (mc.player != null) options.broadcastOptions()
    }
}
