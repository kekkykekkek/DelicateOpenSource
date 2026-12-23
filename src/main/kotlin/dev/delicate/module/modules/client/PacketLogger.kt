package dev.delicate.module.modules.client

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket
import net.minecraft.network.protocol.game.ClientboundPlayerAbilitiesPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue

class PacketLogger :
    Module(
        name = "PacketLogger",
        description = "Logs packets to delicate-packets.log for offline analysis",
        category = Category.CLIENT,
        key = Keys.UNKNOWN,
    ) {
    val logC2S = bool("Log C2S", "Log packets you send", true)
    val logS2C = bool("Log S2C", "Log packets the server sends", true)
    val movementOnly = bool("Movement Only", "Only log packets relevant to movement checks", true)
    val maxLines = int("Max Lines", "Stop logging after this many lines (thousands)", 200, 1, 2000)

    private val queue = ConcurrentLinkedQueue<String>()

    private var writer: BufferedWriter? = null
    private var written = 0
    private var ticks = 0L
    private var startedAt = 0L

    override fun onEnable() {
        written = 0
        ticks = 0L
        startedAt = System.currentTimeMillis()
        queue.clear()

        val stamp =
            java.time.LocalDateTime
                .now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))

        val file = File(mc.gameDirectory, "delicate-packets-$stamp.log")
        writer =
            runCatching {
                file.bufferedWriter(Charsets.UTF_8).also {
                    it.write("# Delicate packet log — started ${java.time.Instant.now()}\n")
                    it.write("# ms tick dir packet detail\n")
                }
            }.onFailure {
                mc.player?.displayClientMessage(Component.literal("PacketLogger: could not open ${file.path}"), false)
            }.getOrNull()

        if (writer == null) {
            disable()
            return
        }

        mc.player?.displayClientMessage(Component.literal("PacketLogger: writing to ${file.path}"), false)

        onEvent<PacketSendEvent> { event ->
            if (!logC2S.value) return@onEvent
            enqueue("C2S", event.packet)
        }

        onEvent<PacketReceiveEvent> { event ->
            if (!logS2C.value) return@onEvent
            enqueue("S2C", event.packet)
        }

        onEvent<TickEvent> {
            ticks++
            drain()

            if (ticks % HEARTBEAT_TICKS == 0L) {
                mc.player?.displayClientMessage(Component.literal("PacketLogger: $written lines"), true)
            }
        }
    }

    private fun enqueue(
        direction: String,
        packet: Packet<*>,
    ) {
        if (movementOnly.value && !isMovementRelated(packet)) return
        if (written + queue.size >= maxLines.value * 1000) return

        val elapsed = System.currentTimeMillis() - startedAt
        queue.add("$elapsed $ticks $direction ${packet.javaClass.simpleName} ${detail(packet)}")
    }

    private fun isMovementRelated(packet: Packet<*>): Boolean = when (packet) {
        is ServerboundMovePlayerPacket,
        is ServerboundMoveVehiclePacket,
        is ServerboundPlayerCommandPacket,
        is ClientboundPlayerPositionPacket,
        is ClientboundSetEntityMotionPacket,
        is ClientboundPlayerAbilitiesPacket,
        is ClientboundDisconnectPacket,
        -> true

        else -> false
    }

    private fun detail(packet: Packet<*>): String = when (packet) {
        is ServerboundMovePlayerPacket ->
            if (packet.hasPosition()) {
                "x=${fmt(packet.getX(0.0))} y=${fmt(packet.getY(0.0))} z=${fmt(packet.getZ(0.0))} " +
                    "ground=${packet.isOnGround()} coll=${packet.horizontalCollision()} look=${packet.hasRotation()}"
            } else {
                "lookOnly ground=${packet.isOnGround()}"
            }

        is ClientboundPlayerPositionPacket -> {
            val p = packet.change().position()
            val v = packet.change().deltaMovement()
            "id=${packet.id()} to=${fmt(p.x)},${fmt(p.y)},${fmt(p.z)} " +
                "vel=${fmt(v.x)},${fmt(v.y)},${fmt(v.z)} relatives=${packet.relatives().size}"
        }

        is ClientboundSetEntityMotionPacket ->
            packet.movement.let { "entity=${packet.id} vel=${fmt(it.x)},${fmt(it.y)},${fmt(it.z)}" }

        is ServerboundPlayerCommandPacket -> "mode=${packet.action}"

        is ClientboundDisconnectPacket -> "reason=${packet.reason().string}"

        else -> ""
    }

    private fun fmt(value: Double) = "%.3f".format(value)

    private fun drain() {
        val out = writer ?: return

        var line = queue.poll()
        if (line == null) return

        runCatching {
            while (line != null) {
                out.write(line)
                out.write("\n")
                written++
                line = queue.poll()
            }
            out.flush()
        }.onFailure { close() }
    }

    private fun close() {
        drainQuietly()
        runCatching { writer?.close() }
        writer = null
        queue.clear()
    }

    private fun drainQuietly() {
        val out = writer ?: return
        runCatching {
            var line = queue.poll()
            while (line != null) {
                out.write(line)
                out.write("\n")
                line = queue.poll()
            }
            out.flush()
        }
    }

    override fun onDisable() {
        close()
        mc.player?.displayClientMessage(Component.literal("PacketLogger: wrote $written lines"), false)
    }

    override fun onReset(reason: ResetReason) = close()

    private companion object {
        /** Roughly every five seconds, so a dead capture is obvious while it runs. */
        const val HEARTBEAT_TICKS = 100L
    }
}
