package dev.delicate.module.modules.render

import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.DrawScope
import dev.delicate.render.RenderPhase
import dev.delicate.render.drawNoBob
import dev.delicate.util.entity.ProjectileSync
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.HumanoidArm
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.entity.projectile.arrow.ThrownTrident
import net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownExperienceBottle
import net.minecraft.world.item.BowItem
import net.minecraft.world.item.CrossbowItem
import net.minecraft.world.item.EggItem
import net.minecraft.world.item.EnderpearlItem
import net.minecraft.world.item.ExperienceBottleItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.SnowballItem
import net.minecraft.world.item.ThrowablePotionItem
import net.minecraft.world.item.TridentItem
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.material.FluidIds
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Where things will land: what you hold, what other players are aiming, and what is already in the air. */
class Trajectories :
    Module(
        name = "Trajectories",
        description = "Shows where bows, pearls and potions will land, yours, other players' and those already flying",
        category = Category.RENDER,
    ) {
    val color = color("Color", default = ModColor(255, 255, 255, 200))
    private val width = float("Width", "Line width", 1.5f, 0.5f, 4f)
    private val offhand = bool("Offhand", "Also show the path for what is in your off hand", true)
    private val entities = bool("Entities", "Stop at, and outline, the first creature in the way", true)
    private val hitColor = color("Hit Color", default = ModColor(255, 80, 80, 255)).visibleWhen { entities.value }
    private val landing = bool("Landing", "Mark the face the projectile lands on", true)
    private val airborne = enum("Airborne", listOf("Off", "Pearls", "All"), 1, "Also predict projectiles already in flight")
    private val airborneColor = color("Airborne Color", default = ModColor(170, 90, 255, 220)).visibleWhen { airborne.value != 0 }
    private val others = bool("Others", "Show where other players' drawn bows and held pearls would land", false)
    private val othersColor = color("Others Color", default = ModColor(255, 170, 60, 200)).visibleWhen { others.value }
    private val range = int("Range", "Only predict for players and projectiles this close", 64, 8, 256).visibleWhen { others.value || airborne.value != 0 }

    /** How a kind of projectile moves each tick. */
    private class Physics(
        val gravity: Double,
        val airDrag: Double,
        val waterDrag: Double,
        /** Thrown items apply gravity and drag before moving; arrows move first. */
        val slowFirst: Boolean,
    )

    /** How one item leaves the hand. */
    private class Launch(
        val speed: Double,
        val physics: Physics,
        /** Degrees added to the pitch, negative being up, as potions and bottles are thrown. */
        val pitchOffset: Float = 0f,
    )

    /** One simulated flight: absolute x/y/z triples, and what it ran into. */
    private class Path {
        val points = DoubleArray((MAX_STEPS + 2) * 3)
        var count = 0
        var landed: BlockHitResult? = null
        var struck: Entity? = null
        var kind = 0

        fun add(p: Vec3) {
            val o = count * 3
            points[o] = p.x
            points[o + 1] = p.y
            points[o + 2] = p.z
            count++
        }
    }

    private val pool = ArrayList<Path>()
    private var used = 0

    /** Whether your own path is for the off hand's item. */
    private var ownOffhand = false
    private val handOffset = DoubleArray(3)

    override fun onEnable() {
        used = 0

        onEvent<TickEvent> { simulateAll() }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || used == 0) return@onEvent
            event.ctx.drawNoBob {
                for (i in 0 until used) drawPath(pool[i])
            }
        }
    }

    override fun onDisable() {
        used = 0
    }

    private fun DrawScope.drawPath(path: Path) {
        if (path.count < 2) return
        val c =
            when (path.kind) {
                KIND_AIRBORNE -> airborneColor.value
                KIND_OTHER -> othersColor.value
                else -> color.value
            }
        val w = width.value
        val p = path.points
        // In first person your own path leaves the held item, not the eye, and eases onto the true flight.
        val fromHand = path.kind == KIND_OWN && handOffset(path)
        var travelled = 0.0
        var lastX = 0.0
        var lastY = 0.0
        var lastZ = 0.0
        for (i in 0 until path.count) {
            val o = i * 3
            var x = p[o]
            var y = p[o + 1]
            var z = p[o + 2]
            if (i > 0) {
                val dx = x - p[o - 3]
                val dy = y - p[o - 2]
                val dz = z - p[o - 1]
                travelled += sqrt(dx * dx + dy * dy + dz * dz)
            }
            if (fromHand && travelled < HAND_BLEND) {
                val t = travelled / HAND_BLEND
                val k = 1.0 - t * t * (3.0 - 2.0 * t)
                x += handOffset[0] * k
                y += handOffset[1] * k
                z += handOffset[2] * k
            }
            if (i > 0) line(lastX, lastY, lastZ, x, y, z, c, w)
            lastX = x
            lastY = y
            lastZ = z
        }

        val struck = path.struck
        val landed = path.landed
        if (struck != null) {
            outlineBox(struck.boundingBox, hitColor.value, w)
        } else if (landed != null && landing.value) {
            outlineBox(faceBox(landed.blockPos, landed.direction), c, w)
        }
    }

    /** Fills [handOffset] with where the held item sits in first person, relative to [path]'s start; false in third person. */
    private fun handOffset(path: Path): Boolean {
        val camera = mc.gameRenderer.mainCamera()
        if (!mc.options.cameraType.isFirstPerson || camera.isDetached) return false
        val player = mc.player ?: return false
        val arm = if (ownOffhand) player.mainArm.opposite else player.mainArm
        val right = if (arm == HumanoidArm.RIGHT) HAND_SIDE else -HAND_SIDE
        val pos = camera.position()
        val f = camera.forwardVector()
        val l = camera.leftVector()
        val u = camera.upVector()
        handOffset[0] = pos.x + f.x() * HAND_FORWARD - l.x() * right - u.x() * HAND_DROP - path.points[0]
        handOffset[1] = pos.y + f.y() * HAND_FORWARD - l.y() * right - u.y() * HAND_DROP - path.points[1]
        handOffset[2] = pos.z + f.z() * HAND_FORWARD - l.z() * right - u.z() * HAND_DROP - path.points[2]
        return true
    }

    /** A thin slab on [face] of the block at [pos], where the projectile lands. */
    private fun faceBox(
        pos: BlockPos,
        face: Direction,
    ): AABB {
        val t = 0.02
        val x = pos.x.toDouble()
        val y = pos.y.toDouble()
        val z = pos.z.toDouble()
        return when (face) {
            Direction.UP -> AABB(x, y + 1, z, x + 1, y + 1 + t, z + 1)
            Direction.DOWN -> AABB(x, y - t, z, x + 1, y, z + 1)
            Direction.NORTH -> AABB(x, y, z - t, x + 1, y + 1, z)
            Direction.SOUTH -> AABB(x, y, z + 1, x + 1, y + 1, z + 1 + t)
            Direction.WEST -> AABB(x - t, y, z, x, y + 1, z + 1)
            Direction.EAST -> AABB(x + 1, y, z, x + 1 + t, y + 1, z + 1)
        }
    }

    private fun next(kind: Int): Path {
        if (used == pool.size) pool.add(Path())
        val path = pool[used++]
        path.count = 0
        path.landed = null
        path.struck = null
        path.kind = kind
        return path
    }

    private fun simulateAll() {
        used = 0
        val self = mc.player ?: return
        val level = mc.level ?: return

        val main = launchFor(self.mainHandItem, self)
        val own = main ?: (if (offhand.value) launchFor(self.offhandItem, self) else null)
        ownOffhand = main == null
        if (own != null) throwFrom(self, own, level, KIND_OWN)

        val rangeSq = range.value.toDouble() * range.value
        if (others.value) {
            for (player in level.players()) {
                if (player === self || player.distanceToSqr(self) > rangeSq || used >= MAX_PATHS) continue
                val launch = otherLaunch(player) ?: continue
                throwFrom(player, launch, level, KIND_OTHER)
            }
        }

        if (airborne.value != 0) {
            for (entity in level.entitiesForRendering()) {
                if (entity !is Projectile || used >= MAX_PATHS || entity.distanceToSqr(self) > rangeSq) continue
                val physics = airbornePhysics(entity) ?: continue
                val motion = entity.deltaMovement
                // Stuck in a block, or not yet given its motion.
                if (motion.lengthSqr() < 1.0e-4) continue
                simulate(level, ProjectileSync.position(entity), motion, physics, entity, next(KIND_AIRBORNE))
            }
        }
    }

    private fun throwFrom(
        thrower: Player,
        launch: Launch,
        level: Level,
        kind: Int,
    ) {
        val xRot = thrower.xRot
        val yRot = thrower.yRot
        val cosPitch = cos(Math.toRadians(xRot.toDouble()))
        val raw =
            Vec3(
                -sin(Math.toRadians(yRot.toDouble())) * cosPitch,
                -sin(Math.toRadians((xRot + launch.pitchOffset).toDouble())),
                cos(Math.toRadians(yRot.toDouble())) * cosPitch,
            )
        // Projectile.shoot normalises, then the thrower's motion is added, the vertical part only when airborne.
        val carried = thrower.deltaMovement
        val motion = raw.normalize().scale(launch.speed).add(carried.x, if (thrower.onGround()) 0.0 else carried.y, carried.z)
        val start = Vec3(thrower.x, thrower.eyeY - 0.1, thrower.z)
        simulate(level, start, motion, launch.physics, thrower, next(kind))
    }

    private fun simulate(
        level: Level,
        startPos: Vec3,
        startMotion: Vec3,
        physics: Physics,
        ignore: Entity,
        path: Path,
    ) {
        var pos = startPos
        var motion = startMotion
        path.add(pos)

        for (step in 0 until MAX_STEPS) {
            val inWater = level.getFluidState(BlockPos.containing(pos)).`is`(FluidIds.WATER)
            if (physics.slowFirst) {
                motion = motion.add(0.0, -physics.gravity, 0.0).scale(if (inWater) physics.waterDrag else physics.airDrag)
            } else if (inWater) {
                // AbstractArrow slows in water before it moves, and in air after.
                motion = motion.scale(physics.waterDrag)
            }

            var next = pos.add(motion)
            val ray = level.clip(ClipContext(pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, ignore))
            val blocked = ray.type == HitResult.Type.BLOCK
            if (blocked) next = ray.location

            if (entities.value) {
                val struck = firstEntity(level, ignore, pos, next)
                if (struck != null) {
                    path.add(struck.second)
                    path.struck = struck.first
                    return
                }
            }

            path.add(next)
            if (blocked) {
                path.landed = ray
                return
            }

            if (!physics.slowFirst) motion = motion.scale(if (inWater) 1.0 else physics.airDrag).add(0.0, -physics.gravity, 0.0)
            pos = next
            if (pos.y < level.minY) return
        }
    }

    /** The first living thing the segment from [from] to [to] passes through, and where. */
    private fun firstEntity(
        level: Level,
        ignore: Entity,
        from: Vec3,
        to: Vec3,
    ): Pair<Entity, Vec3>? {
        var best: Pair<Entity, Vec3>? = null
        var bestDist = Double.MAX_VALUE
        val owner = (ignore as? Projectile)?.owner
        for (entity in level.getEntities(ignore, AABB(from, to).inflate(1.0))) {
            if (entity !is LivingEntity || !entity.isAlive || entity.isSpectator || entity === owner) continue
            val hit = entity.boundingBox.inflate(0.3).clip(from, to).orElse(null) ?: continue
            val d = from.distanceToSqr(hit)
            if (d < bestDist) {
                bestDist = d
                best = entity to hit
            }
        }
        return best
    }

    /** Vanilla's launch numbers for [stack] held by [player], or null if it is not something that flies. */
    private fun launchFor(
        stack: ItemStack,
        player: Player,
    ): Launch? = when (stack.item) {
        is BowItem -> {
            val pull =
                if (player.isUsingItem && player.useItem.item is BowItem) {
                    BowItem.getPowerForTime(player.ticksUsingItem).toDouble()
                } else {
                    1.0
                }
            Launch(pull * 3.0, ARROW)
        }

        is CrossbowItem -> {
            val charged = stack.get(DataComponents.CHARGED_PROJECTILES)
            // A rocket from a crossbow flies straight under its own power; there is no arc to draw.
            if (charged != null && charged.contains(Items.FIREWORK_ROCKET)) null else Launch(3.15, ARROW)
        }

        is TridentItem -> Launch(2.5, TRIDENT)

        is SnowballItem, is EggItem, is EnderpearlItem -> Launch(1.5, THROWN)

        is ThrowablePotionItem -> Launch(0.5, POTION, -20f)

        is ExperienceBottleItem -> Launch(0.7, BOTTLE, -20f)

        else -> null
    }

    /** What another player is visibly about to throw or shoot: a drawn bow, a held pearl. */
    private fun otherLaunch(player: Player): Launch? {
        if (player.isUsingItem && player.useItem.item is BowItem) {
            return Launch(BowItem.getPowerForTime(player.ticksUsingItem) * 3.0, ARROW)
        }
        if (player.isUsingItem && player.useItem.item is TridentItem) return Launch(2.5, TRIDENT)
        val held = player.mainHandItem
        if (held.item is EnderpearlItem) return Launch(1.5, THROWN)
        return null
    }

    private fun airbornePhysics(entity: Projectile): Physics? {
        if (airborne.value == 1) return if (entity is ThrownEnderpearl) THROWN else null
        return when (entity) {
            is ThrownTrident -> TRIDENT
            is AbstractArrow -> ARROW
            is AbstractThrownPotion -> POTION
            is ThrownExperienceBottle -> BOTTLE
            is ThrowableItemProjectile -> THROWN
            else -> null
        }
    }

    private companion object {
        const val MAX_STEPS = 150
        const val MAX_PATHS = 24

        const val KIND_OWN = 0
        const val KIND_OTHER = 1
        const val KIND_AIRBORNE = 2

        /** Where the held item sits in first person, in blocks from the eye, and how far the path takes to leave it. */
        const val HAND_FORWARD = 0.7
        const val HAND_SIDE = 0.5
        const val HAND_DROP = 0.25
        const val HAND_BLEND = 2.5

        // Gravity from each class's getDefaultGravity; drag from getAirDrag and applyInertia / getWaterInertia.
        val THROWN = Physics(0.03, 0.99, 0.8, slowFirst = true)
        val POTION = Physics(0.05, 0.99, 0.8, slowFirst = true)
        val BOTTLE = Physics(0.07, 0.99, 0.8, slowFirst = true)
        val ARROW = Physics(0.05, 0.99, 0.6, slowFirst = false)
        val TRIDENT = Physics(0.05, 0.99, 0.99, slowFirst = false)
    }
}
