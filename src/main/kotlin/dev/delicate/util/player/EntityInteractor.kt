package dev.delicate.util.player

import dev.delicate.DelicateMod
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3

/** Looks at an entity, and interacts with it once the look has arrived. */
class EntityInteractor(
    private val owner: Any,
    private val timeoutTicks: Int = 20,
) {
    var target: Entity? = null
        private set

    private var ticks = 0

    fun begin(entity: Entity) {
        target = entity
        ticks = 0
        aim(entity)
    }

    /** Keeps aiming at the current target and calls [act] once settled. */
    fun tick(
        player: LocalPlayer,
        rangeSq: Double,
        stillWanted: (Entity) -> Boolean,
        act: (Entity) -> Unit,
    ): Boolean {
        val entity = target ?: return false
        if (!entity.isAlive || player.distanceToSqr(entity) > rangeSq || !stillWanted(entity) || ++ticks > timeoutTicks) {
            cancel()
            return false
        }
        aim(entity)
        if (!RotationManager.isSettled(owner)) return true
        act(entity)
        cancel()
        return true
    }

    fun cancel() {
        target = null
        ticks = 0
        RotationManager.withdraw(owner)
    }

    private fun aim(entity: Entity) {
        val player = DelicateMod.mc.player ?: return
        val point = Vec3(entity.x, entity.y + entity.bbHeight * 0.5, entity.z)
        val (yaw, pitch) = RotationUtil.rotationsTo(player.eyePosition, point)
        RotationManager.submit(owner, yaw, pitch)
    }
}
