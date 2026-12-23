package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Three ways of staying in the air, because no single one survives every server. */
class Flight :
    Module(
        name = "Flight",
        description = "Free movement through the air",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    val mode = enum("Mode", listOf("Vanilla", "Motion", "Glide"), 1, "How the lift is produced")

    val speed = float("Speed", "Horizontal blocks per tick", 0.5f, 0.05f, 3f)
    val verticalSpeed = float("Vertical", "Vertical blocks per tick", 0.5f, 0.05f, 3f)

    val glideFall = float("Glide Fall", "Constant descent per tick in Glide mode", 0.04f, 0.005f, 0.2f)

    val antiKick = bool("Anti Kick", "Drop briefly on an interval to reset the server's airborne counter", true)
    val antiKickDelay = int("Kick Delay", "Ticks between anti-kick dips", 20, 4, 80)
    val antiKickDrop = float("Kick Drop", "How far a dip falls", 0.05f, 0.01f, 0.4f)

    val cancelFall = bool("Cancel Fall", "Keep fall distance at zero while flying", true)
    val groundDisable = bool("Ground Disable", "Turn off once you touch the ground again", false)

    /** Remembered so disabling does not leave creative flight switched on. */
    private var savedAllowFlying = false
    private var savedFlying = false
    private var savedFlySpeed = 0.05f
    private var abilitiesTouched = false

    /** Whether the saved abilities are real; enabling without a player defers the snapshot. */
    private var abilitiesSaved = false

    private var ticks = 0

    override fun onEnable() {
        abilitiesSaved = false
        mc.player?.let { snapshotAbilities(it) }

        abilitiesTouched = false
        ticks = 0

        onEvent<MovementInputEvent> {
            val player = mc.player ?: return@onEvent

            if (!abilitiesSaved) snapshotAbilities(player)

            if (groundDisable.value && ticks > 0 && player.onGround()) {
                disable()
                return@onEvent
            }

            ticks++

            if (cancelFall.value) player.fallDistance = 0.0

            when (mode.value) {
                0 -> vanilla(player)
                1 -> motion(player, descent = null)
                else -> motion(player, descent = glideFall.value.toDouble())
            }
        }
    }

    override fun onDisable() {
        val player = mc.player

        if (player != null && abilitiesTouched && abilitiesSaved) {
            player.abilities.mayfly = savedAllowFlying
            player.abilities.flying = savedFlying
            player.abilities.setFlyingSpeed(savedFlySpeed)
        }

        abilitiesTouched = false
        abilitiesSaved = false
        ticks = 0
    }

    private fun snapshotAbilities(player: LocalPlayer) {
        savedAllowFlying = player.abilities.mayfly
        savedFlying = player.abilities.flying
        savedFlySpeed = player.abilities.getFlyingSpeed()
        abilitiesSaved = true
    }

    private fun vanilla(player: LocalPlayer) {
        abilitiesTouched = true

        player.abilities.mayfly = true
        player.abilities.flying = true
        // Vanilla's default flySpeed of 0.05 corresponds to one block per tick.
        player.abilities.setFlyingSpeed(speed.value * 0.05f)

        if (!antiKick.value) return
        if (ticks % antiKickDelay.value != 0) return

        val velocity = player.deltaMovement
        player.deltaMovement = Vec3(velocity.x, -antiKickDrop.value.toDouble(), velocity.z)
    }

    /** [descent] is Glide's constant downward drift; `null` means hold altitude and lean on [antiKick] instead. */
    private fun motion(
        player: LocalPlayer,
        descent: Double?,
    ) {
        val up = mc.options.keyJump.isDown
        val down = mc.options.keyShift.isDown

        var y =
            when {
                up -> verticalSpeed.value.toDouble()
                down -> -verticalSpeed.value.toDouble()
                descent != null -> -descent
                else -> 0.0
            }

        if (descent == null && antiKick.value && !up && !down && ticks % antiKickDelay.value == 0) {
            y = -antiKickDrop.value.toDouble()
        }

        val horizontal = horizontalVelocity(player, speed.value.toDouble())
        player.deltaMovement = Vec3(horizontal.x, y, horizontal.z)
    }

    /** Rebuilds vanilla's `movementInputToVelocity` from the raw key state, in the camera's frame. */
    private fun horizontalVelocity(
        player: LocalPlayer,
        magnitude: Double,
    ): Vec3 {
        val input = player.input.keyPresses

        var forward = 0.0
        if (input.forward()) forward += 1.0
        if (input.backward()) forward -= 1.0

        var sideways = 0.0
        if (input.left()) sideways += 1.0
        if (input.right()) sideways -= 1.0

        if (forward == 0.0 && sideways == 0.0) return Vec3.ZERO

        val length = sqrt(forward * forward + sideways * sideways)
        forward = forward / length * magnitude
        sideways = sideways / length * magnitude

        val yaw = Math.toRadians(RotationManager.cameraYaw(player).toDouble())
        val sinYaw = sin(yaw)
        val cosYaw = cos(yaw)

        return Vec3(
            sideways * cosYaw - forward * sinYaw,
            0.0,
            forward * cosYaw + sideways * sinYaw,
        )
    }
}
