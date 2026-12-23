package dev.delicate.util.player

import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.AABB
import kotlin.math.cos
import kotlin.math.sin

/** Where the ground ends, judged the way vanilla's own sneak edge-stop judges it. */
object Edges {
    /** True when moving by ([dx], [dz]) would leave nothing under the player within [drop] blocks. */
    fun wouldFall(
        player: LocalPlayer,
        dx: Double,
        dz: Double,
        drop: Double = player.maxUpStep().toDouble(),
    ): Boolean {
        val box = player.boundingBox
        val probe =
            AABB(
                box.minX + 1.0E-7 + dx,
                box.minY - drop - 1.0E-7,
                box.minZ + 1.0E-7 + dz,
                box.maxX - 1.0E-7 + dx,
                box.minY,
                box.maxZ - 1.0E-7 + dz,
            )
        return player.level().noCollision(player, probe)
    }

    /** Roughly where the player will be next tick. */
    fun nextStep(
        player: LocalPlayer,
        forward: Float,
        sideways: Float,
        lead: Double = 1.5,
    ): Pair<Double, Double> {
        val motion = player.deltaMovement
        val yaw = Math.toRadians(player.yRot.toDouble())
        val sin = sin(yaw)
        val cos = cos(yaw)
        // Same rotation vanilla uses to turn input into world motion.
        val ix = (sideways * cos - forward * sin) * INPUT_PUSH
        val iz = (forward * cos + sideways * sin) * INPUT_PUSH
        return Pair((motion.x + ix) * lead, (motion.z + iz) * lead)
    }

    /** About what one tick of walking input adds to horizontal speed. */
    private const val INPUT_PUSH = 0.1
}
