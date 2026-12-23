package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.input.Keys
import dev.delicate.util.player.MoveInput
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.animal.parrot.Parrot
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.vehicle.VehicleEntity
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.max

/** Horizontal speed. */
class Speed :
    Module(
        name = "Speed",
        description = "Move faster than vanilla, within Grim's allowance or outright",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    val mode =
        enum(
            "Mode",
            listOf(MODE_GRIM, MODE_STRAFE),
            0,
            "Grim spends the velocity allowance Grim gives you for each entity you overlap; NoCheatPlus has no such " +
                "allowance, so it stands down while the AntiCheat module's NoCheatPlus is on. " +
                "Strafe sets your speed directly and is set back by any movement-simulating anticheat",
        )

    val allowance =
        float(
            "Allowance",
            "Share of Grim's per-entity allowance to use. Grim tracks entities a little behind, so " +
                "leave some margin",
            0.85f,
            0.1f,
            1f,
        ).visibleWhen { mode.current == MODE_GRIM }

    val maxEntities =
        int("Max Entities", "Cap on overlapping entities counted, each worth 0.08 a tick", 3, 1, 8)
            .visibleWhen { mode.current == MODE_GRIM }

    val speed =
        float(
            "Speed",
            "Target horizontal speed in blocks per tick. Vanilla walk is ~0.13, sprint ~0.17",
            0.25f,
            0.05f,
            0.8f,
        ).visibleWhen { mode.current == MODE_STRAFE }

    val onlyOnGround =
        bool("Only On Ground", "Do not drive velocity while airborne", true)
            .visibleWhen { mode.current == MODE_STRAFE }

    val requireSprint = bool("Require Sprint", "Only apply while sprinting", false)
    val pauseOnUse = bool("Pause Use", "Stop while using an item", true)

    override fun onEnable() {
        // Edit velocity before travel(); input vectors are normalized so scaling them does nothing.
        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent

            if (!event.hasInput) return@onEvent
            if (requireSprint.value && !player.isSprinting) return@onEvent
            if (pauseOnUse.value && player.isUsingItem) return@onEvent
            if (player.isFallFlying || player.isPassenger() || player.onClimbable()) return@onEvent
            if (player.isInWater || player.isInLava) return@onEvent

            // Direction from the camera yaw, not the move-fixed physics yaw.
            val (dirX, dirZ) = MoveInput.direction(event.forward, event.sideways, RotationManager.cameraYaw(player))
                ?: return@onEvent

            when (mode.current) {
                MODE_GRIM -> collideBoost(player, dirX, dirZ)
                else -> strafe(player, dirX, dirZ)
            }
        }
    }

    private fun collideBoost(
        player: LocalPlayer,
        dirX: Double,
        dirZ: Double,
    ) {
        if (AntiCheatConfig.ncp) return
        val overlapping = countPushable(player).coerceAtMost(maxEntities.value)
        if (overlapping == 0) return

        // Per-axis allowance: full amount on the dominant axis, proportional on the other.
        val perAxis = ENTITY_ALLOWANCE * overlapping * allowance.value
        val dominant = max(abs(dirX), abs(dirZ))
        if (dominant < 1.0e-6) return

        val boostX = perAxis * dirX / dominant
        val boostZ = perAxis * dirZ / dominant

        val velocity = player.deltaMovement
        player.deltaMovement = Vec3(velocity.x + boostX, velocity.y, velocity.z + boostZ)
    }

    private fun strafe(
        player: LocalPlayer,
        dirX: Double,
        dirZ: Double,
    ) {
        if (onlyOnGround.value && !player.onGround()) return

        val target = speed.value.toDouble()
        val velocity = player.deltaMovement
        player.deltaMovement = Vec3(dirX * target, velocity.y, dirZ * target)
    }

    /** Entities Grim counts as colliding, using a smaller margin than Grim's 0.2 to stay under it. */
    private fun countPushable(player: LocalPlayer): Int {
        val level = mc.level ?: return 0
        val box = player.boundingBox.inflate(COUNT_MARGIN)

        var count = 0
        for (entity in level.getEntities(player, box)) {
            if (isPushableForGrim(entity, player)) count++
        }
        return count
    }

    private fun isPushableForGrim(
        entity: Entity,
        player: LocalPlayer,
    ): Boolean {
        if (!entity.isAlive || entity.isSpectator) return false
        if (entity.isPassengerOfSameVehicle(player) || entity === player.vehicle) return false

        return when (entity) {
            is VehicleEntity -> true
            is ArmorStand, is Bat, is Parrot -> false
            is LivingEntity -> true
            else -> false
        }
    }

    private companion object {
        const val MODE_GRIM = "Grim"
        const val MODE_STRAFE = "Strafe"

        /** `PredictionEngine`: horizontal uncertainty per colliding entity. */
        const val ENTITY_ALLOWANCE = 0.08

        const val COUNT_MARGIN = 0.15
    }
}
