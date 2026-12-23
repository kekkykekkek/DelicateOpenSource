package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.player.MoveInput
import dev.delicate.util.rotation.RotationManager
import net.minecraft.world.phys.Vec3
import kotlin.math.max

/** Jumps further. */
class LongJump :
    Module(
        name = "LongJump",
        description = "Jump much further (not Grim)",
        category = Category.MOVEMENT,
    ) {
    private val mode =
        enum(
            "Mode",
            listOf(MODE_BOOST, MODE_BURST, MODE_GLIDE),
            0,
            "Boost sets one take-off speed; Burst starts faster and bleeds speed each tick; Glide also slows the fall",
        )
    private val boost = float("Boost", "Speed in blocks per tick at take-off. A sprint jump is about 0.33", 0.8f, 0.35f, 2f)
    private val decay =
        float("Decay", "Share of the burst kept each tick in the air", 0.92f, 0.5f, 1f).visibleWhen { mode.current == MODE_BURST }
    private val fallSpeed =
        float("Fall Speed", "Fastest you sink while gliding, in blocks per tick", 0.1f, 0f, 0.5f).visibleWhen { mode.current == MODE_GLIDE }
    private val autoJump = bool("Auto Jump", "Jump for you while you hold a movement key", false)
    private val autoDisable = bool("Auto Disable", "Switch off after one boosted jump lands", true)
    private val setbackDisable = bool("Setback Disable", "Switch off when the server pulls you back", true)

    /** A jump was pressed on the ground; boost once airborne. */
    private var armed = false

    /** The boost went out and the jump is still in the air. */
    private var flying = false

    /** Horizontal speed Burst is holding this tick. */
    private var burst = 0.0

    private var enabledAt = 0L

    override fun onEnable() {
        armed = false
        flying = false
        enabledAt = System.currentTimeMillis()

        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            if (setbackDisable.value && NetworkModel.lastCorrectionMs > enabledAt) {
                disable()
                return@onEvent
            }
            if (player.isFallFlying || player.isPassenger() || player.isInWater || player.isInLava || player.onClimbable()) {
                armed = false
                flying = false
                return@onEvent
            }

            if (flying && player.onGround()) {
                flying = false
                if (autoDisable.value) {
                    disable()
                    return@onEvent
                }
            }

            if (player.onGround()) {
                if (autoJump.value && event.hasInput) event.jump = true
                armed = event.jump && event.hasInput
                return@onEvent
            }

            val (dirX, dirZ) = MoveInput.direction(event.forward, event.sideways, RotationManager.cameraYaw(player)) ?: return@onEvent
            if (armed) {
                armed = false
                burst = max(boost.value.toDouble(), MoveInput.horizontalSpeed(player))
                MoveInput.setHorizontal(player, dirX, dirZ, burst)
                flying = true
                return@onEvent
            }
            if (!flying) return@onEvent
            when (mode.current) {
                MODE_BURST -> {
                    burst *= decay.value
                    if (burst > MoveInput.horizontalSpeed(player)) MoveInput.setHorizontal(player, dirX, dirZ, burst)
                }

                MODE_GLIDE -> {
                    MoveInput.setHorizontal(player, dirX, dirZ, max(boost.value.toDouble() * GLIDE_KEEP, MoveInput.horizontalSpeed(player)))
                    val velocity = player.deltaMovement
                    if (velocity.y < -fallSpeed.value) player.deltaMovement = Vec3(velocity.x, -fallSpeed.value.toDouble(), velocity.z)
                }
            }
        }
    }

    private companion object {
        const val MODE_BOOST = "Boost"
        const val MODE_BURST = "Burst"
        const val MODE_GLIDE = "Glide"

        /** Glide keeps most of the take-off speed instead of air drag's 9% a tick. */
        const val GLIDE_KEEP = 0.85
    }
}
