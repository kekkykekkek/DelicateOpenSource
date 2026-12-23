package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import net.minecraft.world.phys.Vec3

/** Climbs ladders and vines faster. */
class FastClimb :
    Module(
        name = "FastClimb",
        description = "Climb ladders, vines and scaffolding faster (not Grim)",
        category = Category.MOVEMENT,
    ) {
    private val mode =
        enum(
            "Mode",
            listOf(MODE_MOTION, MODE_TIMER),
            0,
            "Motion sets the climbing speed; Timer runs the game clock faster while you climb. Neither passes Grim: " +
                "its timer bank covers only a few ticks",
        )
    private val speed = float("Speed", "Climbing speed in blocks per tick. Vanilla is 0.2", 0.4f, 0.21f, 1f).visibleWhen { mode.current == MODE_MOTION }
    private val timerSpeed = float("Timer Speed", "Game clock multiplier while climbing", 1.5f, 1.05f, 3f).visibleWhen { mode.current == MODE_TIMER }

    private var climbing = false

    override fun onEnable() {
        climbing = false
        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            climbing = false
            if (!player.onClimbable() || player.isPassenger() || player.isFallFlying || event.sneak) return@onEvent
            val up = (player.horizontalCollision && event.hasInput) || event.jump
            climbing = up
            if (!up || mode.current != MODE_MOTION) return@onEvent
            val velocity = player.deltaMovement
            player.deltaMovement = Vec3(velocity.x, speed.value.toDouble(), velocity.z)
        }
    }

    override fun onDisable() {
        climbing = false
    }

    /** Timer mode's clock for this frame, or null when it is not climbing. */
    fun clock(): Float? {
        if (!enabled || !climbing || mode.current != MODE_TIMER) return null
        return timerSpeed.value
    }

    private companion object {
        const val MODE_MOTION = "Motion"
        const val MODE_TIMER = "Timer"
    }
}
