package dev.delicate.plugin.impl

import dev.delicate.DelicateMod
import dev.delicate.plugin.api.PluginPackets
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket

class PacketsImpl : PluginPackets {
    private val sent = ArrayDeque<Long>()

    override fun sendMove(
        x: Double,
        y: Double,
        z: Double,
        yaw: Float,
        pitch: Float,
        onGround: Boolean,
    ) {
        require(x.isFinite() && y.isFinite() && z.isFinite() && yaw.isFinite() && pitch.isFinite()) { "values must be finite" }
        val now = System.nanoTime()
        while (sent.isNotEmpty() && now - sent.first() > 1_000_000_000L) sent.removeFirst()
        check(sent.size < MAX_PER_SECOND) { "at most $MAX_PER_SECOND packets a second" }
        val connection = DelicateMod.mc.connection ?: return
        sent.addLast(now)
        val packet = ServerboundMovePlayerPacket.PosRot(x, y, z, yaw, pitch.coerceIn(-90f, 90f), onGround, false)
        PluginRuntime.sentByPlugins.add(packet)
        connection.send(packet)
    }

    private companion object {
        const val MAX_PER_SECOND = 20
    }
}
