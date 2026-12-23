package dev.delicate.util.player

import dev.delicate.event.EventBus
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.util.combat.NetworkModel
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.item.Items

/** The ways you leave a spot without walking: a pearl you throw, a chorus fruit you finish, and a server setback. */
object Teleports {
    private val mc
        get() = Minecraft.getInstance()

    /** When you last threw a pearl to travel; one thrown at your feet to phase does not count. */
    @Volatile
    var lastPearlMs = 0L
        private set

    /** When you last finished eating a chorus fruit. */
    var lastChorusMs = 0L
        private set

    private var eatingChorus = false
    private var chorusLeft = Int.MAX_VALUE

    fun init() {
        EventBus.on<PacketSendEvent> { event ->
            val packet = event.packet as? ServerboundUseItemPacket ?: return@on
            val player = mc.player ?: return@on
            if (!player.getItemInHand(packet.hand).`is`(Items.ENDER_PEARL)) return@on
            if (packet.xRot >= PHASE_PITCH) return@on
            lastPearlMs = System.currentTimeMillis()
        }

        EventBus.on<ClientTickEvent> { event -> trackChorus(event.mc.player) }
    }

    /** When the server last set you back, or 0 when every recent move had a pearl or a chorus behind it. */
    fun lastLagbackMs(): Long {
        val at = NetworkModel.lastCorrectionMs
        if (at - lastPearlMs in 0..PEARL_FLIGHT_MS) return 0L
        if (at - lastChorusMs in 0..CHORUS_TELEPORT_MS) return 0L
        return at
    }

    /** The server finishes the bite and sends the stop; a fruit still being chewed when you stop was not eaten. */
    private fun trackChorus(player: LocalPlayer?) {
        if (player == null) {
            eatingChorus = false
            return
        }
        if (player.isUsingItem && player.useItem.`is`(Items.CHORUS_FRUIT)) {
            eatingChorus = true
            chorusLeft = player.useItemRemainingTicks
            return
        }
        if (eatingChorus && chorusLeft <= FINISH_SLACK_TICKS) lastChorusMs = System.currentTimeMillis()
        eatingChorus = false
    }

    /** A pearl thrown this steeply lands at your feet: PearlPhase, not travel. */
    private const val PHASE_PITCH = 70f

    /** Longest a pearl you threw is expected to fly before the server moves you to it. */
    private const val PEARL_FLIGHT_MS = 4000L

    /** From finishing a chorus fruit to the server's teleport. */
    private const val CHORUS_TELEPORT_MS = 1500L

    private const val FINISH_SLACK_TICKS = 2
}
