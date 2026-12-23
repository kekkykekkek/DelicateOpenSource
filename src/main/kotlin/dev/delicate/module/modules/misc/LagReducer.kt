package dev.delicate.module.modules.misc

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ServerStats
import dev.delicate.util.input.Keys
import net.minecraft.network.protocol.game.ClientboundAnimatePacket
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import java.util.concurrent.atomic.AtomicInteger

class LagReducer :
    Module(
        name = "LagReducer",
        description = "Drops cosmetic packets to survive laggy areas",
        category = Category.MISC,
        key = Keys.UNKNOWN,
    ) {
    val particles = bool("Particles", "Drop particle effects", true)
    val levelEvents = bool("Level Events", "Drop block break effects, door sounds and the like", true)
    val sounds = bool("Sounds", "Drop sound effects. Costs combat cues", false)
    val animations = bool("Animations", "Drop swing and hurt animations. Costs combat cues", false)

    val onlyWhenLagging = bool("Only When Lagging", "Filter only while the server is behind", true)
    val tpsThreshold = float("TPS Threshold", "Server tick rate below which filtering starts", 15f, 1f, 20f)

    val report = bool("Report", "Say how much was dropped, once a minute", false)

    // Counted on the netty thread, read and reset on the main thread.
    private val dropped = AtomicInteger(0)
    private var lastReport = 0L

    // Written once a tick on the main thread, read per packet on netty.
    @Volatile
    private var filtering = false

    override fun onEnable() {
        dropped.set(0)
        lastReport = System.currentTimeMillis()
        filtering = !onlyWhenLagging.value

        onEvent<TickEvent> {
            filtering =
                if (!onlyWhenLagging.value) {
                    true
                } else {
                    ServerStats.hasData && ServerStats.tps < tpsThreshold.value
                }

            if (!report.value || dropped.get() == 0) return@onEvent

            val now = System.currentTimeMillis()
            if (now - lastReport < REPORT_INTERVAL_MS) return@onEvent

            lastReport = now
            val count = dropped.getAndSet(0)
            mc.player?.displayClientMessage(
                net.minecraft.network.chat.Component
                    .literal("[LagReducer] dropped $count packets"),
                false,
            )
        }

        onEvent<PacketReceiveEvent> { event ->
            if (!filtering) return@onEvent

            val drop =
                when (event.packet) {
                    is ClientboundLevelParticlesPacket -> particles.value
                    is ClientboundLevelEventPacket -> levelEvents.value
                    is ClientboundSoundPacket -> sounds.value
                    is ClientboundAnimatePacket -> animations.value
                    else -> false
                }

            if (!drop) return@onEvent

            event.cancelled = true
            dropped.incrementAndGet()
        }
    }

    override fun onDisable() {
        dropped.set(0)
        filtering = false
    }

    override fun onReset(reason: ResetReason) {
        dropped.set(0)
    }

    private companion object {
        const val REPORT_INTERVAL_MS = 60_000L
    }
}
