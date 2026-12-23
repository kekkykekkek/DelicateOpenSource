package dev.delicate.plugin.impl

import dev.delicate.plugin.api.BlockUpdatePacket
import dev.delicate.plugin.api.ExplosionPacket
import dev.delicate.plugin.api.HealthPacket
import dev.delicate.plugin.api.IncomingPacket
import dev.delicate.plugin.api.MovePacket
import dev.delicate.plugin.api.PushPacket
import dev.delicate.plugin.api.TeleportPacket
import dev.delicate.plugin.api.VelocityPacket
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundAddEntityMotionPacket
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundExplodePacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket

/** The curated packets plugins see, as fresh views. */
object PacketViews {
    fun incoming(packet: Packet<*>): IncomingPacket? = when (packet) {
        is ClientboundSetEntityMotionPacket -> {
            val m = packet.movement()
            VelocityPacket(packet.id(), m.x, m.y, m.z)
        }

        // 26.4 sends the blast's push on its own, as the PushPacket below.
        is ClientboundExplodePacket -> {
            val c = packet.center()
            ExplosionPacket(c.x, c.y, c.z, packet.radius(), Double.NaN, Double.NaN, Double.NaN)
        }

        is ClientboundAddEntityMotionPacket -> {
            val push = packet.impulse()
            PushPacket(packet.id(), push.x, push.y, push.z)
        }

        is ClientboundSetHealthPacket -> HealthPacket(packet.health, packet.food, packet.saturation)

        is ClientboundBlockUpdatePacket -> {
            val pos = packet.pos
            BlockUpdatePacket(pos.x, pos.y, pos.z, BuiltInRegistries.BLOCK.getKey(packet.blockState.block).toString())
        }

        is ClientboundPlayerPositionPacket -> {
            val change = packet.change()
            val p = change.position()
            TeleportPacket(packet.id(), p.x, p.y, p.z, change.yRot(), change.xRot(), packet.relatives().isNotEmpty())
        }

        else -> null
    }

    fun move(packet: ServerboundMovePlayerPacket): MovePacket = MovePacket(
        packet.getX(0.0),
        packet.getY(0.0),
        packet.getZ(0.0),
        packet.getYRot(0f),
        packet.getXRot(0f),
        packet.isOnGround,
        packet.hasPosition(),
        packet.hasRotation(),
    )

    /** - Same kind as [original]: only the parts it carries change */
    fun rebuild(
        original: ServerboundMovePlayerPacket,
        v: DoubleArray,
        onGround: Boolean,
    ): ServerboundMovePlayerPacket {
        val hc = original.horizontalCollision()
        val yaw = v[3].toFloat()
        val pitch = v[4].toFloat()
        return when {
            original.hasPosition() && original.hasRotation() -> ServerboundMovePlayerPacket.PosRot(v[0], v[1], v[2], yaw, pitch, onGround, hc)
            original.hasPosition() -> ServerboundMovePlayerPacket.Pos(v[0], v[1], v[2], onGround, hc)
            original.hasRotation() -> ServerboundMovePlayerPacket.Rot(yaw, pitch, onGround, hc)
            else -> ServerboundMovePlayerPacket.StatusOnly(onGround, hc)
        }
    }
}
