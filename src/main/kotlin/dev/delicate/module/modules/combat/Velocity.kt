package dev.delicate.module.modules.combat

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.anticheat.HardCollision
import dev.delicate.util.combat.Spears
import dev.delicate.util.input.Keys
import dev.delicate.util.player.Interactions
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.player.RemotePlayer
import net.minecraft.core.Direction
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.vehicle.VehicleEntity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Knockback reduction. */
class Velocity :
    Module(
        name = "Velocity",
        description = "Reduces or cancels knockback",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val mode =
        enum(
            "Mode",
            listOf(MODE_REDUCE, MODE_JUMP_RESET, MODE_WALLS, MODE_REVERSE, MODE_GRIM, MODE_CANCEL, MODE_SCALE),
            0,
            "Reduce, Jump Reset, Walls and Reverse use real physics and pass Grim. Walls strafes into a nearby wall so the " +
                "collision cancels horizontal knockback; falls back to Reduce when no wall is close. Reverse sprint-strafes opposite the " +
                "knockback direction. Grim reduces like Reduce and cancels outright while a boat, shulker or happy ghast is within a " +
                "block of you, where Grim forgives 1.2 blocks of movement. Cancel and Scale change the knockback itself, which any " +
                "movement-simulating anticheat sets back",
        )

    val horizontal =
        float("Horizontal", "Horizontal knockback %", 0f, 0f, 100f).visibleWhen { mode.current == MODE_SCALE }

    val vertical =
        float("Vertical", "Vertical knockback %", 0f, 0f, 100f).visibleWhen { mode.current == MODE_SCALE }

    val explosions =
        bool("Explosions", "Apply the mode to explosion knockback too", true)

    val explosionHorizontal =
        float("Explosion Horizontal", "Horizontal explosion knockback %", 0f, 0f, 100f)
            .visibleWhen { mode.current == MODE_SCALE && explosions.value }

    val explosionVertical =
        float("Explosion Vertical", "Vertical explosion knockback %", 0f, 0f, 100f)
            .visibleWhen { mode.current == MODE_SCALE && explosions.value }

    val reduceWindow =
        int(
            "Reduce Window",
            "Ticks after the knockback a hit still counts. The first tick removes the most",
            2,
            1,
            5,
        ).visibleWhen { mode.current == MODE_REDUCE || mode.current == MODE_GRIM || mode.current == MODE_WALLS }

    val hitVehicles =
        bool("Hit Vehicles", "Also use a boat or minecart in reach as the hit", true)
            .visibleWhen { mode.current == MODE_REDUCE || mode.current == MODE_GRIM || mode.current == MODE_WALLS }

    val wallRange =
        float("Wall Range", "How far to scan for a wall to cancel knockback against", 1.5f, 0.5f, 2.0f)
            .visibleWhen { mode.current == MODE_WALLS }

    val reverseDuration =
        int("Reverse Ticks", "Ticks to strafe opposite the knockback direction", 2, 1, 3)
            .visibleWhen { mode.current == MODE_REVERSE }

    val noEntityPush =
        bool(
            "No Entity Push",
            "Ignore shoving from other entities. Vanilla pushes at most 0.05 a tick per entity " +
                "and Grim allows 0.08, so this passes",
            true,
        )

    val noLiquidPush =
        bool("No Liquid Push", "Ignore water currents. Grim simulates currents exactly, so this flags there", false)

    val noBlockPush =
        bool(
            "No Block Push",
            "Stay inside a block instead of being shoved out of it, as in a burrow. Grim simulates the shove, so this flags there",
            false,
        )

    private val noFishingPull = bool("No Fishing Pull", "Ignore being reeled in on someone else's fishing rod", false)

    private val noSinking =
        bool(
            "No Sinking",
            "Stop sinking in water and lava while you hold neither jump nor sneak. Grim simulates sinking, so this flags there",
            false,
        )

    /** The last tick a hard entity was beside us; Grim keeps forgiving for 3 ticks after. */
    private var hardTick = Int.MIN_VALUE / 2

    /** Ticks left in which a Reduce hit still lands on knockback. */
    private var reduceTicks = 0

    private var jumpPending = false

    /** Ticks left to override input toward a wall (Walls mode). */
    private var wallStrafeRemaining = 0
    private var wallKbDir: Vec3? = null

    /** Ticks left to reverse-strafe opposite the knockback (Reverse mode). */
    private var reverseRemaining = 0
    private var reverseDir: Vec3? = null

    override fun onEnable() {
        reduceTicks = 0
        jumpPending = false
        wallStrafeRemaining = 0
        wallKbDir = null
        reverseRemaining = 0
        reverseDir = null

        onEvent<PreTickEvent> { event ->
            event.mc.player?.let {
                holdUp(it)
                if (mode.current == MODE_GRIM && !it.isPassenger && HardCollision.near(it)) hardTick = it.tickCount
            }
            if (reduceTicks <= 0) return@onEvent
            reduceTicks--

            val player = event.mc.player ?: return@onEvent
            if (tryReduce(player)) reduceTicks = 0
        }

        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent

            if (jumpPending) {
                jumpPending = false
                if (player.onGround() && !player.isInLiquid && !player.isPassenger) {
                    event.jump = true
                }
            }

            if (wallStrafeRemaining > 0) {
                wallStrafeRemaining--
                val kbDir = wallKbDir
                if (kbDir != null) {
                    val wallDir = findAlignedWall(player, kbDir)
                    if (wallDir != null) {
                        overrideToward(event, player, wallDir.stepX.toDouble(), wallDir.stepZ.toDouble())
                        reduceTicks = 0 // wall handles cancellation; skip the Reduce fallback
                    }
                }
            }

            if (reverseRemaining > 0) {
                reverseRemaining--
                val dir = reverseDir
                if (dir != null) {
                    overrideToward(event, player, -dir.x, -dir.z)
                    event.sprint = true
                }
            }
        }
    }

    override fun onDisable() {
        reduceTicks = 0
        jumpPending = false
        wallStrafeRemaining = 0
        wallKbDir = null
        reverseRemaining = 0
        reverseDir = null
    }

    /** How the velocity mixin should handle our knockback packet. */
    sealed interface Response {
        /** Let vanilla apply it as sent. */
        data object Vanilla : Response

        /** Drop the packet and keep the current velocity. */
        data object Drop : Response

        /** Drop the packet and apply this instead. */
        class Replace(
            val motion: Vec3,
        ) : Response
    }

    /** Main thread, for velocity packets addressed to the player. */
    fun onKnockback(motion: Vec3): Response {
        // Our own Lunge jab arrives as a motion packet: it is the dash, not knockback.
        if (Spears.takeLunge()) return Response.Vanilla
        when (mode.current) {
            MODE_REDUCE -> {
                arm(motion)
                return Response.Vanilla
            }

            MODE_JUMP_RESET -> {
                arm(motion)
                return Response.Vanilla
            }

            MODE_WALLS -> {
                arm(motion)
                return Response.Vanilla
            }

            MODE_REVERSE -> {
                arm(motion)
                return Response.Vanilla
            }

            MODE_CANCEL -> return Response.Drop

            MODE_GRIM -> {
                if (hardWindow()) return Response.Drop
                arm(motion)
                return Response.Vanilla
            }
        }

        val h = horizontal.value / 100.0
        val v = vertical.value / 100.0
        if (h <= 0.0 && v <= 0.0) return Response.Drop

        return Response.Replace(Vec3(motion.x * h, motion.y * v, motion.z * h))
    }

    /** True if Cancel/Scale should rewrite this explosion knockback; otherwise arms Reduce/Jump Reset. */
    fun onExplosionKnockback(knockback: Vec3): Boolean {
        if (!explosions.value) return false

        return when (mode.current) {
            MODE_CANCEL, MODE_SCALE -> true

            MODE_GRIM ->
                if (hardWindow()) {
                    true
                } else {
                    arm(knockback)
                    false
                }

            else -> {
                arm(knockback)
                false
            }
        }
    }

    /** Multipliers for explosion knockback in Cancel/Scale. */
    fun explosionScale(): Pair<Double, Double> = if (mode.current == MODE_CANCEL || mode.current == MODE_GRIM) {
        0.0 to 0.0
    } else {
        explosionHorizontal.value / 100.0 to explosionVertical.value / 100.0
    }

    /** Whether a fishing rod's reel-in should leave the local player where they are. */
    fun ignoresFishingPull(): Boolean = enabled && noFishingPull.value

    /** No Sinking: a downward drift in a fluid is stopped while neither jump nor sneak is held. */
    private fun holdUp(player: LocalPlayer) {
        if (!noSinking.value || !player.isInLiquid || player.isPassenger) return
        if (mc.options.keyJump.isDown || mc.options.keyShift.isDown) return
        val motion = player.deltaMovement
        if (motion.y < 0.0) player.deltaMovement = Vec3(motion.x, 0.0, motion.z)
    }

    private fun arm(motion: Vec3) {
        if (motion.horizontalDistanceSqr() < MIN_HORIZONTAL_SQ && motion.y <= 0.0) return

        when (mode.current) {
            MODE_REDUCE, MODE_GRIM -> reduceTicks = reduceWindow.value

            MODE_JUMP_RESET -> jumpPending = true

            MODE_WALLS -> {
                wallStrafeRemaining = WALL_STRAFE_TICKS
                wallKbDir = motion
                reduceTicks = reduceWindow.value // Reduce fallback when no wall is close
            }

            MODE_REVERSE -> {
                reverseRemaining = reverseDuration.value
                val horiz = Vec3(motion.x, 0.0, motion.z)
                reverseDir = if (horiz.horizontalDistanceSqr() > MIN_HORIZONTAL_SQ) horiz.normalize() else null
            }
        }
    }

    /** Grim's hard-collision leniency is open: a cancel now stays under its knockback threshold. */
    private fun hardWindow(): Boolean {
        val player = mc.player ?: return false
        if (player.isPassenger) return false
        // An explosion can remove the boat in the same tick its knockback arrives; Grim still forgives that tick.
        return HardCollision.near(player) || player.tickCount - hardTick <= HARD_GRACE_TICKS
    }

    /** Hits an entity the server-held look already covers (no turning, Grim `Hitboxes`). */
    private fun tryReduce(player: LocalPlayer): Boolean {
        // Vanilla only slows the attacker on a sprinting, charged hit.
        if (!player.isSprinting) return false
        if (player.getAttackStrengthScale(0.5f) <= 0.9f) return false
        if (player.isUsingItem || player.isPassenger) return false

        val target = entityUnderAim(player) ?: return false
        if (!Interactions.canHit(player, target)) return false

        return Interactions.attack(player, target)
    }

    private fun entityUnderAim(player: LocalPlayer): Entity? {
        val level = mc.level ?: return null

        val range = player.entityInteractionRange()
        val eye = player.getEyePosition(1f)
        val end = eye.add(player.getViewVector(1f).scale(range))
        val sweep = player.boundingBox.expandTowards(player.getViewVector(1f).scale(range)).inflate(1.0)

        var best: Entity? = null
        var bestDistance = range * range

        for (entity in level.getEntities(player, sweep) { canSlowOn(it) }) {
            val box = entity.boundingBox.inflate(entity.pickRadius.toDouble())
            val hit = box.clip(eye, end).orElse(null) ?: continue

            val distance = eye.distanceToSqr(hit)
            if (distance < bestDistance) {
                bestDistance = distance
                best = entity
            }
        }

        return best
    }

    /** Targets whose client-side hurt succeeds, so the slowdown actually applies. */
    private fun canSlowOn(entity: Entity): Boolean {
        if (!entity.isAlive) return false

        return when (entity) {
            is RemotePlayer -> !FriendManager.isFriend(entity.uuid)
            is VehicleEntity -> hitVehicles.value
            else -> false
        }
    }

    // ---- Walls: find the nearest wall aligned with the knockback direction ----

    /** The horizontal [Direction] whose wall is closest and most aligned with [kbDir], or null. */
    private fun findAlignedWall(player: LocalPlayer, kbDir: Vec3): Direction? {
        val level = player.level()
        val range = wallRange.value.toDouble()

        var best: Direction? = null
        var bestDot = 0.0 // only walls somewhat aligned with the KB

        for (dir in HORIZONTAL_DIRS) {
            if (!wallInRange(level, player, dir, range)) continue
            val dot = dir.stepX * kbDir.x + dir.stepZ * kbDir.z
            if (dot > bestDot) {
                bestDot = dot
                best = dir
            }
        }
        return best
    }

    /** Whether a solid block face in [dir] is within [range] of [player]'s bounding box. */
    private fun wallInRange(level: Level, player: LocalPlayer, dir: Direction, range: Double): Boolean {
        val box = player.boundingBox
        val playerEdge = when (dir) {
            Direction.NORTH -> box.minZ
            Direction.SOUTH -> box.maxZ
            Direction.EAST -> box.maxX
            Direction.WEST -> box.minX
            else -> return false
        }

        val pos = player.blockPosition()
        for (i in 1..(range + 1.0).toInt()) {
            val check = pos.relative(dir, i)
            if (!level.getBlockState(check).getCollisionShape(level, check).isEmpty ||
                !level.getBlockState(check.above()).getCollisionShape(level, check.above()).isEmpty
            ) {
                val wallFace = when (dir) {
                    Direction.NORTH -> (check.z + 1).toDouble()
                    Direction.SOUTH -> check.z.toDouble()
                    Direction.EAST -> check.x.toDouble()
                    Direction.WEST -> (check.x + 1).toDouble()
                }
                return abs(wallFace - playerEdge) <= range
            }
        }
        return false
    }

    // ---- Input override: convert a world-space direction to player-relative forward/sideways ----

    /** Sets [event]'s forward and sideways so the player moves in the world direction ([wx], [wz]). */
    private fun overrideToward(event: MovementInputEvent, player: LocalPlayer, wx: Double, wz: Double) {
        val yawRad = Math.toRadians(player.yRot.toDouble())
        val s = sin(yawRad)
        val c = cos(yawRad)
        event.forward = (-wx * s + wz * c).toFloat()
        event.sideways = (wx * c + wz * s).toFloat()
    }

    companion object {
        const val MODE_REDUCE = "Reduce"
        const val MODE_JUMP_RESET = "Jump Reset"
        const val MODE_WALLS = "Walls"
        const val MODE_REVERSE = "Reverse"
        const val MODE_CANCEL = "Cancel"
        const val MODE_SCALE = "Scale"
        const val MODE_GRIM = "Grim"

        /** Inside Grim's 3-tick window, with a tick spare for latency. */
        private const val HARD_GRACE_TICKS = 2

        /** Knockback this small is not worth spending a hit or a jump on. */
        private const val MIN_HORIZONTAL_SQ = 0.01

        /** Ticks to override movement input toward a wall after knockback (Walls mode). */
        private const val WALL_STRAFE_TICKS = 3

        private val HORIZONTAL_DIRS = listOf(Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST)
    }
}
