package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.player.NoFall
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.combat.Holes
import dev.delicate.util.input.Keys
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3

/** Accelerates a fall that has already started. */
class FastFall :
    Module(
        name = "FastFall",
        description = "Falls faster once you are already on the way down (not Grim)",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    private val mode =
        enum("Mode", listOf(MODE_ACCELERATE, MODE_SNAP), 0, "Accelerate adds speed every tick; Snap drops at Max Speed at once")
    val acceleration = float("Acceleration", "Extra downward velocity per tick", 0.15f, 0.01f, 1f).visibleWhen { mode.current == MODE_ACCELERATE }
    val maxSpeed = float("Max Speed", "Cap on downward velocity", 1.5f, 0.2f, 4f)
    val requireNoFall = bool("Require NoFall", "Only work while NoFall is enabled", true)
    val minFall = float("Min Fall", "Blocks fallen before it engages", 0.5f, 0f, 8f)
    private val maxHeight = int("Max Height", "Only when the ground is at most this far below. 0 is any height", 0, 0, 32)
    private val onlyHole = bool("Only Hole", "Only when you are falling into a hole, to drop into it before anyone can stop you", false)

    override fun onEnable() {
        onEvent<MovementInputEvent> {
            val player = mc.player ?: return@onEvent

            if (requireNoFall.value && ModuleManager.get<NoFall>()?.enabled != true) return@onEvent

            if (player.onGround() || player.isPassenger()) return@onEvent
            if (player.abilities.flying || player.isFallFlying) return@onEvent
            if (player.isInWater || player.isInLava || player.onClimbable()) return@onEvent
            if (player.fallDistance < minFall.value) return@onEvent

            val velocity = player.deltaMovement
            if (velocity.y >= 0.0) return@onEvent
            if ((maxHeight.value > 0 || onlyHole.value) && !landingAllowed(player)) return@onEvent

            val target =
                if (mode.current == MODE_SNAP) {
                    -maxSpeed.value.toDouble()
                } else {
                    (velocity.y - acceleration.value).coerceAtLeast(-maxSpeed.value.toDouble())
                }
            player.deltaMovement = Vec3(velocity.x, target, velocity.z)
        }
    }

    /** The first floor below meets Max Height and, with Only Hole, is the floor of a hole. */
    private fun landingAllowed(player: LocalPlayer): Boolean {
        val level = player.level()
        val limit = if (maxHeight.value > 0) maxHeight.value else SCAN_DEPTH
        val start = BlockPos.containing(player.x, player.y - 0.01, player.z)
        for (dy in 0..limit) {
            val pos = start.below(dy)
            if (!Holes.isSolid(level, pos)) continue
            if (player.y - (pos.y + 1) > limit) return false
            return !onlyHole.value || Holes.isHole(level, pos.above())
        }
        return false
    }

    private companion object {
        const val MODE_ACCELERATE = "Accelerate"
        const val MODE_SNAP = "Snap"
        const val SCAN_DEPTH = 32
    }
}
