package dev.delicate.render.effect

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import dev.delicate.render.FrameClock
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.client.model.geom.ModelLayers
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.client.model.player.PlayerModel
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.resources.Identifier
import net.minecraft.util.Mth
import net.minecraft.util.RandomSource
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.PlayerModelType
import net.minecraft.world.level.Level
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Bodies breaking into lit glass: limbs and shards thrown out under gravity and bouncing off blocks, over a ring of light. */
class GlassShatter {
    /** Read every frame, so a change reaches effects already running. */
    class Look {
        var color = 0xC87744FF.toInt()

        /** Limbs add light instead of covering what is behind. */
        var additive = false

        /** Tints the victim's skin instead of flat glass. */
        var skin = false
        var seconds = 2.2f
        var shards = 32
        var ring = true
    }

    val look = Look()

    private open class Piece(
        var x: Double,
        var y: Double,
        var z: Double,
        var vx: Double,
        var vy: Double,
        var vz: Double,
        val radius: Double,
        var spin: Float,
    ) {
        val axis: Vector3f = randomAxis()
        val rotation = Quaternionf()
    }

    private class Limb(
        val part: ModelPart,
        /** Where the part's centre sits from the body's feet before it breaks off. */
        val restX: Double,
        val restY: Double,
        val restZ: Double,
        val head: Boolean,
        x: Double,
        y: Double,
        z: Double,
        vx: Double,
        vy: Double,
        vz: Double,
        radius: Double,
        spin: Float,
    ) : Piece(x, y, z, vx, vy, vz, radius, spin)

    private class Shard(
        x: Double,
        y: Double,
        z: Double,
        vx: Double,
        vy: Double,
        vz: Double,
        val half: Float,
        spin: Float,
        /** Fraction of the burst's life this shard lasts. */
        val life: Float,
        val white: Boolean,
    ) : Piece(x, y, z, vx, vy, vz, half.toDouble(), spin)

    private class Burst(
        val x: Double,
        val y: Double,
        val z: Double,
        val height: Double,
        val startNanos: Long,
        /** Life relative to [Look.seconds]; a pop's crack is shorter. */
        val scale: Float,
        val ringRadius: Double,
        /** The body whose own model is hidden while its glass copy flies apart. */
        val hidden: LivingEntity?,
        val yaw: Float,
        val headYaw: Float,
        val pitch: Float,
        val skin: Identifier,
        val limbs: List<Limb>,
        val shards: List<Shard>,
    )

    private val bursts = ArrayList<Burst>()
    private val hidden = ReferenceOpenHashSet<LivingEntity>()

    private val clock = FrameClock(MAX_STEP)
    private val cubes = GlowCubes()
    private val panels = GlowPanels()
    private val sprites = GlowSprites()
    private val style =
        ChamsStyle().apply {
            pattern = ChamsStyle.Pattern.GLASS
            rimStrength = 0.85f
            rimPower = 3
            shineStrength = 0.6f
            shineSpeed = 1.4f
            shineWidth = 0.1f
            core = 0.45f
            cull = false
        }

    private val cursor = BlockPos.MutableBlockPos()
    private val spinStep = Quaternionf()
    private val bodyMatrix = Matrix4f()
    private val random = RandomSource.create()

    private var wideModel: PlayerModel? = null
    private var slimModel: PlayerModel? = null

    val isEmpty: Boolean get() = bursts.isEmpty()

    /** Whether [entity]'s own model is hidden because its glass copy is flying apart. */
    fun hides(entity: LivingEntity): Boolean = hidden.contains(entity)

    /** Breaks [entity] apart: a player's limbs fly off as glass, anything else just bursts into shards. */
    fun shatter(
        entity: LivingEntity,
        awayFromX: Double,
        awayFromZ: Double,
    ) {
        val player = entity as? AbstractClientPlayer
        val skin = player?.skin?.body()?.texturePath() ?: DEFAULT_SKIN
        val (pushX, pushZ) = away(entity, awayFromX, awayFromZ)
        val limbs =
            if (player != null && ChamsRenderer.available) {
                limbs(entity, model(player.skin.model() == PlayerModelType.SLIM), pushX, pushZ)
            } else {
                emptyList()
            }
        if (limbs.isNotEmpty()) hidden.add(entity)

        bursts +=
            Burst(
                entity.x,
                entity.y,
                entity.z,
                entity.bbHeight.toDouble(),
                System.nanoTime(),
                1f,
                RING_RADIUS,
                if (limbs.isEmpty()) null else entity,
                entity.yBodyRot,
                entity.yHeadRot,
                entity.xRot,
                skin,
                limbs,
                shards(entity, look.shards, SHATTER_SPEED, pushX, pushZ),
            )
    }

    /** A smaller crack off [entity]'s chest, for a totem pop. */
    fun crack(entity: LivingEntity) {
        bursts +=
            Burst(
                entity.x,
                entity.y,
                entity.z,
                entity.bbHeight.toDouble(),
                System.nanoTime(),
                CRACK_LIFE,
                CRACK_RING_RADIUS,
                null,
                0f,
                0f,
                0f,
                DEFAULT_SKIN,
                emptyList(),
                shards(entity, (look.shards * CRACK_SHARDS).toInt(), CRACK_SPEED, 0.0, 0.0),
            )
    }

    fun clear() {
        bursts.clear()
        hidden.clear()
        clock.reset()
    }

    fun render(
        collector: SubmitNodeCollector,
        poseStack: PoseStack,
        cameraX: Double,
        cameraY: Double,
        cameraZ: Double,
    ) {
        clock.tick()
        val level = Minecraft.getInstance().level
        if (level == null) {
            clear()
            return
        }

        val now = System.nanoTime()
        val iterator = bursts.iterator()
        while (iterator.hasNext()) {
            val burst = iterator.next()
            if (now - burst.startNanos >= lifeNanos(burst)) {
                burst.hidden?.let { hidden.remove(it) }
                iterator.remove()
            }
        }
        if (bursts.isEmpty()) return

        val dt = clock.delta.toDouble()
        cubes.reset(cameraX, cameraY, cameraZ)
        panels.reset(cameraX, cameraY, cameraZ)
        sprites.reset(cameraX, cameraY, cameraZ)

        style.base = if (look.skin) ChamsStyle.Base.TEXTURED else ChamsStyle.Base.FLAT
        val packedA = style.packA()
        val packedB = style.packB()

        for (burst in bursts) {
            val seconds = (now - burst.startNanos) / 1.0e9f
            val t = (seconds / (look.seconds * burst.scale)).coerceIn(0f, 1f)
            val heat = ((HEAT_SECONDS - seconds) / HEAT_SECONDS).coerceIn(0f, 1f).pow(2)
            val fade = min(1f, (1f - t) / FADE_FRACTION)

            if (burst.limbs.isNotEmpty()) {
                val type = ChamsRenderer.typeFor(RenderTypes.entityTranslucent(burst.skin), ChamsRenderer.Depth.VISIBLE, false, look.additive)
                val argb = tint(look.color, heat * HEAT_WHITE, fade)
                for (limb in burst.limbs) {
                    limb.step(level, dt, AIR_DRAG_LIMB)
                    if (type != null && argb ushr 24 > 0) submitLimb(collector, poseStack, burst, limb, type, packedA, packedB, argb, cameraX, cameraY, cameraZ)
                }
            }

            for (shard in burst.shards) {
                if (t >= shard.life) continue
                shard.step(level, dt, AIR_DRAG_SHARD)
                val shardFade = min(1f, (1f - t / shard.life) / FADE_FRACTION)
                val base = if (shard.white) lighten(look.color) else look.color
                cubes.cube(shard.x, shard.y, shard.z, shard.half, shard.rotation, tint(base, heat, shardFade))
            }

            if (look.ring) addRings(burst, seconds)

            if (seconds < FLASH_SECONDS) {
                val p = seconds / FLASH_SECONDS
                val radius = (FLASH_RADIUS * burst.scale * (0.6f + 0.4f * p)).toFloat()
                sprites.add(burst.x, burst.y + burst.height * 0.55, burst.z, radius, tint(look.color, 0.7f * (1f - p), (1f - p).pow(2)))
            }
        }

        if (!cubes.isEmpty && GlowCubes.available) cubes.submit(collector, poseStack, additive = true)
        if (!panels.isEmpty && GlowPanels.available) panels.submit(collector, poseStack, additive = true, depthTested = false)
        if (!sprites.isEmpty && GlowSprites.available) sprites.submit(collector, poseStack, additive = true)
    }

    private fun addRings(
        burst: Burst,
        seconds: Float,
    ) {
        val ringSeconds = RING_SECONDS * burst.scale
        val y = burst.y + RING_LIFT
        for (echo in 0..1) {
            val local = seconds - echo * ECHO_DELAY
            if (local < 0f || local >= ringSeconds) continue
            val p = local / ringSeconds
            val eased = 1.0 - (1.0 - p).pow(3)
            val radius = burst.ringRadius * (if (echo == 0) 1.0 else ECHO_SCALE) * eased
            if (radius < 0.05) continue
            val strength = (1f - p).pow(1.5f) * (if (echo == 0) 1f else ECHO_STRENGTH)
            // Lifted toward white so a dark palette colour still reads against the ground.
            panels.ring(burst.x, y, burst.z, radius, RING_SPREAD, tint(look.color, RING_WHITE + 0.3f * (1f - p), strength))
        }
    }

    private fun submitLimb(
        collector: SubmitNodeCollector,
        poseStack: PoseStack,
        burst: Burst,
        limb: Limb,
        type: RenderType,
        packedA: Int,
        packedB: Int,
        argb: Int,
        cameraX: Double,
        cameraY: Double,
        cameraZ: Double,
    ) {
        poseStack.pushPose()
        poseStack.translate(limb.x - cameraX, limb.y - cameraY, limb.z - cameraZ)
        poseStack.rotateAround(limb.rotation, 0f, 0f, 0f)
        poseStack.translate(-limb.restX, -limb.restY, -limb.restZ)
        poseStack.rotateAround(Axis.YP.rotationDegrees(180f - burst.yaw), 0f, 0f, 0f)
        poseStack.scale(-PLAYER_SCALE, -PLAYER_SCALE, PLAYER_SCALE)
        poseStack.translate(0f, -MODEL_LIFT, 0f)
        if (limb.head) {
            val part = limb.part
            poseStack.translate(part.x / 16f, part.y / 16f, part.z / 16f)
            val yaw = Mth.wrapDegrees(burst.headYaw - burst.yaw) * Mth.DEG_TO_RAD
            poseStack.rotateAround(Quaternionf().rotationZYX(0f, yaw, burst.pitch * Mth.DEG_TO_RAD), 0f, 0f, 0f)
            poseStack.translate(-part.x / 16f, -part.y / 16f, -part.z / 16f)
        }
        collector.order(0).submitModelPart(limb.part, poseStack, type, packedB, packedA, null, argb, null)
        poseStack.popPose()
    }

    private fun limbs(
        entity: LivingEntity,
        model: PlayerModel,
        pushX: Double,
        pushZ: Double,
    ): List<Limb> {
        bodyMatrix
            .identity()
            .rotateY((180f - entity.yBodyRot) * Mth.DEG_TO_RAD)
            .scale(-PLAYER_SCALE, -PLAYER_SCALE, PLAYER_SCALE)
            .translate(0f, -MODEL_LIFT, 0f)

        val torso = centre(model.body)
        val parts = listOf(model.head, model.body, model.rightArm, model.leftArm, model.rightLeg, model.leftLeg)
        return parts.map { part ->
            val rest = centre(part)
            val head = part === model.head
            val outX = (rest.x - torso.x).toDouble()
            val outZ = (rest.z - torso.z).toDouble()
            val outLength = sqrt(outX * outX + outZ * outZ)
            val (dirX, dirZ) =
                if (outLength > 1e-3) {
                    outX / outLength to outZ / outLength
                } else {
                    val angle = Random.nextDouble(Math.PI * 2)
                    cos(angle) to sin(angle)
                }
            val speed =
                when {
                    head -> Random.nextDouble(0.6, 1.4)
                    part === model.body -> Random.nextDouble(0.2, 0.6)
                    else -> Random.nextDouble(1.8, 3.2)
                }
            val lift =
                when {
                    head -> Random.nextDouble(4.6, 6.0)
                    part === model.body -> Random.nextDouble(2.0, 3.0)
                    else -> Random.nextDouble(3.0, 4.8)
                }
            Limb(
                part,
                rest.x.toDouble(),
                rest.y.toDouble(),
                rest.z.toDouble(),
                head,
                entity.x + rest.x,
                entity.y + rest.y,
                entity.z + rest.z,
                dirX * speed + pushX + Random.nextDouble(-0.5, 0.5),
                lift,
                dirZ * speed + pushZ + Random.nextDouble(-0.5, 0.5),
                if (head) HEAD_RADIUS else LIMB_RADIUS,
                Random.nextDouble(3.0, 9.0).toFloat(),
            )
        }
    }

    /** The middle of [part]'s box, from the feet, in the world's axes. */
    private fun centre(part: ModelPart): Vector3f {
        val cube = part.getRandomCube(random)
        return bodyMatrix.transformPosition(
            Vector3f(
                (part.x + (cube.minX + cube.maxX) / 2f) / 16f,
                (part.y + (cube.minY + cube.maxY) / 2f) / 16f,
                (part.z + (cube.minZ + cube.maxZ) / 2f) / 16f,
            ),
        )
    }

    private fun shards(
        entity: LivingEntity,
        count: Int,
        speed: Double,
        pushX: Double,
        pushZ: Double,
    ): List<Shard> {
        val height = entity.bbHeight.toDouble()
        val half = entity.bbWidth / 2.0
        return List(count) {
            val angle = Random.nextDouble(Math.PI * 2)
            val dirX = cos(angle)
            val dirZ = sin(angle)
            val out = Random.nextDouble(0.4, 1.0) * speed
            Shard(
                entity.x + dirX * half * Random.nextDouble(),
                entity.y + height * Random.nextDouble(0.25, 0.9),
                entity.z + dirZ * half * Random.nextDouble(),
                dirX * out + pushX,
                Random.nextDouble(1.0, 4.5) * speed / SHATTER_SPEED,
                dirZ * out + pushZ,
                Random.nextDouble(0.035, 0.085).toFloat(),
                Random.nextDouble(4.0, 14.0).toFloat(),
                Random.nextDouble(0.55, 1.0).toFloat(),
                Random.nextFloat() < WHITE_SHARDS,
            )
        }
    }

    private fun Piece.step(
        level: Level,
        dt: Double,
        airDrag: Double,
    ) {
        if (dt <= 0.0) return
        val drag = exp(-airDrag * dt)
        vx *= drag
        vz *= drag
        vy -= GRAVITY * dt

        val nextX = x + vx * dt
        if (solid(level, nextX + sign(vx) * radius, y, z)) vx = -vx * BOUNCE else x = nextX
        val nextZ = z + vz * dt
        if (solid(level, x, y, nextZ + sign(vz) * radius)) vz = -vz * BOUNCE else z = nextZ

        val nextY = y + vy * dt
        if (solid(level, x, nextY + sign(vy) * radius, z)) {
            if (vy < 0.0) {
                val friction = if (-vy > REST_SPEED) IMPACT_FRICTION else exp(-GROUND_DRAG * dt)
                vx *= friction
                vz *= friction
                spin *= friction.toFloat()
            }
            vy = if (abs(vy) < REST_SPEED) 0.0 else -vy * BOUNCE
        } else {
            y = nextY
        }

        if (spin > 0.01f) rotation.premul(spinStep.fromAxisAngleRad(axis.x, axis.y, axis.z, (spin * dt).toFloat()))
    }

    /** Whether the point is inside a block's collision box, its shape taken as its bounds. */
    private fun solid(
        level: Level,
        x: Double,
        y: Double,
        z: Double,
    ): Boolean {
        cursor.set(floor(x).toInt(), floor(y).toInt(), floor(z).toInt())
        val state = level.getBlockState(cursor)
        if (state.isAir) return false
        if (state.isCollisionShapeFullBlock(level, cursor)) return true
        val shape = state.getCollisionShape(level, cursor)
        if (shape.isEmpty) return false
        val localX = x - cursor.x
        val localY = y - cursor.y
        val localZ = z - cursor.z
        return localX >= shape.min(Direction.Axis.X) && localX <= shape.max(Direction.Axis.X) &&
            localY >= shape.min(Direction.Axis.Y) && localY <= shape.max(Direction.Axis.Y) &&
            localZ >= shape.min(Direction.Axis.Z) && localZ <= shape.max(Direction.Axis.Z)
    }

    private fun model(slim: Boolean): PlayerModel {
        val cached = if (slim) slimModel else wideModel
        if (cached != null) return cached
        val root = Minecraft.getInstance().entityModels.bakeLayer(if (slim) ModelLayers.PLAYER_SLIM else ModelLayers.PLAYER)
        return PlayerModel(root, slim).also { if (slim) slimModel = it else wideModel = it }
    }

    private fun lifeNanos(burst: Burst): Long = (look.seconds * burst.scale * 1.0e9).toLong()

    /** A horizontal shove away from the point, so the pieces fly off the way the hit came from. */
    private fun away(
        entity: LivingEntity,
        fromX: Double,
        fromZ: Double,
    ): Pair<Double, Double> {
        val dx = entity.x - fromX
        val dz = entity.z - fromZ
        val length = sqrt(dx * dx + dz * dz)
        if (length < 1e-3) return 0.0 to 0.0
        return dx / length * PUSH to dz / length * PUSH
    }

    private companion object {
        val DEFAULT_SKIN: Identifier = Identifier.fromNamespaceAndPath("minecraft", "textures/entity/player/wide/steve.png")

        /** The player renderer draws the model at 15/16. */
        const val PLAYER_SCALE = 0.9375f
        const val MODEL_LIFT = 1.501f

        const val MAX_STEP = 0.05f
        const val GRAVITY = 16.0
        const val BOUNCE = 0.35
        const val REST_SPEED = 0.8
        const val IMPACT_FRICTION = 0.7
        const val GROUND_DRAG = 5.0
        const val AIR_DRAG_LIMB = 0.25
        const val AIR_DRAG_SHARD = 0.6
        const val PUSH = 1.2

        const val HEAD_RADIUS = 0.24
        const val LIMB_RADIUS = 0.13

        const val SHATTER_SPEED = 3.6
        const val CRACK_SPEED = 2.4
        const val CRACK_LIFE = 0.45f
        const val CRACK_SHARDS = 0.35f
        const val WHITE_SHARDS = 0.3f

        /** Starts white-hot and cools into the colour over this long. */
        const val HEAT_SECONDS = 0.35f
        const val HEAT_WHITE = 0.85f

        /** The last part of a life spent fading out. */
        const val FADE_FRACTION = 0.35f

        const val FLASH_SECONDS = 0.22f
        const val FLASH_RADIUS = 2.4

        const val RING_RADIUS = 3.6
        const val CRACK_RING_RADIUS = 1.6
        const val RING_SECONDS = 0.75f
        const val RING_SPREAD = 0.18f
        const val RING_WHITE = 0.35f
        const val RING_LIFT = 0.03
        const val ECHO_DELAY = 0.12f
        const val ECHO_SCALE = 0.62
        const val ECHO_STRENGTH = 0.55f

        fun randomAxis(): Vector3f {
            val axis = Vector3f(Random.nextFloat() * 2f - 1f, Random.nextFloat() * 2f - 1f, Random.nextFloat() * 2f - 1f)
            return if (axis.lengthSquared() < 1e-4f) axis.set(0f, 1f, 0f) else axis.normalize()
        }

        /** [argb] eased [white] of the way to white, its alpha scaled by [alpha]. */
        fun tint(
            argb: Int,
            white: Float,
            alpha: Float,
        ): Int {
            val a = ((argb ushr 24) * alpha.coerceIn(0f, 1f)).toInt()
            val r = argb shr 16 and 0xFF
            val g = argb shr 8 and 0xFF
            val b = argb and 0xFF
            val w = white.coerceIn(0f, 1f)
            return (a shl 24) or ((r + (255 - r) * w).toInt() shl 16) or ((g + (255 - g) * w).toInt() shl 8) or (b + (255 - b) * w).toInt()
        }

        fun lighten(argb: Int): Int = tint(argb, 0.55f, 1f)
    }
}
