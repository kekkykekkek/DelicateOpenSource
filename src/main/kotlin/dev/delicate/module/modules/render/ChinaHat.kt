package dev.delicate.module.modules.render

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.ColorSource
import dev.delicate.render.ESPRenderLayer
import dev.delicate.render.Render2D
import dev.delicate.render.RenderPhase
import dev.delicate.util.input.Keys
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.player.Player
import java.awt.Color
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class ChinaHat :
    Module(
        name = "ChinaHat",
        description = "A conical hat floating over players' heads",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_TARGETS, PAGE_SHAPE, PAGE_COLORS)

    val self = bool("Self", "Your own hat, in third person", true).on(page, PAGE_TARGETS)
    val players = bool("Players", "Other players' hats", true).on(page, PAGE_TARGETS)
    val range = int("Range", "Max distance", default = 64, min = 8, max = 256).on(page, PAGE_TARGETS)
    val throughWalls = bool("Through Walls", "Draw over the world rather than behind it", false).on(page, PAGE_TARGETS)

    val radius = float("Radius", "Brim radius in blocks", 0.7f, 0.2f, 3f).on(page, PAGE_SHAPE)
    val height = float("Height", "Tip height above the brim", 0.25f, 0.05f, 2f).on(page, PAGE_SHAPE)
    val offset = float("Offset", "Height of the brim above the head", 0.05f, -0.5f, 1f).on(page, PAGE_SHAPE)
    val segments = int("Segments", "Slices around the cone", default = 40, min = 6, max = 96).on(page, PAGE_SHAPE)

    val fill = bool("Fill", "Fill the cone", true).on(page, PAGE_SHAPE)
    val outline = bool("Outline", "Draw the brim edge", true).on(page, PAGE_SHAPE)
    val spokes = int("Spokes", "Lines from tip to brim, 0 for none", default = 0, min = 0, max = 32).on(page, PAGE_SHAPE)
    val lineWidth = float("Line Width", "Thickness of the brim edge and spokes", 1.5f, 0.5f, 5f).on(page, PAGE_SHAPE) { outline.value || spokes.value > 0 }

    val colorMode = enum("Color Mode", COLOR_MODES, COLOR_RAINBOW, "A rainbow around the brim, or the two colours below").on(page, PAGE_COLORS)
    val speed = float("Speed", "Rainbow turns per second", 0.25f, -2f, 2f).on(page, PAGE_COLORS) { colorMode.value == COLOR_RAINBOW }
    val spread =
        float("Spread", "How many rainbows fit around the brim", 1f, 0f, 4f)
            .on(page, PAGE_COLORS) { colorMode.value == COLOR_RAINBOW }
    val saturation = float("Saturation", "How vivid the rainbow is", 0.85f, 0f, 1f).on(page, PAGE_COLORS) { colorMode.value == COLOR_RAINBOW }
    val tipColor = color("Tip Color", "Colour at the point", ModColor(255, 255, 255, 110)).on(page, PAGE_COLORS)
    val rimColor =
        color("Rim Color", "Colour at the brim", ModColor(119, 68, 255, 110))
            .on(page, PAGE_COLORS) { colorMode.value == COLOR_STATIC }
    val friendColor =
        color("Friend Color", "Brim colour on friends", ModColor(80, 255, 120, 110), ColorSource.FRIEND)
            .on(page, PAGE_COLORS) { colorMode.value == COLOR_STATIC }
    val outlineColor = color("Outline Color", "Colour of the brim edge and spokes", ModColor(255, 255, 255, 200)).on(page, PAGE_COLORS) { outline.value || spokes.value > 0 }
    val outlineRainbow =
        bool("Outline Rainbow", "Colour the outline like the brim instead of a flat colour", true)
            .on(page, PAGE_COLORS) { colorMode.value == COLOR_RAINBOW && (outline.value || spokes.value > 0) }

    /** Brim ring of the hat being drawn, camera-relative; reused across players. */
    private var ringX = FloatArray(0)
    private var ringZ = FloatArray(0)
    private var ringColor = IntArray(0)

    override fun onEnable() {
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            val level = mc.level ?: return@onEvent
            val ctx = event.ctx

            val camera = ctx.gameRenderer().mainCamera()
            val cameraPos = camera.position()
            val partialTick = mc.deltaTracker.getGameTimeDeltaPartialTick(true)
            val maxDistanceSq = range.value.toDouble() * range.value

            val wearers = ArrayList<Player>()
            for (player in level.players()) {
                if (!shouldWear(player)) continue
                if (player.distanceToSqr(cameraPos) > maxDistanceSq) continue
                wearers.add(player)
            }
            if (wearers.isEmpty()) return@onEvent

            val poseStack = ctx.poseStack()
            poseStack.pushPose()
            poseStack.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)

            val seconds = (System.nanoTime() % 3_600_000_000_000L) / 1.0e9
            val wantLines = outline.value || spokes.value > 0
            val ordered = ctx.submitNodeCollector().order(0)

            if (fill.value) {
                val layer = if (throughWalls.value) ESPRenderLayer.QUADS_NO_DEPTH else ESPRenderLayer.QUADS_DEPTH
                ordered.submitCustomGeometry(poseStack, layer) { pose, vc ->
                    for (player in wearers) drawFill(pose, vc, player, partialTick, seconds)
                }
            }
            if (wantLines) {
                val layer = if (throughWalls.value) ESPRenderLayer.LINES_NO_DEPTH else ESPRenderLayer.LINES_DEPTH
                ordered.submitCustomGeometry(poseStack, layer) { pose, vc ->
                    for (player in wearers) drawLines(pose, vc, player, partialTick, seconds)
                }
            }

            poseStack.popPose()
        }
    }

    private fun shouldWear(player: Player): Boolean {
        if (player is AbstractClientPlayer && player == mc.player) {
            // In first person the hat would sit over the camera and fill the screen.
            if (!self.value || mc.options.cameraType.isFirstPerson) return false
        } else if (!players.value) {
            return false
        }
        if (!player.isAlive || player.isSpectator || player.isInvisible) return false
        // No upright head to rest on: gliding, swimming, crawling, sleeping.
        return when (player.pose) {
            Pose.FALL_FLYING, Pose.SWIMMING, Pose.SLEEPING, Pose.SPIN_ATTACK, Pose.DYING -> false
            else -> true
        }
    }

    /**
     * Fills [ringX]/[ringZ]/[ringColor] with the brim of [player]'s hat and returns the brim
     * height, all in world coordinates (the pose stack carries the camera offset).
     */
    private fun buildRing(
        player: Player,
        partialTick: Float,
        seconds: Double,
        rimAlpha: Int,
        flatRim: Int,
    ): Double {
        val count = segments.value
        if (ringX.size < count + 1) {
            ringX = FloatArray(count + 1)
            ringZ = FloatArray(count + 1)
            ringColor = IntArray(count + 1)
        }

        val position = player.getPosition(partialTick)
        val r = radius.value
        val rainbow = colorMode.value == COLOR_RAINBOW
        val phase = seconds * speed.value
        val turns = spread.value
        val sat = saturation.value

        for (i in 0..count) {
            val along = i.toFloat() / count
            val angle = along * 2.0 * PI
            ringX[i] = (position.x + r * cos(angle)).toFloat()
            ringZ[i] = (position.z + r * sin(angle)).toFloat()
            ringColor[i] =
                if (rainbow) {
                    val hue = (((if (i == count) 0f else along) * turns - phase) % 1.0 + 1.0) % 1.0
                    Render2D.withAlpha(Color.HSBtoRGB(hue.toFloat(), sat, 1f), rimAlpha)
                } else {
                    flatRim
                }
        }
        return position.y + player.bbHeight + offset.value
    }

    private fun drawFill(
        pose: PoseStack.Pose,
        vc: VertexConsumer,
        player: Player,
        partialTick: Float,
        seconds: Double,
    ) {
        val rim = if (FriendManager.isFriend(player.uuid)) friendColor.value else rimColor.value
        val brimY = buildRing(player, partialTick, seconds, rim.a, rim.argb).toFloat()
        val tipY = brimY + height.value
        val position = player.getPosition(partialTick)
        val tipX = position.x.toFloat()
        val tipZ = position.z.toFloat()
        val tip = tipColor.value.argb

        for (i in 0 until segments.value) {
            vc.addVertex(pose, tipX, tipY, tipZ).setColor(tip)
            vc.addVertex(pose, tipX, tipY, tipZ).setColor(tip)
            vc.addVertex(pose, ringX[i], brimY, ringZ[i]).setColor(ringColor[i])
            vc.addVertex(pose, ringX[i + 1], brimY, ringZ[i + 1]).setColor(ringColor[i + 1])
        }
    }

    private fun drawLines(
        pose: PoseStack.Pose,
        vc: VertexConsumer,
        player: Player,
        partialTick: Float,
        seconds: Double,
    ) {
        val flat = outlineColor.value
        val brimY = buildRing(player, partialTick, seconds, flat.a, flat.argb).toFloat()
        val rainbowLines = colorMode.value == COLOR_RAINBOW && outlineRainbow.value
        val width = lineWidth.value
        val count = segments.value

        if (outline.value) {
            for (i in 0 until count) {
                val a = if (rainbowLines) ringColor[i] else flat.argb
                val b = if (rainbowLines) ringColor[i + 1] else flat.argb
                line(pose, vc, ringX[i], brimY, ringZ[i], a, ringX[i + 1], brimY, ringZ[i + 1], b, width)
            }
        }

        val spokeCount = spokes.value
        if (spokeCount > 0) {
            val position = player.getPosition(partialTick)
            val tipX = position.x.toFloat()
            val tipY = brimY + height.value
            val tipZ = position.z.toFloat()
            val tip = if (rainbowLines) Render2D.withAlpha(tipColor.value.argb, flat.a) else flat.argb
            for (s in 0 until spokeCount) {
                val i = (s * count / spokeCount).coerceIn(0, count)
                val c = if (rainbowLines) ringColor[i] else flat.argb
                line(pose, vc, tipX, tipY, tipZ, tip, ringX[i], brimY, ringZ[i], c, width)
            }
        }
    }

    /** One segment of the line layer, whose format wants a normal and a width on every vertex. */
    private fun line(
        pose: PoseStack.Pose,
        vc: VertexConsumer,
        x1: Float,
        y1: Float,
        z1: Float,
        c1: Int,
        x2: Float,
        y2: Float,
        z2: Float,
        c2: Int,
        width: Float,
    ) {
        val dx = x2 - x1
        val dy = y2 - y1
        val dz = z2 - z1
        val len = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        if (len < 1.0e-5f) return
        val nx = dx / len
        val ny = dy / len
        val nz = dz / len
        vc.addVertex(pose, x1, y1, z1).setColor(c1).setNormal(pose, nx, ny, nz).setLineWidth(width)
        vc.addVertex(pose, x2, y2, z2).setColor(c2).setNormal(pose, nx, ny, nz).setLineWidth(width)
    }

    companion object {
        const val PAGE_TARGETS = "Targets"
        const val PAGE_SHAPE = "Shape"
        const val PAGE_COLORS = "Colors"

        private val COLOR_MODES = listOf("Rainbow", "Static")
        private const val COLOR_RAINBOW = 0
        private const val COLOR_STATIC = 1
    }
}
