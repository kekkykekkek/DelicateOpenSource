package dev.delicate.util

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.mixin.accessor.MoveEntityPacketAccessor
import dev.delicate.mixin.accessor.RotateHeadPacketAccessor
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundAnimatePacket
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket
import net.minecraft.network.protocol.game.ClientboundSetTimePacket
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket
import net.minecraft.network.protocol.game.VecDelta

object ServerStats : Resettable {
    private const val TICKS_PER_UPDATE = 20f
    private const val SAMPLES = 5

    private const val MIN_INTERVAL_MS = 50L
    private const val MAX_INTERVAL_MS = 10_000L

    private val samples = FloatArray(SAMPLES)
    private var sampleIndex = 0
    private var sampleCount = 0

    @Volatile
    private var lastUpdateMs = 0L

    @Volatile
    var tps: Float = TICKS_PER_UPDATE
        private set

    val hasData: Boolean get() = sampleCount > 0

    val secondsSinceLastTick: Float
        get() {
            val last = lastUpdateMs
            if (last == 0L) return 0f
            return (System.currentTimeMillis() - last) / 1000f
        }

    /** The entities around you, for an area that freezes while the server clock keeps ticking (region-threaded servers). */
    private val region = RegionWatch()

    /** Seconds the entities around you have been silent, when they stopped all at once the way a frozen area stops them; 0 otherwise. */
    val secondsSinceRegionUpdate: Float
        get() = region.silenceMs(System.currentTimeMillis()) / 1000f

    fun init() {
        // First, so it hears every packet the server sent, before any module drops one.
        EventBus.on<PacketReceiveEvent>(EventBus.Priority.HIGHEST) { event ->
            val packet = event.packet
            if (packet is ClientboundSetTimePacket) onTimeUpdate()
            onEntityPacket(packet)
        }
    }

    private fun onTimeUpdate() {
        val now = System.currentTimeMillis()
        val previous = lastUpdateMs
        lastUpdateMs = now
        if (previous == 0L) return

        val elapsed = now - previous
        if (elapsed < MIN_INTERVAL_MS || elapsed > MAX_INTERVAL_MS) return

        samples[sampleIndex] = (TICKS_PER_UPDATE / (elapsed / 1000f)).coerceIn(0f, TICKS_PER_UPDATE)
        sampleIndex = (sampleIndex + 1) % SAMPLES
        if (sampleCount < SAMPLES) sampleCount++

        var sum = 0f
        for (i in 0 until sampleCount) sum += samples[i]
        tps = sum / sampleCount
    }

    /**
     * Network thread. Moving entities feed the region watch, others heard from show the area is alive, and anything
     * that changes the scene restarts it.
     */
    private fun onEntityPacket(packet: Packet<*>) {
        if (packet is ClientboundRemoveEntitiesPacket || packet is ClientboundForgetLevelChunkPacket || packet is ClientboundPlayerPositionPacket) {
            region.interrupt()
            return
        }
        val now = System.currentTimeMillis()
        if (heardWithoutMoving(packet)) {
            region.heartbeat(now)
            return
        }

        @Suppress("CAST_NEVER_SUCCEEDS")
        val id =
            when (packet) {
                is ClientboundMoveEntityPacket -> (packet as MoveEntityPacketAccessor).getEntityId()
                is ClientboundRotateHeadPacket -> (packet as RotateHeadPacketAccessor).getEntityId()
                is ClientboundTeleportEntityPacket -> packet.id()
                is ClientboundSetEntityMotionPacket -> packet.id()
                else -> return
            }
        region.update(id, now)
    }

    /** An entity's own news that is no movement; a move of nothing is the server's periodic re-send of one standing still. */
    private fun heardWithoutMoving(packet: Packet<*>): Boolean = when (packet) {
        is ClientboundMoveEntityPacket -> !moves(packet)
        is ClientboundEntityPositionSyncPacket, is ClientboundSetEntityDataPacket, is ClientboundEntityEventPacket -> true
        is ClientboundAnimatePacket -> true
        else -> false
    }

    private fun moves(packet: ClientboundMoveEntityPacket): Boolean {
        if (!packet.hasPosition()) return packet.hasRotation()
        // One move, or several in a row; a move of nothing is all zeroes either way.
        return when (val delta = packet.positionDelta) {
            is VecDelta.Linear -> moves(delta.xa(), delta.ya(), delta.za())
            is VecDelta.Stepped -> delta.steps().any { moves(it.xa(), it.ya(), it.za()) }
        }
    }

    private fun moves(
        xa: Short,
        ya: Short,
        za: Short,
    ): Boolean = xa != NONE || ya != NONE || za != NONE

    private const val NONE: Short = 0

    override fun onReset(reason: ResetReason) {
        lastUpdateMs = 0L
        sampleIndex = 0
        sampleCount = 0
        tps = TICKS_PER_UPDATE
        samples.fill(0f)
        region.interrupt()
    }
}
