package dev.delicate.plugin.api

import dev.delicate.plugin.impl.ScopedHandle

/** A packet from the server, before it takes effect; valid only inside its callback. */
@RequiresPermission("packets.read")
sealed class IncomingPacket : ScopedHandle() {
    internal var cancelled = false

    /** Drop it, as if it never arrived. */
    @RequiresPermission("packets.modify")
    fun cancel() {
        ensureOpen()
        cancelled = true
    }
}

class VelocityPacket internal constructor(
    val entityId: Int,
    val x: Double,
    val y: Double,
    val z: Double,
) : IncomingPacket()

class ExplosionPacket internal constructor(
    val x: Double,
    val y: Double,
    val z: Double,
    val radius: Float,
    /** NaN when the explosion does not push you, and always on 26.4, which sends the push as a [PushPacket]. */
    val knockbackX: Double,
    val knockbackY: Double,
    val knockbackZ: Double,
) : IncomingPacket()

/** A push added to an entity's motion, such as an explosion's knockback, which 26.4 sends apart from the blast. */
class PushPacket internal constructor(
    val entityId: Int,
    val x: Double,
    val y: Double,
    val z: Double,
) : IncomingPacket()

class HealthPacket internal constructor(
    val health: Float,
    val food: Int,
    val saturation: Float,
) : IncomingPacket()

class BlockUpdatePacket internal constructor(
    val x: Int,
    val y: Int,
    val z: Int,
    val block: String,
) : IncomingPacket()

/** The server moving you, also known as a setback. */
class TeleportPacket internal constructor(
    val teleportId: Int,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float,
    val pitch: Float,
    /** Some values are offsets from where you are. */
    val relative: Boolean,
) : IncomingPacket()

/** Your movement packet, before it is sent; valid only inside its callback. */
@RequiresPermission("packets.read")
class MovePacket internal constructor(
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float,
    val pitch: Float,
    val onGround: Boolean,
    val hasPosition: Boolean,
    val hasRotation: Boolean,
) : ScopedHandle() {
    internal var cancelled = false
    internal var replacement: DoubleArray? = null
    internal var replacementOnGround = onGround

    @RequiresPermission("packets.modify")
    fun cancel() {
        ensureOpen()
        cancelled = true
    }

    /** Send these values instead; only the parts this packet carries are used. */
    @RequiresPermission("packets.modify")
    fun replace(
        x: Double,
        y: Double,
        z: Double,
        yaw: Float,
        pitch: Float,
        onGround: Boolean,
    ) {
        ensureOpen()
        require(x.isFinite() && y.isFinite() && z.isFinite() && yaw.isFinite() && pitch.isFinite()) { "values must be finite" }
        replacement = doubleArrayOf(x, y, z, yaw.toDouble(), pitch.coerceIn(-90f, 90f).toDouble())
        replacementOnGround = onGround
    }
}

@RequiresPermission("packets.modify")
interface PluginPackets {
    /** Sends a movement packet; at most 20 a second. */
    fun sendMove(
        x: Double,
        y: Double,
        z: Double,
        yaw: Float,
        pitch: Float,
        onGround: Boolean,
    )
}
