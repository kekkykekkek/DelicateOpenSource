package dev.delicate.module.modules.combat

import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.rotation.RotationManager
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.BowItem
import net.minecraft.world.phys.Vec3
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Aims a drawn bow at a target, allowing for the arrow's drop and the target's movement. */
class BowAim :
    Module(
        name = "BowAim",
        description = "Aims your bow at a target, allowing for drop and movement",
        category = Category.COMBAT,
    ) {
    private val range = float("Range", "Farthest target to aim at", 50f, 5f, 100f)
    private val fov = float("FOV", "How far off your crosshair a target may be", 90f, 10f, 360f)
    private val players = bool("Players", "Aim at players", true)
    private val hostiles = bool("Hostiles", "Aim at hostile mobs", false)
    private val predict = bool("Predict", "Lead moving targets by their speed over the arrow's flight", true)
    private val silent = bool("Silent", "Aim the arrow without turning your camera", false)
    private val speed = float("Rotate Speed", "Degrees per tick the aim may turn", 90f, 5f, 180f)

    private var target: LivingEntity? = null

    override fun onEnable() {
        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            if (!player.isUsingItem || player.useItem.item !is BowItem) return@onEvent release()

            val chosen =
                TargetManager.query(
                    TargetManager.Filter(
                        range = range.value,
                        players = players.value,
                        hostile = hostiles.value,
                        fov = fov.value,
                        sort = TargetManager.Sort.ANGLE,
                        ignoreCreative = true,
                    ),
                    current = target,
                    stickyMargin = 5.0,
                ) ?: return@onEvent release()
            target = chosen
            CombatManager.update(chosen)

            val power = BowItem.getPowerForTime(player.ticksUsingItem)
            if (power < MIN_POWER) return@onEvent
            val aim = aimFor(player, chosen, power * ARROW_SPEED) ?: return@onEvent
            RotationManager.submit(this, aim.first, aim.second, priority = ROTATION_PRIORITY, speed = speed.value, silent = silent.value)
        }
    }

    override fun onDisable() = release()

    private fun release() {
        target = null
        RotationManager.withdraw(this)
    }

    /** Yaw and pitch that land an arrow of initial [velocity] on [target]; null when out of reach. */
    private fun aimFor(
        player: Player,
        target: LivingEntity,
        velocity: Float,
    ): Pair<Float, Float>? {
        val origin = Vec3(player.x, player.eyeY - 0.1, player.z)
        var point = Vec3(target.x, target.y + target.bbHeight * 0.5, target.z)
        var pitch = 0f
        // Twice: the flight time depends on the pitch, and the lead on the flight time.
        repeat(if (predict.value) 2 else 1) {
            val dx = point.x - origin.x
            val dz = point.z - origin.z
            val flat = sqrt(dx * dx + dz * dz)
            val result = solvePitch(flat, point.y - origin.y, velocity) ?: return null
            pitch = result.first
            if (predict.value) {
                val motion = target.deltaMovement
                point = Vec3(target.x + motion.x * result.second, target.y + target.bbHeight * 0.5, target.z + motion.z * result.second)
            }
        }
        val yaw = (Math.toDegrees(atan2(point.z - origin.z, point.x - origin.x)) - 90.0).toFloat()
        return Mth.wrapDegrees(yaw) to pitch
    }

    /**
     * Minecraft pitch (negative is up) for an arrow to be [height] above the start after travelling
     * [distance] horizontally, and the ticks that takes.
     */
    private fun solvePitch(
        distance: Double,
        height: Double,
        velocity: Float,
    ): Pair<Float, Int>? {
        var low = -45.0
        var high = 45.0
        var best: Pair<Float, Int>? = null
        repeat(24) {
            val mid = (low + high) / 2.0
            val (y, ticks) = heightAt(distance, mid, velocity) ?: run {
                // Never gets there: aim higher (more negative pitch).
                high = mid
                return@repeat
            }
            best = mid.toFloat() to ticks
            if (y < height) high = mid else low = mid
        }
        return best
    }

    /** Height of the arrow when it has covered [distance], and the tick count; null if it never does. */
    private fun heightAt(
        distance: Double,
        pitch: Double,
        velocity: Float,
    ): Pair<Double, Int>? {
        val rad = Math.toRadians(pitch)
        var vh = cos(rad) * velocity
        var vy = -sin(rad) * velocity
        var h = 0.0
        var y = 0.0
        for (tick in 1..MAX_TICKS) {
            h += vh
            y += vy
            if (h >= distance) return y to tick
            vh *= DRAG
            vy = vy * DRAG - GRAVITY
            if (vh < 1.0e-3) return null
        }
        return null
    }

    private companion object {
        const val ARROW_SPEED = 3f
        const val MIN_POWER = 0.1f
        const val DRAG = 0.99
        const val GRAVITY = 0.05
        const val MAX_TICKS = 200
        const val ROTATION_PRIORITY = CombatPriority.AIM
    }
}
