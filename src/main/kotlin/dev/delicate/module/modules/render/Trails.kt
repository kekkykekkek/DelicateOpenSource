package dev.delicate.module.modules.render

import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ColorSetting
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.ColorSource
import dev.delicate.render.Render2D
import dev.delicate.render.RenderPhase
import dev.delicate.render.effect.GlowRibbon
import dev.delicate.util.input.Keys
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl
import kotlin.math.pow

/** Glowing ribbons behind players and projectiles. */
class Trails :
    Module(
        name = "Trails",
        description = "Glowing ribbons behind players and projectiles",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_TARGETS, PAGE_LOOK, PAGE_COLORS)

    val self = bool("Self", "Your own trail, in third person", true).on(page, PAGE_TARGETS)
    val players = bool("Players", "Other players' trails", true).on(page, PAGE_TARGETS)
    val pearls = bool("Pearls", "Ender pearl trails", true).on(page, PAGE_TARGETS)
    val arrows = bool("Arrows", "Arrow and trident trails", false).on(page, PAGE_TARGETS)
    val range = int("Range", "Max distance", default = 96, min = 8, max = 256).on(page, PAGE_TARGETS)

    val duration = float("Duration", "Seconds a point of the trail lasts", 1.2f, 0.2f, 5f).on(page, PAGE_LOOK)
    val width = float("Width", "Ribbon width in blocks", 0.35f, 0.05f, 1.5f).on(page, PAGE_LOOK)
    val taper = bool("Taper", "Narrow the ribbon toward its tail", true).on(page, PAGE_LOOK)
    val anchor = enum("Anchor", ANCHORS, ANCHOR_WAIST, "Height on the body the trail follows").on(page, PAGE_LOOK)
    val glow = bool("Glow", "Add light rather than paint over, so crossing trails brighten", true).on(page, PAGE_LOOK)
    val core = float("Core", "How white-hot the centre line is", 0.45f, 0f, 1f).on(page, PAGE_LOOK)

    val colorMode = enum("Color Mode", COLOR_MODES, 0, "One colour, a rainbow along the ribbon, or a fade into the tail colour").on(page, PAGE_COLORS)
    val selfColor = color("Self Color", default = ModColor(120, 90, 255, 220)).on(page, PAGE_COLORS)
    val playerColor = color("Player Color", default = ModColor(255, 80, 80, 220)).on(page, PAGE_COLORS)
    val friendColor = color("Friend Color", default = ModColor(80, 255, 120, 220), sync = ColorSource.FRIEND).on(page, PAGE_COLORS)
    val enemyColor = color("Enemy Color", default = ModColor(255, 110, 20, 220), sync = ColorSource.ENEMY).on(page, PAGE_COLORS)
    val pearlColor = color("Pearl Color", default = ModColor(60, 220, 200, 220)).on(page, PAGE_COLORS) { pearls.value }
    val arrowColor = color("Arrow Color", default = ModColor(255, 200, 80, 220)).on(page, PAGE_COLORS) { arrows.value }
    val tailColor =
        color("Tail Color", "Colour the gradient mode fades into", ModColor(255, 255, 255, 0))
            .on(page, PAGE_COLORS) { colorMode.value == COLOR_GRADIENT }

    private class Point(
        val x: Double,
        val y: Double,
        val z: Double,
        val nanos: Long,
    )

    private class Trail {
        val points = ArrayDeque<Point>()

        /** The colour setting it is drawn in, read again at every point so a synced rainbow runs along it. */
        var setting: ColorSetting? = null
    }

    private val trails = HashMap<Int, Trail>()
    private val ribbon = GlowRibbon()

    override fun onEnable() {
        trails.clear()

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            if (!GlowRibbon.available) return@onEvent
            val level = mc.level ?: return@onEvent

            val now = System.nanoTime()
            val lifetime = (duration.value * 1.0e9).toLong()
            val camera = event.ctx.gameRenderer().mainCamera()
            val cameraPos = camera.position()
            val partialTick = mc.deltaTracker.getGameTimeDeltaPartialTick(false)
            val maxDistanceSq = range.value.toDouble() * range.value

            for (entity in level.entitiesForRendering()) {
                val setting = settingFor(entity) ?: continue
                if (entity.distanceToSqr(cameraPos) > maxDistanceSq) continue

                val trail = trails.getOrPut(entity.id) { Trail() }
                trail.setting = setting

                val position = entity.getPosition(partialTick)
                val y = position.y + anchorHeight(entity)
                // A teleport would join both spots with one long streak, so the trail starts over there.
                val previous = trail.points.lastOrNull()
                if (previous != null && distanceSq(previous, position.x, y, position.z) > TELEPORT_SQ) trail.points.clear()
                val last = trail.points.lastOrNull()
                if (last == null || distanceSq(last, position.x, y, position.z) >= MIN_STEP_SQ) {
                    trail.points.addLast(Point(position.x, y, position.z, now))
                    if (trail.points.size > MAX_POINTS) trail.points.removeFirst()
                }
            }

            val iterator = trails.values.iterator()
            while (iterator.hasNext()) {
                val trail = iterator.next()
                while (trail.points.isNotEmpty() && now - trail.points.first().nanos > lifetime) trail.points.removeFirst()
                if (trail.points.isEmpty()) iterator.remove()
            }

            ribbon.reset(cameraPos.x, cameraPos.y, cameraPos.z)
            val seconds = (now % 3_600_000_000_000L) / 1.0e9
            for (trail in trails.values) addRibbon(trail, now, lifetime, seconds, cameraPos.x, cameraPos.y, cameraPos.z)

            ribbon.submit(event.ctx.submitNodeCollector(), event.ctx.poseStack(), glow.value)
        }
    }

    private fun addRibbon(
        trail: Trail,
        now: Long,
        lifetime: Long,
        seconds: Double,
        cameraX: Double,
        cameraY: Double,
        cameraZ: Double,
    ) {
        val points = trail.points
        if (points.size < 2) return
        val setting = trail.setting ?: return

        ribbon.begin(core.value)

        val tail = tailColor.value
        val count = points.size

        for (index in 0 until count) {
            val point = points[index]
            val dx = point.x - cameraX
            val dy = point.y - cameraY
            val dz = point.z - cameraZ
            if (dx * dx + dy * dy + dz * dz < NEAR_CLIP_SQ) continue

            // 1 at the head, 0 as the point expires.
            val life = (1.0 - (now - point.nanos).toDouble() / lifetime).coerceIn(0.0, 1.0).toFloat()
            val along = index.toFloat() / (count - 1)

            val w = if (taper.value) width.value * (0.2f + 0.8f * life) else width.value
            val fade = life.pow(1.5f)
            // Synced to the palette's rainbow or gradient, each point shows the colour where it lies.
            val base = setting.at(point.x + point.z)

            val argb =
                when (colorMode.value) {
                    COLOR_RAINBOW -> {
                        val hue = ((along * 0.6 - seconds * 0.25) % 1.0 + 1.0) % 1.0
                        Render2D.withAlpha(java.awt.Color.HSBtoRGB(hue.toFloat(), 0.75f, 1f), (base.a * fade).toInt())
                    }

                    COLOR_GRADIENT -> {
                        val t = 1f - life
                        val r = base.r + (tail.r - base.r) * t
                        val g = base.g + (tail.g - base.g) * t
                        val b = base.b + (tail.b - base.b) * t
                        val a = (base.a + (tail.a - base.a) * t) * fade
                        (a.toInt().coerceIn(0, 255) shl 24) or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
                    }

                    else -> Render2D.withAlpha(base.argb, (base.a * fade).toInt())
                }

            ribbon.point(point.x, point.y, point.z, w, argb)
        }
    }

    // In first person your own ribbon would start under the camera and sweep across the view.
    private fun settingFor(entity: Entity): ColorSetting? = when {
        entity is Player && entity == mc.player -> if (self.value && !mc.options.cameraType.isFirstPerson) selfColor else null

        entity is Player && !players.value -> null

        entity is Player ->
            when {
                FriendManager.isFriend(entity.uuid) -> friendColor
                EnemyManager.isEnemy(entity.uuid) -> enemyColor
                else -> playerColor
            }

        entity is ThrownEnderpearl -> if (pearls.value) pearlColor else null

        entity is AbstractArrow -> if (arrows.value) arrowColor else null

        else -> null
    }

    private fun anchorHeight(entity: Entity): Double = when {
        entity !is Player -> 0.0
        anchor.value == ANCHOR_FEET -> 0.05
        anchor.value == ANCHOR_HEAD -> entity.bbHeight * 0.9
        else -> entity.bbHeight * 0.5
    }

    private fun distanceSq(
        point: Point,
        x: Double,
        y: Double,
        z: Double,
    ): Double {
        val dx = point.x - x
        val dy = point.y - y
        val dz = point.z - z
        return dx * dx + dy * dy + dz * dz
    }

    override fun onReset(reason: ResetReason) {
        trails.clear()
    }

    override fun onDisable() {
        trails.clear()
    }

    companion object {
        const val PAGE_TARGETS = "Targets"
        const val PAGE_LOOK = "Look"
        const val PAGE_COLORS = "Colors"

        private val ANCHORS = listOf("Feet", "Waist", "Head")
        private const val ANCHOR_FEET = 0
        private const val ANCHOR_WAIST = 1
        private const val ANCHOR_HEAD = 2

        private val COLOR_MODES = listOf("Static", "Rainbow", "Gradient")
        private const val COLOR_RAINBOW = 1
        private const val COLOR_GRADIENT = 2

        /** Movement below this, squared, adds no point. */
        private const val MIN_STEP_SQ = 0.1 * 0.1
        private const val TELEPORT_SQ = 10.0 * 10.0
        private const val MAX_POINTS = 512
        private const val NEAR_CLIP_SQ = 0.6 * 0.6
    }
}
