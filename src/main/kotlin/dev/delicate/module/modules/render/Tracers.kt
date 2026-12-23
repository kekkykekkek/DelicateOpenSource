package dev.delicate.module.modules.render

import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.CameraState
import dev.delicate.render.ColorSource
import dev.delicate.render.RenderPhase
import dev.delicate.render.drawNoBob
import dev.delicate.util.combat.CombatManager
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.entity.AgeableMob
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl
import org.joml.Vector3f
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Lines from the crosshair to the things you want to keep track of. */
class Tracers :
    Module(
        name = "Tracers",
        description = "Draws lines to entities",
        category = Category.RENDER,
    ) {
    val page = pages(PAGE_TARGETS, PAGE_LOOK, PAGE_COLORS)

    val players = bool("Players", "Show tracers to players", true).on(page, PAGE_TARGETS)
    val friends = bool("Friends", "Show tracers to friends", true).on(page, PAGE_TARGETS) { players.value }
    val mobs = bool("Mobs", "Show tracers to hostile mobs", true).on(page, PAGE_TARGETS)
    val passive = bool("Passive", "Show tracers to passive mobs", false).on(page, PAGE_TARGETS)
    private val crystals = bool("Crystals", "Show tracers to end crystals", false).on(page, PAGE_TARGETS)
    private val pearls = bool("Pearls", "Show tracers to thrown ender pearls", true).on(page, PAGE_TARGETS)
    private val items = bool("Items", "Show tracers to dropped items", false).on(page, PAGE_TARGETS)
    val range = int("Range", "Max distance to trace", default = 128, min = 16, max = 512).on(page, PAGE_TARGETS)

    private val target = enum("To", listOf("Body", "Head", "Feet"), 0, "Which part of the entity the line ends at").on(page, PAGE_LOOK)
    private val width = float("Width", "Line width", 1.5f, 0.5f, 5f).on(page, PAGE_LOOK)
    private val stem = bool("Stem", "Also draw a vertical line through each entity", false).on(page, PAGE_LOOK)
    private val gradient = bool("Gradient", "Fade each line out of the crosshair instead of a flat colour", true).on(page, PAGE_LOOK)
    private val fade = bool("Fade", "Fade lines out toward the edge of the range, using RenderStyle's distance fade", true).on(page, PAGE_LOOK)
    private val lines = bool("Lines", "Draw the lines; turn off to keep only the arrows", true).on(page, PAGE_LOOK)
    private val arrows = bool("Arrows", "Point an arrow round the crosshair at targets that are off the screen", false).on(page, PAGE_LOOK)
    private val arrowRadius = int("Arrow Radius", "How far from the crosshair the arrows sit", 50, 20, 200).on(page, PAGE_LOOK) { arrows.value }
    private val arrowSize = float("Arrow Size", "How big the arrows are", 6f, 3f, 16f).on(page, PAGE_LOOK) { arrows.value }
    private val colorMode = enum("Color Mode", listOf("Static", "Distance"), 0, "Distance runs red up close to green at the edge of the range").on(page, PAGE_LOOK)

    val playerColor = color("Player Color", default = ModColor(255, 255, 255, 200)).on(page, PAGE_COLORS)
    private val friendColor = color("Friend Color", default = ModColor(85, 220, 255, 220), sync = ColorSource.FRIEND).on(page, PAGE_COLORS)
    private val enemyColor = color("Enemy Color", default = ModColor(255, 110, 20, 230), sync = ColorSource.ENEMY).on(page, PAGE_COLORS)
    private val targetColor = color("Target Color", default = ModColor(255, 60, 60, 255), sync = ColorSource.TARGET).on(page, PAGE_COLORS)
    val mobColor = color("Mob Color", default = ModColor(255, 170, 0, 200)).on(page, PAGE_COLORS)
    val passiveColor = color("Passive Color", default = ModColor(100, 220, 100, 200)).on(page, PAGE_COLORS)
    private val crystalColor = color("Crystal Color", default = ModColor(255, 90, 220, 220)).on(page, PAGE_COLORS)
    private val pearlColor = color("Pearl Color", default = ModColor(170, 90, 255, 230)).on(page, PAGE_COLORS)
    private val itemColor = color("Item Color", default = ModColor(230, 230, 230, 160)).on(page, PAGE_COLORS)

    private val scratch = ModColor()
    private val projected = FloatArray(2)

    /** Reused for each tracer's glow pass. */
    private val halo = ModColor()

    override fun onEnable() {
        onEvent<RenderHudEvent> { event ->
            if (arrows.value && CameraState.valid) drawArrows(event.context)
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !lines.value) return@onEvent
            val world = mc.level ?: return@onEvent
            val self = mc.player ?: return@onEvent
            val ctx = event.ctx

            val cam = ctx.gameRenderer().mainCamera()
            val camPos = cam.position()
            val tickDelta = mc.deltaTracker.getGameTimeDeltaPartialTick(true)
            val maxDistSq = range.value.toDouble() * range.value.toDouble()

            val offset = Vector3f(0f, 0f, -0.1f)
            cam.rotation().transform(offset)
            val startX = camPos.x + offset.x
            val startY = camPos.y + offset.y
            val startZ = camPos.z + offset.z

            ctx.drawNoBob {
                for (entity in world.entitiesForRendering()) {
                    if (entity === self) continue
                    val distSq = entity.distanceToSqr(camPos)
                    if (distSq > maxDistSq) continue

                    val base = colorFor(entity) ?: continue
                    val strength = if (fade.value) BoxStyle.fade(distSq, maxDistSq) else 1f
                    if (strength <= 0.01f) continue
                    val color = shaded(entity, base, distSq, maxDistSq, strength)

                    val box = entity.boundingBox.move(entity.getPosition(tickDelta).subtract(entity.position()))
                    val cx = (box.minX + box.maxX) / 2
                    val cz = (box.minZ + box.maxZ) / 2
                    val endY =
                        when (target.value) {
                            1 -> box.maxY
                            2 -> box.minY
                            else -> (box.minY + box.maxY) / 2
                        }
                    val haloWidth = width.value * 2.8f
                    if (gradient.value) {
                        // Faint at the crosshair, full at the target, so lines read as streaming out of the centre.
                        val rgb = color.argb and 0xFFFFFF
                        val endArgb = color.argb
                        val tailA = (color.a * GRADIENT_TAIL).toInt().coerceIn(0, 255)
                        if (BoxStyle.glow()) {
                            val haloA = (color.a * BoxStyle.glowStrength()).toInt().coerceIn(0, 255)
                            val haloTailA = (haloA * GRADIENT_TAIL).toInt().coerceIn(0, 255)
                            line(startX, startY, startZ, (haloTailA shl 24) or rgb, cx, endY, cz, (haloA shl 24) or rgb, haloWidth)
                        }
                        line(startX, startY, startZ, (tailA shl 24) or rgb, cx, endY, cz, endArgb, width.value)
                    } else {
                        if (BoxStyle.glow()) {
                            halo.r = color.r
                            halo.g = color.g
                            halo.b = color.b
                            halo.a = (color.a * BoxStyle.glowStrength()).toInt()
                            line(startX, startY, startZ, cx, endY, cz, halo, haloWidth)
                        }
                        line(startX, startY, startZ, cx, endY, cz, color, width.value)
                    }
                    if (stem.value) line(cx, box.minY, cz, cx, box.maxY, cz, color, width.value)
                }
            }
        }
    }

    /** An arrow on the ring round the crosshair for each target out of view, aimed by the camera's yaw. */
    private fun drawArrows(context: GuiGraphicsExtractor) {
        val world = mc.level ?: return
        val self = mc.player ?: return
        val camPos = CameraState.cameraPos
        val yaw = Math.toRadians(mc.gameRenderer.mainCamera().yRot().toDouble())
        val sinYaw = sin(yaw)
        val cosYaw = cos(yaw)
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        val tickDelta = mc.deltaTracker.getGameTimeDeltaPartialTick(true)
        val maxDistSq = range.value.toDouble() * range.value.toDouble()

        for (entity in world.entitiesForRendering()) {
            if (entity === self) continue
            val distSq = entity.distanceToSqr(camPos)
            if (distSq > maxDistSq) continue
            val base = colorFor(entity) ?: continue
            val strength = if (fade.value) BoxStyle.fade(distSq, maxDistSq) else 1f
            if (strength <= 0.01f) continue

            val pos = entity.getPosition(tickDelta)
            val dx = pos.x - camPos.x
            val dy = pos.y + entity.bbHeight / 2.0 - camPos.y
            val dz = pos.z - camPos.z
            val onScreen =
                CameraState.project(dx.toFloat(), dy.toFloat(), dz.toFloat(), screenW, screenH, projected) &&
                    projected[0] in 0f..screenW.toFloat() &&
                    projected[1] in 0f..screenH.toFloat()
            if (onScreen) continue

            // Forward is (-sin, cos) and right is (-cos, -sin) of the yaw; 0 points up the screen, a quarter turn right.
            val ahead = -dx * sinYaw + dz * cosYaw
            val right = -dx * cosYaw - dz * sinYaw
            val color = shaded(entity, base, distSq, maxDistSq, strength).argb
            arrow(context, screenW / 2f, screenH / 2f, atan2(right, ahead).toFloat(), color)
        }
    }

    /** A filled triangle at [arrowRadius] from the centre, pointing outward at [angle] radians clockwise from up. */
    private fun arrow(
        context: GuiGraphicsExtractor,
        cx: Float,
        cy: Float,
        angle: Float,
        color: Int,
    ) {
        val pose = context.pose()
        pose.pushMatrix()
        pose.translate(cx, cy)
        pose.rotate(angle)
        pose.translate(0f, -arrowRadius.value.toFloat())
        // Drawn in half pixels, so the rotated edges stay smooth.
        pose.scale(1f / ARROW_SUBPIXELS)
        val height = (arrowSize.value * ARROW_SUBPIXELS).roundToInt()
        val halfBase = arrowSize.value * ARROW_WIDTH * ARROW_SUBPIXELS
        for (row in 0 until height) {
            val half = (halfBase * (row + 1) / height).roundToInt().coerceAtLeast(1)
            context.fill(-half, row - height, half, row - height + 1, color)
        }
        pose.popMatrix()
    }

    /**
     * The colour [entity] is drawn in, or null when it gets no tracer. A rainbow or gradient is sampled at the entity's
     * position, so it runs across a crowd.
     */
    private fun colorFor(entity: Entity): ModColor? {
        val phase = entity.x + entity.z
        return when {
            entity is Player -> {
                when {
                    !players.value -> null
                    CombatManager.isTarget(entity) -> targetColor.at(phase)
                    FriendManager.isFriend(entity.uuid) -> if (friends.value) friendColor.at(phase) else null
                    EnemyManager.isEnemy(entity.uuid) -> enemyColor.at(phase)
                    else -> playerColor.at(phase)
                }
            }

            entity is Monster -> if (mobs.value) mobColor.at(phase) else null

            entity is AgeableMob -> if (passive.value) passiveColor.at(phase) else null

            entity is EndCrystal -> if (crystals.value) crystalColor.at(phase) else null

            entity is ThrownEnderpearl -> if (pearls.value) pearlColor.at(phase) else null

            entity is ItemEntity -> if (items.value) itemColor.at(phase) else null

            else -> null
        }
    }

    private fun shaded(
        entity: Entity,
        base: ModColor,
        distSq: Double,
        maxDistSq: Double,
        strength: Float,
    ): ModColor {
        scratch.r = base.r
        scratch.g = base.g
        scratch.b = base.b
        // Friends, enemies and the target keep their colours; they are the point of the tracer.
        val special =
            entity is Player && (CombatManager.isTarget(entity) || FriendManager.isFriend(entity.uuid) || EnemyManager.isEnemy(entity.uuid))
        if (colorMode.value == 1 && !special) {
            val t = (sqrt(distSq / maxDistSq)).toFloat().coerceIn(0f, 1f)
            // Red -> amber -> green along the range.
            scratch.r = if (t < 0.5f) 255 else (255 * (1f - t) * 2f).toInt().coerceIn(40, 255)
            scratch.g = if (t < 0.5f) (60 + 390 * t).toInt().coerceIn(60, 255) else 255
            scratch.b = 60
        }
        scratch.a = (base.a * strength).toInt().coerceIn(0, 255)
        return scratch
    }

    private companion object {
        const val PAGE_TARGETS = "Targets"
        const val PAGE_LOOK = "Look"
        const val PAGE_COLORS = "Colors"

        const val ARROW_SUBPIXELS = 2f
        const val ARROW_WIDTH = 0.6f

        /** Alpha the crosshair end of a gradient line keeps, as a fraction of the target end. */
        const val GRADIENT_TAIL = 0.22f
    }
}
