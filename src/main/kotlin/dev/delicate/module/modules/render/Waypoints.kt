package dev.delicate.module.modules.render

import dev.delicate.command.CommandManager
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.CameraState
import dev.delicate.render.Render2D
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.waypoint.Waypoint
import dev.delicate.util.waypoint.WaypointManager
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** Draws saved positions: a column of light in the world, and a label on screen with the distance. */
class Waypoints :
    Module(
        name = "Waypoints",
        description = "Marks saved positions with a beam, a label and a distance",
        category = Category.RENDER,
    ) {
    val page = pages(PAGE_BEAM, PAGE_LABEL, PAGE_SHOW, PAGE_DEATHS)

    val beam = bool("Beam", "Draw a column of light at the waypoint", true).on(page, PAGE_BEAM)
    val beamHeight = float("Beam Height", "How tall the beam is, in blocks", 24f, 2f, 128f).on(page, PAGE_BEAM) { beam.value }
    val beamWidth = float("Beam Width", "How wide the beam is", 0.3f, 0.05f, 1f).on(page, PAGE_BEAM) { beam.value }
    val beamAlpha = int("Beam Alpha", "How solid the base of the beam is", 130, 10, 255).on(page, PAGE_BEAM) { beam.value }
    val marker = bool("Marker", "Outline the waypoint's own block", true).on(page, PAGE_BEAM)

    val label = bool("Label", "Show the name on screen", true).on(page, PAGE_LABEL)
    val distance = bool("Distance", "Add the distance to the label", true).on(page, PAGE_LABEL) { label.value }
    val coords = bool("Coordinates", "Add the coordinates to the label", false).on(page, PAGE_LABEL) { label.value }
    val scale = float("Scale", "Label size", 1f, 0.5f, 2f).on(page, PAGE_LABEL) { label.value }
    val offScreen = bool("Off Screen", "Hold labels at the screen edge while the waypoint is out of view", true).on(page, PAGE_LABEL) { label.value }
    val background = bool("Background", "Draw a panel behind the label", true).on(page, PAGE_LABEL) { label.value }
    val backgroundColor = color("Background Color", default = ModColor(10, 10, 20, 160)).on(page, PAGE_LABEL) { label.value && background.value }

    val maxDistance = int("Max Distance", "Hide waypoints farther away than this; 0 shows every one", 0, 0, 10000).on(page, PAGE_SHOW)
    val hideNear = float("Hide Near", "Hide a waypoint once you are this close", 3f, 0f, 32f).on(page, PAGE_SHOW)
    val otherDimension = bool("Other Dimension", "Show Overworld waypoints in the Nether, and back, at converted coordinates", true).on(page, PAGE_SHOW)

    val deaths = bool("Death Waypoints", "Save where you died", true).on(page, PAGE_DEATHS)
    val deathColor = color("Death Color", default = ModColor(255, 85, 85, 255)).on(page, PAGE_DEATHS) { deaths.value }
    val clearDeath = bool("Clear Death", "Remove a death waypoint once you walk back to it", true).on(page, PAGE_DEATHS) { deaths.value }

    /** Reused every frame: the renderer runs for every waypoint, every frame. */
    private val scratchColor = ModColor()
    private val projected = FloatArray(2)
    private val visible = ArrayList<Pair<Waypoint, Vec3>>(16)

    private var wasDead = false

    override fun onEnable() {
        onEvent<RenderWorldEvent> { event ->
            if (event.phase == RenderPhase.END_MAIN) drawWorld(event)
        }

        onEvent<RenderHudEvent> { event -> drawLabels(event.context) }

        onEvent<ClientTickEvent> { trackDeath() }
    }

    // ---- world ----

    private fun drawWorld(event: RenderWorldEvent) {
        if (!beam.value && !marker.value) return

        val eye = mc.player?.eyePosition ?: return
        collect(eye)
        if (visible.isEmpty()) return

        event.ctx.draw {
            for ((waypoint, pos) in visible) {
                val rgb = colorOf(waypoint)

                if (beam.value) {
                    val half = beamWidth.value / 2.0
                    val step = beamHeight.value / BEAM_SEGMENTS

                    for (segment in 0 until BEAM_SEGMENTS) {
                        val fade = 1f - segment / BEAM_SEGMENTS.toFloat()
                        tint(rgb, (beamAlpha.value * fade).roundToInt())
                        filledBox(
                            AABB(
                                pos.x - half,
                                pos.y + segment * step,
                                pos.z - half,
                                pos.x + half,
                                pos.y + (segment + 1) * step,
                                pos.z + half,
                            ),
                            scratchColor,
                        )
                    }
                }

                if (marker.value) {
                    BoxStyle.draw(
                        this,
                        AABB(pos.x - 0.5, pos.y, pos.z - 0.5, pos.x + 0.5, pos.y + 1.0, pos.z + 0.5),
                        rgb,
                        1f,
                    )
                }
            }
        }
    }

    // ---- screen ----

    private fun drawLabels(context: GuiGraphicsExtractor) {
        if (!label.value || !CameraState.valid) return

        val eye = mc.player?.eyePosition ?: return
        collect(eye)
        if (visible.isEmpty()) return

        val font = mc.font
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        val camPos = CameraState.cameraPos

        // Farthest first, so the nearest label ends up on top of the pile.
        visible.sortByDescending { it.second.distanceToSqr(eye) }

        for ((waypoint, pos) in visible) {
            val inFront =
                CameraState.projectDirectional(
                    (pos.x - camPos.x).toFloat(),
                    (pos.y + 1.0 - camPos.y).toFloat(),
                    (pos.z - camPos.z).toFloat(),
                    screenW,
                    screenH,
                    projected,
                    stable = true,
                )

            val rawX = projected[0]
            val rawY = projected[1]
            val edge = !inFront || rawX < MARGIN || rawX > screenW - MARGIN || rawY < MARGIN || rawY > screenH - MARGIN
            if (edge && !offScreen.value) continue

            val lines = labelLines(waypoint, eye.distanceTo(pos))
            val textWidth = lines.maxOf { font.fontWidth(it) }
            val textHeight = lines.size * font.lineHeight + (lines.size - 1)

            val halfWidth = textWidth * scale.value / 2f + 4f
            val stack = (DOT / 2f + 5f + textHeight) * scale.value

            val minX = halfWidth.coerceAtMost(screenW / 2f)
            val maxX = (screenW - halfWidth).coerceAtLeast(screenW / 2f)
            val minY = MARGIN.toFloat()
            val maxY = (screenH - MARGIN).toFloat()

            val x: Float
            val y: Float
            if (inFront) {
                x = rawX.coerceIn(minX, maxX)
                y = rawY.coerceIn(minY, maxY)
            } else {
                val cx = screenW / 2f
                val cy = screenH / 2f
                var dx = rawX - cx
                var dy = rawY - cy
                if (dx * dx + dy * dy < 1e-4f) {
                    dx = 0f
                    dy = 1f
                }
                val reach = minOf(reachAlong(dx, cx, minX, maxX), reachAlong(dy, cy, minY, maxY))
                x = (cx + dx * reach).coerceIn(minX, maxX)
                y = (cy + dy * reach).coerceIn(minY, maxY)
            }

            // Near the bottom the text goes above the dot rather than off the screen.
            val below = y < screenH - MARGIN - stack

            drawLabel(context, font, waypoint, lines, textWidth, textHeight, x, y, edge, below)
        }
    }

    /** How far along a ray from [center] with slope [delta] the edge [min] or [max] is. */
    private fun reachAlong(
        delta: Float,
        center: Float,
        min: Float,
        max: Float,
    ): Float = when {
        delta > 0f -> (max - center) / delta
        delta < 0f -> (min - center) / delta
        else -> Float.MAX_VALUE
    }

    /** The name, then whichever of distance, coordinates and dimension are asked for. */
    private fun labelLines(
        waypoint: Waypoint,
        distanceTo: Double,
    ): List<String> {
        val lines = ArrayList<String>(2)
        lines.add(waypoint.name)

        val detail = StringBuilder()
        if (distance.value) detail.append("${distanceTo.roundToInt()}m")
        if (coords.value) {
            if (detail.isNotEmpty()) detail.append("  ")
            detail.append("${waypoint.x}, ${waypoint.y}, ${waypoint.z}")
        }
        if (waypoint.dimension != WaypointManager.dimension()) {
            if (detail.isNotEmpty()) detail.append("  ")
            detail.append(WaypointManager.dimensionName(waypoint.dimension))
        }
        if (detail.isNotEmpty()) lines.add(detail.toString())

        return lines
    }

    private fun drawLabel(
        context: GuiGraphicsExtractor,
        font: Font,
        waypoint: Waypoint,
        lines: List<String>,
        textWidth: Int,
        textHeight: Int,
        x: Float,
        y: Float,
        edge: Boolean,
        below: Boolean,
    ) {
        val rgb = colorOf(waypoint)
        val dot = if (edge) DOT_EDGE else DOT

        val pose = context.pose()
        pose.pushMatrix()
        pose.translate(x, y)
        pose.scale(scale.value, scale.value)

        Render2D.circle(context, 0, 0, dot, OPAQUE or rgb)
        Render2D.circle(context, 0, 0, dot - 2, OPAQUE or lighten(rgb))

        val textTop = if (below) dot / 2 + 3 else -(dot / 2 + 3 + textHeight)

        if (background.value) {
            Render2D.roundedRect(
                context,
                -textWidth / 2 - 3,
                textTop - 2,
                textWidth / 2 + 3,
                textTop + textHeight + 2,
                3,
                backgroundColor.value.argb,
            )
        }

        lines.forEachIndexed { index, line ->
            val color = if (index == 0) OPAQUE or rgb else OPAQUE or DETAIL_GREY
            context.drawFontShadow(font, line, -font.fontWidth(line) / 2, textTop + index * (font.lineHeight + 1), color)
        }

        pose.popMatrix()
    }

    // ---- shared ----

    /** Waypoints worth drawing this frame, with the position each should be drawn at. */
    private fun collect(eye: Vec3) {
        visible.clear()
        val viewer = WaypointManager.dimension()
        val limit = maxDistance.value
        val near = hideNear.value

        for (waypoint in WaypointManager.all()) {
            if (!waypoint.visible) continue
            val pos = WaypointManager.renderPos(waypoint, viewer, otherDimension.value) ?: continue

            val distanceTo = eye.distanceTo(pos)
            if (limit > 0 && distanceTo > limit) continue
            if (distanceTo < near) continue

            visible.add(waypoint to pos)
        }
    }

    private fun colorOf(waypoint: Waypoint): Int = if (waypoint.death) deathColor.value.rgb else waypoint.color and 0xFFFFFF

    private fun tint(
        rgb: Int,
        alpha: Int,
    ) {
        scratchColor.r = rgb shr 16 and 0xFF
        scratchColor.g = rgb shr 8 and 0xFF
        scratchColor.b = rgb and 0xFF
        scratchColor.a = alpha.coerceIn(0, 255)
    }

    private fun lighten(rgb: Int): Int {
        fun channel(shift: Int): Int {
            val c = rgb shr shift and 0xFF
            return (c + (255 - c) * 0.45f).toInt().coerceIn(0, 255) shl shift
        }
        return channel(16) or channel(8) or channel(0)
    }

    // ---- death ----

    /** Saves where the player died, and clears the marker once they have walked back to it. */
    private fun trackDeath() {
        val player = mc.player ?: return

        if (player.health <= 0f) {
            if (wasDead) return
            wasDead = true

            if (!deaths.value) return
            val name = "Death ${LocalDateTime.now().format(STAMP)}"
            WaypointManager.add(name, player.blockPosition(), color = deathColor.value.rgb, death = true)
            CommandManager.chat("§7Death waypoint §f$name §7at §f${player.blockX}, ${player.blockY}, ${player.blockZ}")
            return
        }

        wasDead = false
        if (!clearDeath.value) return

        val dimension = WaypointManager.dimension()
        val eye = player.position()
        val cleared =
            WaypointManager.removeAll { waypoint ->
                waypoint.death && waypoint.dimension == dimension && waypoint.center().distanceTo(eye) < RECOVER_RADIUS
            }
        if (cleared > 0) CommandManager.chat("§7Recovered — death waypoint cleared")
    }

    private companion object {
        const val PAGE_BEAM = "Beam"
        const val PAGE_LABEL = "Label"
        const val PAGE_SHOW = "Show"
        const val PAGE_DEATHS = "Deaths"

        const val BEAM_SEGMENTS = 5
        const val MARGIN = 12
        const val DOT = 6
        const val DOT_EDGE = 9
        const val OPAQUE = 0xFF shl 24
        const val DETAIL_GREY = 0xBFBFBF
        const val RECOVER_RADIUS = 4.0

        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM HH:mm")
    }
}
