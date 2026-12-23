package dev.delicate.util.world.highway

import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MiningDriver
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.item.ArrowItem
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** HighwayBuilder's answer to end crystals on the road: hold the walk short of one and shoot it with a bow from outside its blast. */
class HighwayBow(
    private val owner: Any,
    private val cfg: HighwaySettings,
    private val course: HighwayCourse,
    private val driver: MiningDriver,
    private val rotationPriority: Int,
    private val slotPriority: Int,
    private val announce: (String) -> Unit,
) {
    private val mc: Minecraft get() = Minecraft.getInstance()

    private var drawTicks = -1
    private var bowHeld = false
    private var shotCooldown = 0
    private var bowWarned = false

    /** A crystal ahead is close enough that the walk waits this tick. */
    var hold = false

    /** The bow is drawn, which counts as using an item. */
    val drawing: Boolean get() = drawTicks >= 0

    fun reset() {
        drawTicks = -1
        shotCooldown = 0
        hold = false
        bowWarned = false
        bowHeld = false
    }

    fun tickCooldown() {
        if (shotCooldown > 0) shotCooldown--
    }

    /** Holds the walk short of a crystal on the road and shoots it from out of its blast; true while that takes the tick. */
    fun handle(
        world: Level,
        player: LocalPlayer,
    ): Boolean {
        val crystal = crystalAhead(world, player)
        if (crystal == null) {
            stopDrawing()
            releaseBow()
            return false
        }
        val distance = player.distanceTo(crystal)
        if (distance < SAFE_SHOT_DISTANCE + 1) hold = true
        val bow = InventoryManager.findHotbarSlot(Items.BOW)
        val arrows = (0 until HighwayStock.MAIN_INVENTORY).any { player.inventory.getItem(it).item is ArrowItem } || player.offhandItem.item is ArrowItem
        if (bow < 0 || !arrows) {
            if (!bowWarned) announce("End crystal on the road ahead and no bow with arrows: holding short of it.")
            bowWarned = true
            return false
        }
        if (distance < SAFE_SHOT_DISTANCE || distance > MAX_SHOT_DISTANCE) {
            stopDrawing()
            releaseBow()
            return false
        }
        val aim = bowAim(world, player, crystal)
        if (aim == null) {
            stopDrawing()
            return false
        }
        driver.idle()
        InventoryManager.requestSlot(owner, bow, slotPriority + 1)
        bowHeld = true
        if (player.inventory.selectedSlot != bow || shotCooldown > 0) return true
        RotationManager.submit(owner, aim.first, aim.second, rotationPriority + 1, RotationManager.INSTANT_SPEED)
        if (drawTicks < 0) {
            mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
            drawTicks = 0
        }
        drawTicks++
        mc.options.keyUse.isDown = true
        if (drawTicks >= FULL_DRAW_TICKS && RotationManager.isSettled(owner)) {
            mc.gameMode?.releaseUsingItem(player)
            mc.options.keyUse.isDown = false
            drawTicks = -1
            shotCooldown = SHOT_COOLDOWN_TICKS
        }
        return true
    }

    /** Hands the hotbar back once there is nothing left to shoot; the miner shares this owner, so only after a bow hold. */
    private fun releaseBow() {
        if (!bowHeld) return
        bowHeld = false
        InventoryManager.releaseSlot(owner)
    }

    fun stopDrawing() {
        if (drawTicks < 0) return
        drawTicks = -1
        mc.options.keyUse.isDown = false
        val player = mc.player ?: return
        if (player.isUsingItem) mc.gameMode?.releaseUsingItem(player)
    }

    private fun crystalAhead(
        world: Level,
        player: LocalPlayer,
    ): EndCrystal? {
        val here = course.along(player.x, player.z)
        val halfWidth = cfg.width.value / 2.0 + CRYSTAL_MARGIN
        return world.getEntitiesOfClass(EndCrystal::class.java, player.boundingBox.inflate(MAX_SHOT_DISTANCE.toDouble()))
            .filter { course.along(it.x, it.z) > here - 1 && abs(course.lateral(it.x, it.z)) <= halfWidth }
            .minByOrNull { it.distanceToSqr(player) }
    }

    /** Yaw and pitch for a fully drawn arrow to hit [crystal]: the flattest arc that reaches it unblocked. */
    private fun bowAim(
        world: Level,
        player: LocalPlayer,
        crystal: EndCrystal,
    ): Pair<Float, Float>? {
        val start = Vec3(player.x, player.eyeY - ARROW_DROP, player.z)
        val aimAt = crystal.position().add(0.0, crystal.bbHeight / 2.0, 0.0)
        val dx = aimAt.x - start.x
        val dz = aimAt.z - start.z
        val yaw = (Math.toDegrees(atan2(dz, dx)) - QUARTER_TURN).toFloat()
        val horizontal = sqrt(dx * dx + dz * dz)
        val yawRad = Math.toRadians(yaw.toDouble())
        var pitch = MIN_PITCH
        while (pitch <= MAX_PITCH) {
            val pitchRad = Math.toRadians(pitch.toDouble())
            if (arrowHits(world, player, start, yawRad, pitchRad, horizontal, aimAt.y, crystal.bbHeight / 2.0)) return yaw to pitch
            pitch += PITCH_STEP
        }
        return null
    }

    private fun arrowHits(
        world: Level,
        player: LocalPlayer,
        start: Vec3,
        yawRad: Double,
        pitchRad: Double,
        horizontal: Double,
        targetY: Double,
        tolerance: Double,
    ): Boolean {
        var motion = Vec3(-sin(yawRad) * cos(pitchRad), -sin(pitchRad), cos(yawRad) * cos(pitchRad)).scale(ARROW_SPEED)
        var pos = start
        var travelled = 0.0
        repeat(ARROW_STEPS) {
            val next = pos.add(motion)
            val step = sqrt(motion.x * motion.x + motion.z * motion.z)
            if (travelled + step >= horizontal) {
                val t = (horizontal - travelled) / step.coerceAtLeast(MIN_STEP)
                return abs(pos.y + (next.y - pos.y) * t - targetY) < tolerance
            }
            if (world.clip(ClipContext(pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)).type == HitResult.Type.BLOCK) return false
            travelled += step
            pos = next
            motion = motion.scale(ARROW_DRAG).add(0.0, -ARROW_GRAVITY, 0.0)
        }
        return false
    }

    private companion object {
        /** A crystal's blast reaches about 12 blocks; shots come from beyond that. */
        const val SAFE_SHOT_DISTANCE = 12f
        const val MAX_SHOT_DISTANCE = 24f
        const val CRYSTAL_MARGIN = 3.0
        const val FULL_DRAW_TICKS = 22
        const val SHOT_COOLDOWN_TICKS = 30
        const val ARROW_SPEED = 3.0
        const val ARROW_DRAG = 0.99
        const val ARROW_GRAVITY = 0.05
        const val ARROW_DROP = 0.1
        const val ARROW_STEPS = 80
        const val MIN_PITCH = -45f
        const val MAX_PITCH = 30f
        const val PITCH_STEP = 0.25f
        const val QUARTER_TURN = 90.0
        const val MIN_STEP = 1.0e-6
    }
}
