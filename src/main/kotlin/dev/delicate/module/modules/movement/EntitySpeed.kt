package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.player.MoveInput
import dev.delicate.util.rotation.RotationManager
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.phys.Vec3

/** Speeds up whatever you are steering. */
class EntitySpeed :
    Module(
        name = "EntitySpeed",
        description = "Speed up, max-jump and fly horses, pigs, striders, camels and boats you control (not Grim)",
        category = Category.MOVEMENT,
    ) {
    private val speed = float("Speed", "Mount speed in blocks per tick. A fast horse is about 0.55", 0.8f, 0.1f, 3f)
    private val boats = bool("Boats", "Also boats and rafts", true)
    private val onlyOnGround = bool("Only On Ground", "Leave the mount alone while it is in the air", false)
    private val maxJump = bool("Max Jump", "Every horse jump goes at full charge, however briefly you hold jump", false)
    private val fly = bool("Fly", "Hold jump to climb; let go to sink at Fall Speed", false)
    private val verticalSpeed = float("Vertical Speed", "Blocks per tick Fly climbs at", 0.5f, 0.05f, 2f).visibleWhen { fly.value }
    private val fallSpeed = float("Fall Speed", "Blocks per tick Fly sinks at with jump let go. 0 hovers", 0.05f, 0f, 1f).visibleWhen { fly.value }

    /** Ticks the mount has been held up, for the vanilla floating kick. */
    private var floatTicks = 0

    override fun onEnable() {
        // The mount moves at the start of the next tick, from the motion it has now.
        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            val mount = player.vehicle ?: return@onEvent
            if (mount.controllingPassenger !== player) return@onEvent
            if (mount is AbstractBoat && !boats.value) return@onEvent
            if (mount !is LivingEntity && mount !is AbstractBoat) return@onEvent
            if (fly.value) flyMount(mount, event.jump)
            if (onlyOnGround.value && !mount.onGround()) return@onEvent

            // A boat turns on the side keys rather than strafing, and goes where its bow points.
            val boat = mount is AbstractBoat
            val sideways = if (boat) 0f else event.sideways
            val yaw = if (boat) mount.yRot else RotationManager.cameraYaw(player)
            val (dirX, dirZ) = MoveInput.direction(event.forward, sideways, yaw) ?: return@onEvent
            MoveInput.setHorizontal(mount, dirX, dirZ, speed.value.toDouble())
        }
    }

    /** Max Jump: the charge a riding jump goes out with. */
    fun ridingJumpScale(): Float? = if (enabled && maxJump.value) 1f else null

    /** Fly: climb on jump, sink at Fall Speed otherwise, and dip now and then: vanilla kicks a mount held up for 80 ticks. */
    private fun flyMount(
        mount: Entity,
        climbing: Boolean,
    ) {
        if (mount.onGround()) {
            floatTicks = 0
            return
        }
        floatTicks++
        val vertical =
            when {
                floatTicks % ANTI_KICK_PERIOD == 0 -> -ANTI_KICK_DIP
                climbing -> verticalSpeed.value.toDouble()
                else -> -fallSpeed.value.toDouble()
            }
        val motion = mount.deltaMovement
        mount.deltaMovement = Vec3(motion.x, vertical, motion.z)
    }

    private companion object {
        const val ANTI_KICK_PERIOD = 40
        const val ANTI_KICK_DIP = 0.04
    }
}
