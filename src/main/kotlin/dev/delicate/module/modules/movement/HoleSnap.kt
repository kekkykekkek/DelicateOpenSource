package dev.delicate.module.modules.movement

import dev.delicate.event.ResetReason
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.combat.Holes
import dev.delicate.util.input.Keys
import dev.delicate.util.player.MovementFix
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec2
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Walks you into the nearest hole you can actually survive in. */
class HoleSnap :
    Module(
        name = "HoleSnap",
        description = "Steers you into the nearest safe hole without touching your view",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    val range = float("Range", "How far to look for a hole", 6f, 2f, 12f)
    val safeOnly = bool("Safe Only", "Only holes whose floor and walls would survive a crystal", true)
    private val doubles = bool("Doubles", "Also two-block holes", false)

    val maxDrop = int("Max Drop", "How far below your feet a hole may be", 3, 0, 5)
    val maxRise = int("Max Rise", "How far above your feet a hole may be", 1, 0, 2)

    val arrive = float("Arrive", "How close to the centre counts as arrived", 0.35f, 0.1f, 1f)
    val stopSprint = bool("Stop Sprint", "Release sprint on the last two blocks so you do not slide past", true)
    val autoDisable = bool("Auto Disable", "Turn off once you are standing in a hole", true)
    private val jump = bool("Jump", "Jump over a block in the way, or up into a raised hole", true)
    private val timeout = int("Timeout", "Seconds to try before giving up. 0 never gives up", 4, 0, 10)

    private var target: BlockPos? = null
    private var sinceScan = 0
    private var startedAt = 0L

    override fun onEnable() {
        target = null
        sinceScan = RESCAN_TICKS
        startedAt = System.currentTimeMillis()

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent

            if (inHole(world, player)) {
                target = null
                if (autoDisable.value) disable()
                return@onEvent
            }

            if (timeout.value > 0 && System.currentTimeMillis() - startedAt > timeout.value * MILLIS) {
                disable()
                return@onEvent
            }

            val held = target
            if (held != null && !stillValid(world, player, held)) target = null

            if (++sinceScan >= RESCAN_TICKS || target == null) {
                sinceScan = 0
                target = findHole(world, player)
            }
        }

        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            val hole = target ?: return@onEvent

            steer(player, hole, event)
            if (jump.value && event.hasInput && player.onGround() && player.horizontalCollision) event.jump = true
        }
    }

    override fun onDisable() {
        target = null
    }

    override fun onReset(reason: ResetReason) {
        target = null
    }

    /** Where the current search landed, for the HUD and for checking. */
    fun currentTarget(): BlockPos? = target

    private fun steer(
        player: LocalPlayer,
        hole: BlockPos,
        event: MovementInputEvent,
    ) {
        val dx = (hole.x + 0.5) - player.x
        val dz = (hole.z + 0.5) - player.z
        val distance = sqrt(dx * dx + dz * dz)

        if (distance <= arrive.value) {
            event.forward = 0f
            event.sideways = 0f
            event.sprint = false
            return
        }

        if (stopSprint.value && distance < SPRINT_CUTOFF) event.sprint = false

        val cameraYaw = RotationManager.cameraYaw(player)
        val yaw = Math.toRadians(cameraYaw.toDouble())
        val s = sin(yaw)
        val c = cos(yaw)

        val wantStrafe = (dx * c + dz * s) / distance
        val wantForward = (dz * c - dx * s) / distance

        val keys =
            MovementFix.remap(wantStrafe.toFloat(), wantForward.toFloat(), cameraYaw, cameraYaw)
                ?: return

        val vector = Vec2(keys.strafe.toFloat(), keys.forward.toFloat()).normalized()
        event.sideways = vector.x
        event.forward = vector.y
    }

    private fun inHole(
        world: Level,
        player: LocalPlayer,
    ): Boolean = qualifies(world, player.blockPosition())

    private fun stillValid(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        if (!qualifies(world, pos)) return false

        val dx = (pos.x + 0.5) - player.x
        val dz = (pos.z + 0.5) - player.z
        return dx * dx + dz * dz <= (range.value * range.value).toDouble()
    }

    private fun qualifies(
        world: Level,
        pos: BlockPos,
    ): Boolean {
        if (if (safeOnly.value) Holes.isSafe(world, pos) else Holes.isHole(world, pos)) return true
        if (!doubles.value) return false
        val partner = Holes.doublePartner(world, pos) ?: return false
        return !safeOnly.value || (resistantShell(world, pos, partner) && resistantShell(world, partner, pos))
    }

    /** The floor and every wall of [cell] except the side shared with [partner] would survive a blast. */
    private fun resistantShell(
        world: Level,
        cell: BlockPos,
        partner: BlockPos,
    ): Boolean {
        if (!Holes.blastResistant(world.getBlockState(cell.below()))) return false
        for (face in Direction.Plane.HORIZONTAL) {
            val side = cell.relative(face)
            if (side != partner && !Holes.blastResistant(world.getBlockState(side))) return false
        }
        return true
    }

    private fun findHole(
        world: Level,
        player: LocalPlayer,
    ): BlockPos? {
        val origin = player.blockPosition()
        val limit = range.value.toInt()
        val limitSq = (range.value * range.value).toDouble()

        var best: BlockPos? = null
        var bestDistance = Double.MAX_VALUE

        for (dy in -maxDrop.value..maxRise.value) {
            for (dx in -limit..limit) {
                for (dz in -limit..limit) {
                    val x = origin.x + dx
                    val y = origin.y + dy
                    val z = origin.z + dz

                    val cx = (x + 0.5) - player.x
                    val cz = (z + 0.5) - player.z
                    val distance = cx * cx + cz * cz
                    if (distance > limitSq) continue
                    if (distance >= bestDistance) continue

                    val pos = BlockPos(x, y, z)
                    if (!qualifies(world, pos)) continue

                    if (!reachable(world, origin, pos)) continue

                    best = pos
                    bestDistance = distance
                }
            }
        }

        return best
    }

    /** A cheap line check along the floor. */
    private fun reachable(
        world: Level,
        from: BlockPos,
        to: BlockPos,
    ): Boolean {
        val steps = maxOf(abs(to.x - from.x), abs(to.z - from.z))
        if (steps == 0) return true

        for (i in 1 until steps) {
            val x = from.x + (to.x - from.x) * i / steps
            val z = from.z + (to.z - from.z) * i / steps

            if (Holes.isSolid(world, BlockPos(x, from.y, z)) && Holes.isSolid(world, BlockPos(x, from.y + 1, z))) {
                return false
            }
        }

        return true
    }

    private companion object {
        const val RESCAN_TICKS = 4
        const val SPRINT_CUTOFF = 2.0
        const val MILLIS = 1000L
    }
}
