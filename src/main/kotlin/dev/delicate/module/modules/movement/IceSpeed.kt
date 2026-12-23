package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.player.MoveInput
import dev.delicate.util.rotation.RotationManager
import net.minecraft.core.BlockPos
import net.minecraft.tags.BlockTags

/** Runs on ice at a speed you choose, with none of the slide. */
class IceSpeed :
    Module(
        name = "IceSpeed",
        description = "Fast, grippy movement on ice (not Grim)",
        category = Category.MOVEMENT,
    ) {
    private val speed = float("Speed", "Speed on ice in blocks per tick. Sprinting on ice tops out near 0.3", 0.5f, 0.1f, 2f)
    private val grip = bool("Grip", "Stop dead when you let go of the keys instead of sliding on", true)
    private val jumping = bool("Jumping", "Keep the speed through jumps that take off from ice", true)

    /** Took off from ice this jump; kept until landing. */
    private var offIce = false

    override fun onEnable() {
        offIce = false
        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            if (player.isPassenger() || player.isFallFlying || player.isInWater || player.isInLava) return@onEvent

            val onIce = player.onGround() && isIce(player.onPos)
            if (player.onGround()) offIce = onIce && event.jump
            if (!onIce && !(jumping.value && offIce)) return@onEvent

            val direction = MoveInput.direction(event.forward, event.sideways, RotationManager.cameraYaw(player))
            if (direction == null) {
                if (grip.value && onIce) MoveInput.setHorizontal(player, 0.0, 0.0, 0.0)
                return@onEvent
            }
            MoveInput.setHorizontal(player, direction.first, direction.second, speed.value.toDouble())
        }
    }

    /** The ice tag holds ice, packed, blue and frosted ice. */
    private fun isIce(pos: BlockPos): Boolean = mc.level?.getBlockState(pos)?.`is`(BlockTags.ICE) == true
}
