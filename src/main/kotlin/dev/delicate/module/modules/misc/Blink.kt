package dev.delicate.module.modules.misc

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.input.Keys
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ServerboundPongPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.phys.AABB

/**
 * Withholds outgoing movement packets so the server keeps the player at their last acknowledged
 * position while the client walks on locally.
 */
class Blink :
    Module(
        name = "Blink",
        description = "Freezes your position server-side, then releases the held movement at once (Grim flags the release)",
        category = Category.MISC,
        key = Keys.UNKNOWN,
    ) {
    val maxHeld = int("Max Held", "Release automatically once this many packets are queued", 100, 5, 400)
    val autoRelease = bool("Auto Release", "Release automatically after a time limit", true)
    val holdTicks = int("Hold Ticks", "Ticks to hold before auto-releasing. Grim (TimerLimit) flags a release more than about 20 ticks behind", 18, 5, 400)

    val holdActions =
        bool(
            "Hold Actions",
            "Also hold clicks, attacks, swings, digs and slot changes, so they reach the server in order with the movement",
            false,
        )
    val holdPongs =
        bool(
            "Hold Pongs",
            "Also hold transaction replies, so the server sees you lagging rather than standing still. " +
                "Without it Grim reads the release as a timer burst. Grim kicks a player whose replies stop for too long",
            true,
        )
    val releaseOnSetback = bool("Release On Setback", "Send everything at once when the server teleports you", true)

    val releaseRate = int("Release Rate", "Packets per tick when releasing (0 = all at once)", 0, 0, 20)
    val disableOnRelease = bool("Disable On Release", "Turn the module off once the queue is empty", true)

    val showGhost = bool("Show Ghost", "Draw a box where the server still thinks you are", true)
    val ghostColor = color("Ghost Color", default = ModColor(r = 120, g = 180, b = 255, a = 90))
    val showCounter = bool("Show Counter", "Draw the held packet count on screen", true)

    private val held = ArrayDeque<Packet<*>>()

    /** Guards the send hook while the queue is being flushed back out. */
    private var releasing = false

    private var heldTicks = 0

    private var ghostX = 0.0
    private var ghostY = 0.0
    private var ghostZ = 0.0
    private var ghostValid = false

    override fun onEnable() {
        held.clear()
        heldTicks = 0
        releasing = false
        ghostValid = false

        mc.player?.let {
            ghostX = it.x
            ghostY = it.y
            ghostZ = it.z
            ghostValid = true
        }

        onEvent<PacketSendEvent> { event ->
            if (releasing) return@onEvent
            if (!holds(event.packet)) return@onEvent

            event.cancelled = true
            held.addLast(event.packet)

            if (held.size >= maxHeld.value) release()
        }

        onEvent<PacketReceiveEvent> { event ->
            if (releaseOnSetback.value && event.packet is ClientboundPlayerPositionPacket) mc.execute { flushAll(dropMoves = true) }
        }

        onEvent<TickEvent> {
            heldTicks++

            if (autoRelease.value && heldTicks >= holdTicks.value) release()
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            if (!showGhost.value || !ghostValid || held.isEmpty()) return@onEvent

            val color = ghostColor.value

            event.ctx.draw {
                box(
                    AABB(
                        ghostX - 0.3,
                        ghostY,
                        ghostZ - 0.3,
                        ghostX + 0.3,
                        ghostY + 1.8,
                        ghostZ + 0.3,
                    ),
                    color,
                    color,
                )
            }
        }

        onEvent<RenderHudEvent> { event ->
            if (!showCounter.value || held.isEmpty()) return@onEvent

            val player = mc.player ?: return@onEvent
            val distance =
                if (ghostValid) player.distanceToSqr(ghostX, ghostY, ghostZ).let { Math.sqrt(it) } else 0.0

            event.context.drawFontShadow(
                mc.font,
                "Blink  §f${held.size}§7 packets §8· §f${distance.toInt()}m§7 behind",
                4,
                100,
                0xFFFFFFFF.toInt(),
            )
        }
    }

    /** Flushes the queue back through the normal send path. */
    fun release() {
        if (held.isEmpty()) {
            if (disableOnRelease.value && enabled) disable()
            return
        }

        val network = mc.player?.connection
        if (network == null) {
            held.clear()
            return
        }

        val rate = releaseRate.value
        val count = if (rate <= 0) held.size else minOf(rate, held.size)

        releasing = true
        try {
            repeat(count) {
                val packet = held.removeFirstOrNull() ?: return@repeat
                network.send(packet)
            }
        } finally {
            releasing = false
        }

        heldTicks = 0

        if (held.isEmpty()) {
            ghostValid = false
            if (disableOnRelease.value && enabled) disable()
        }
    }

    private fun holds(packet: Packet<*>): Boolean = when (packet) {
        // The answer to a server teleport has to go out, or the server waits on it.
        is ServerboundMovePlayerPacket -> !PacketLedger.isTeleportAnswer(packet)

        // Grim simulates each tick from its own input and tick end, so letting these out ahead of held moves would
        // replay the moves under the wrong keys.
        is ServerboundClientTickEndPacket, is ServerboundPlayerInputPacket, is ServerboundPlayerCommandPacket,
        -> held.any { it is ServerboundMovePlayerPacket }

        is ServerboundUseItemOnPacket, is ServerboundUseItemPacket, is ServerboundAttackPacket, is ServerboundInteractPacket,
        is ServerboundPunchPacket, is ServerboundSetCarriedItemPacket, is ServerboundPlayerActionPacket,
        -> holdActions.value

        is ServerboundPongPacket -> holdPongs.value

        else -> false
    }

    /** Sends every held packet in order, ignoring the release rate; after a setback the held positions are stale and dropped. */
    private fun flushAll(dropMoves: Boolean = false) {
        if (held.isNotEmpty()) {
            val network = mc.player?.connection

            releasing = true
            try {
                while (held.isNotEmpty()) {
                    val packet = held.removeFirst()
                    if (dropMoves && packet is ServerboundMovePlayerPacket) continue
                    network?.send(packet)
                }
            } finally {
                releasing = false
            }
        }

        held.clear()
        heldTicks = 0
        ghostValid = false
    }

    // Releasing on disable is the point: toggle on to hold, toggle off to jolt.
    override fun onDisable() = flushAll()

    /** A world change invalidates every held position. */
    override fun onReset(reason: ResetReason) {
        if (held.isNotEmpty()) {
            CommandManager.chat("§7Blink discarded §f${held.size}§7 held packets")
        }

        held.clear()
        heldTicks = 0
        releasing = false
        ghostValid = false
    }
}
