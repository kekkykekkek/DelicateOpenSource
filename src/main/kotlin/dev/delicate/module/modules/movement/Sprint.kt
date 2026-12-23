package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreMovementEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.player.MoveInput
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import kotlin.math.atan2

class Sprint :
    Module(
        name = "Sprint",
        description = "Automatically sprints",
        category = Category.MOVEMENT,
    ) {
    val allDirections = bool("All Directions", "Sprint sideways and backwards too", false)
    private val omniMode =
        enum(
            "Omni Mode",
            listOf(OMNI_SPOOF, OMNI_FORCE),
            0,
            "Spoof turns the server's view to where you walk so the sprint is forward (Grim-safe, needs Rotations MoveFix); " +
                "Force sprints anyway (not Grim: it simulates the sprint loss)",
        ).visibleWhen { allDirections.value }
    val keepSprint = bool("Keep Sprint", "Keep your sprint and speed after a sprinting hit (not Grim against players)", false)
    private val liquids = bool("Liquids", "Also sprint in water and lava, which starts swimming", true)
    private val pauseUsing = bool("Pause Using", "Stop sprinting while using an item", true)
    val hungerCheck = bool("Hunger Check", "Stops sprinting when hunger is low", true)

    private var forceOmni = false

    override fun onEnable() {
        onEvent<MovementInputEvent> { event ->
            forceOmni = false

            val player = mc.player ?: return@onEvent
            // Read in the camera frame, before the move fix remaps the keys; applies from the next tick.
            val yaw = spoofYaw(player, event)
            if (yaw == null) {
                RotationManager.withdraw(this)
            } else {
                RotationManager.submit(this, yaw, RotationManager.cameraPitch(player), OMNI_PRIORITY, RotationManager.INSTANT_SPEED)
            }
            if (!event.hasInput) return@onEvent
            if (!canSprint(player)) return@onEvent

            event.sprint = true

            forceOmni = allDirections.value && omniMode.current == OMNI_FORCE && event.forward <= 0f
        }

        onEvent<PreMovementEvent> {
            if (!forceOmni) return@onEvent

            val player = mc.player ?: return@onEvent
            if (!canSprint(player)) return@onEvent

            player.isSprinting = true
        }
    }

    /** The yaw that makes the held keys a forward walk, or null when no turn is needed. */
    private fun spoofYaw(
        player: LocalPlayer,
        event: MovementInputEvent,
    ): Float? {
        if (!allDirections.value || omniMode.current != OMNI_SPOOF) return null
        if (RotationManager.moveFix == RotationManager.MoveFix.OFF || !canSprint(player)) return null
        if (event.forward > 0f || !event.hasInput) return null
        val camera = RotationManager.cameraYaw(player)
        val (dx, dz) = MoveInput.direction(event.forward, event.sideways, camera) ?: return null
        val travel = Math.toDegrees(atan2(-dx, dz)).toFloat()
        return camera + Mth.wrapDegrees(travel - camera)
    }

    private fun canSprint(player: LocalPlayer): Boolean {
        if (hungerCheck.value && player.foodData.foodLevel <= 6) return false
        if (pauseUsing.value && player.isUsingItem) return false
        if (!liquids.value && (player.isInWater || player.isInLava)) return false
        if (player.horizontalCollision) return false
        return true
    }

    /** Keep Sprint's answer to the slow and sprint loss a sprinting hit causes. */
    fun keepsSprint(): Boolean = enabled && keepSprint.value

    override fun onDisable() {
        forceOmni = false
        RotationManager.withdraw(this)
    }

    private companion object {
        const val OMNI_SPOOF = "Spoof"
        const val OMNI_FORCE = "Force"

        /** Below every combat rotation, so an aura always wins the head. */
        const val OMNI_PRIORITY = -50
    }
}
