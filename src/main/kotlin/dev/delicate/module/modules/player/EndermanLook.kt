package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import dev.delicate.util.rotation.viewVector
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.monster.EnderMan
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.Vec3
import kotlin.math.acos
import kotlin.math.sqrt

/** Keeps the look the server holds off endermen's eyes, or puts it on them to call them over. */
class EndermanLook :
    Module(
        name = "EndermanLook",
        description = "Stops you angering endermen by looking at them, or looks at them on purpose to draw them in",
        category = Category.PLAYER,
    ) {
    private val mode = enum("Mode", listOf("Avoid", "Stare"), 0, "Avoid tips your head off their eyes; Stare looks into the nearest one's")
    private val range = float("Range", "Endermen further than this are ignored", 64f, 4f, 64f)

    override fun onEnable() {
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            // A carved pumpkin on the head keeps every stare from counting.
            if (!LivingEntity.PLAYER_NOT_WEARING_DISGUISE_ITEM.test(player)) {
                RotationManager.withdraw(this)
                return@onEvent
            }

            val rangeSq = range.value.toDouble() * range.value
            val endermen = level.entitiesForRendering().filterIsInstance<EnderMan>().filter { it.isAlive && player.distanceToSqr(it) <= rangeSq }
            if (endermen.isEmpty()) {
                RotationManager.withdraw(this)
                return@onEvent
            }

            if (mode.value == MODE_STARE) {
                val target = endermen.filter { !it.isCreepy && sees(player, it) }.minByOrNull { player.distanceToSqr(it) }
                if (target == null) {
                    RotationManager.withdraw(this)
                    return@onEvent
                }
                val (yaw, pitch) = RotationUtil.rotationsTo(player.eyePosition, Vec3(target.x, target.eyeY, target.z))
                RotationManager.submit(this, yaw, pitch, PRIORITY)
                return@onEvent
            }

            val yaw = RotationManager.cameraYaw(player)
            var pitch = RotationManager.cameraPitch(player)
            // Tip the head down past the widest stare cone in reach, then up if the floor is in the way.
            var tries = 0
            while (endermen.any { staredBy(player, it, yaw, pitch) } && tries++ < MAX_TRIES) {
                val needed = endermen.maxOf { stareAngle(player, it) } + MARGIN
                pitch = if (pitch + needed <= 90f) pitch + needed else pitch - needed
            }
            if (pitch == RotationManager.cameraPitch(player)) {
                RotationManager.withdraw(this)
            } else {
                // An eased tip spends its first ticks still inside the cone, so it snaps.
                RotationManager.submit(this, yaw, pitch.coerceIn(-90f, 90f), PRIORITY, RotationManager.INSTANT_SPEED)
            }
        }
    }

    /** `EnderMan.isBeingStaredBy` with the look [yaw]/[pitch]: inside the cone around its eyes, with a clear line. */
    private fun staredBy(
        player: LocalPlayer,
        enderman: EnderMan,
        yaw: Float,
        pitch: Float,
    ): Boolean {
        val view = viewVector(pitch, yaw).normalize()
        val toEyes = Vec3(enderman.x - player.x, enderman.eyeY - player.eyeY, enderman.z - player.z)
        val distance = toEyes.length()
        if (distance < 1.0e-6) return true
        return view.dot(toEyes.normalize()) > 1.0 - STARE_CONE / distance && sees(player, enderman)
    }

    /** Degrees from the eyes the stare cone reaches at this distance. */
    private fun stareAngle(
        player: LocalPlayer,
        enderman: EnderMan,
    ): Float {
        val dx = enderman.x - player.x
        val dy = enderman.eyeY - player.eyeY
        val dz = enderman.z - player.z
        val distance = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(STARE_CONE)
        return Math.toDegrees(acos((1.0 - STARE_CONE / distance).coerceIn(-1.0, 1.0))).toFloat()
    }

    private fun sees(
        player: LocalPlayer,
        entity: Entity,
    ): Boolean = player.hasLineOfSight(entity, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity.eyeY)

    private companion object {
        const val MODE_STARE = 1
        const val STARE_CONE = 0.025
        const val MARGIN = 2f
        const val MAX_TRIES = 4
        const val PRIORITY = 1
    }
}
