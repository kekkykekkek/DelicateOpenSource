package dev.delicate.module.modules.render

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.ColorMath
import dev.delicate.render.ESPRenderLayer
import dev.delicate.render.RenderPhase
import dev.delicate.render.effect.GlowRibbon
import dev.delicate.util.input.Keys
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.resources.ResourceKey
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import java.awt.Color
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Draws the path you walked as a line behind you. */
class BreadCrumbs :
    Module(
        name = "BreadCrumbs",
        description = "Traces the path you have walked",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_LOOK, PAGE_TRAIL, PAGE_PLAYERS)

    val colorMode =
        enum("Color Mode", COLOR_MODES, COLOR_STATIC, "One colour, a rainbow along the trail, or a fade between two colours").on(page, PAGE_LOOK)

    val trailColor =
        color("Color", default = ModColor(r = 119, g = 68, b = 255, a = 200))
            .on(page, PAGE_LOOK) { colorMode.value != COLOR_RAINBOW }

    val secondColor =
        color("Second Color", "Colour the gradient fades into", ModColor(r = 60, g = 220, b = 200, a = 200))
            .on(page, PAGE_LOOK) { colorMode.value == COLOR_GRADIENT }

    val speed =
        float("Speed", "How fast the colours flow along the trail. Negative flows the other way", 0.25f, -2f, 2f)
            .on(page, PAGE_LOOK) { colorMode.value != COLOR_STATIC }

    val cycle =
        float("Cycle", "Blocks of trail before the colours repeat. 0 colours the whole trail at once", 16f, 0f, 64f)
            .on(page, PAGE_LOOK) { colorMode.value != COLOR_STATIC }

    val saturation =
        float("Saturation", "How vivid the rainbow is", 0.85f, 0f, 1f)
            .on(page, PAGE_LOOK) { colorMode.value == COLOR_RAINBOW }

    val lineWidth = float("Line Width", "Thickness of the line", 2f, 1f, 6f).on(page, PAGE_LOOK)
    val glow = bool("Glow", "Add a soft glow around the trail", false).on(page, PAGE_LOOK)
    val fade = bool("Fade", "Fade the oldest part of the trail out", true).on(page, PAGE_LOOK)

    val expire = bool("Expire", "Let crumbs disappear after a while", false).on(page, PAGE_TRAIL)
    val lifetime = float("Lifetime", "Seconds each crumb lasts", 60f, 1f, 600f).on(page, PAGE_TRAIL) { expire.value }

    val maxPoints = int("Length", "How many points the trail keeps", 512, 16, 4096).on(page, PAGE_TRAIL)
    val minDistance = float("Spacing", "Blocks of movement between samples", 0.5f, 0.1f, 4f).on(page, PAGE_TRAIL)
    val eyeHeight = bool("Eye Level", "Draw at eye height instead of at your feet", false).on(page, PAGE_TRAIL)
    val throughWalls = bool("Through Walls", "Draw over the world rather than behind it", true).on(page, PAGE_TRAIL)
    val pause = bool("Pause", "Keep showing the trail but stop adding to it", false).on(page, PAGE_TRAIL)

    val keepOnDeath =
        bool("Keep After Death", "Keep the trail when you respawn, so it leads back to where you died", true).on(page, PAGE_TRAIL)
    val keepDimensions = bool("Keep Dimensions", "Keep each dimension's trail for when you come back", true).on(page, PAGE_TRAIL)

    val players = bool("Players", "Trace other players you can see as well", false).on(page, PAGE_PLAYERS)
    val playerColor =
        color("Player Color", "Colour of other players' trails", ModColor(r = 255, g = 170, b = 60, a = 200))
            .on(page, PAGE_PLAYERS) { players.value && colorMode.value == COLOR_STATIC }

    private class Crumb(
        val x: Double,
        val y: Double,
        val z: Double,
        val nanos: Long,
        /** Blocks walked from the start of the trail, gaps not counted: where the colour sits. */
        val along: Double,
        /** Whether a line joins this crumb to the one before it. False after a teleport. */
        val joined: Boolean,
    )

    private class Trail {
        val crumbs = ArrayDeque<Crumb>()

        /** The next crumb starts a new piece, after a pause. */
        var broken = false
    }

    /** Your own trail in each dimension you've walked in. */
    private val own = HashMap<ResourceKey<Level>, Trail>()

    /** Other players' trails, by player. */
    private val others = HashMap<UUID, Trail>()

    /** When the server last moved you, by teleport or setback. Written on the network thread. */
    @Volatile
    private var teleportNanos = 0L

    private val lines = LineBatch()
    private val ribbon = GlowRibbon()
    private var crumbColors = IntArray(64)

    /** How far the colours have flowed this frame, in cycles. */
    private var phase = 0.0

    override fun onEnable() {
        clearAll()

        onEvent<PacketReceiveEvent> { event ->
            if (event.packet is ClientboundPlayerPositionPacket) teleportNanos = System.nanoTime()
        }

        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            val now = System.nanoTime()

            if (pause.value) {
                // Whatever you do while paused isn't joined to what came before.
                own.values.forEach { it.broken = true }
                others.values.forEach { it.broken = true }
            } else {
                val teleported = now - teleportNanos < TELEPORT_WINDOW_NANOS
                val trail = own.getOrPut(level.dimension()) { Trail() }
                if (sample(trail, player, now, teleported)) teleportNanos = 0L

                if (players.value) sampleOthers(level.players(), player, now)
            }

            if (!players.value) others.clear()
            if (expire.value) expireOlderThan(now - (lifetime.value * 1.0e9).toLong())
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            val level = mc.level ?: return@onEvent

            val ctx = event.ctx
            val camera = ctx.gameRenderer().mainCamera().position()
            val now = System.nanoTime()
            phase = now / 1.0e9 * speed.value

            val withGlow = glow.value && GlowRibbon.available
            lines.reset(camera.x, camera.y, camera.z)
            if (withGlow) ribbon.reset(camera.x, camera.y, camera.z)

            own[level.dimension()]?.let { draw(it, now, true, withGlow, camera) }
            if (players.value) others.values.forEach { draw(it, now, false, withGlow, camera) }

            if (!lines.isEmpty) {
                val layer = if (throughWalls.value) ESPRenderLayer.LINES_NO_DEPTH else ESPRenderLayer.LINES_DEPTH
                val width = lineWidth.value
                ctx.submitNodeCollector().order(0).submitCustomGeometry(ctx.poseStack(), layer) { pose, vc ->
                    lines.emit(pose, vc, width)
                }
            }
            if (withGlow && !ribbon.isEmpty) ribbon.submit(ctx.submitNodeCollector(), ctx.poseStack(), true)
        }
    }

    override fun onDisable() {
        clearAll()
    }

    override fun onReset(reason: ResetReason) {
        when (reason) {
            ResetReason.DISCONNECT -> {
                clearAll()
            }

            // A dimension change, or a new server after a disconnect already cleared everything.
            ResetReason.WORLD_CHANGE -> {
                others.clear()
                if (!keepDimensions.value) own.clear()
            }

            ResetReason.RESPAWN -> {
                if (!keepOnDeath.value) mc.level?.let { own.remove(it.dimension()) }
            }
        }
        teleportNanos = 0L
    }

    private fun clearAll() {
        own.clear()
        others.clear()
        teleportNanos = 0L
    }

    private fun sampleOthers(
        players: List<Player>,
        self: LocalPlayer,
        now: Long,
    ) {
        for (other in players) {
            if (other === self || !other.isAlive || other.isSpectator) continue

            val trail =
                others[other.uuid] ?: if (others.size < MAX_OTHERS) {
                    Trail().also { others[other.uuid] = it }
                } else {
                    continue
                }
            sample(trail, other, now, false)
        }
    }

    /** Adds a crumb where [who] stands once they've moved far enough. */
    private fun sample(
        trail: Trail,
        who: Player,
        now: Long,
        teleported: Boolean,
    ): Boolean {
        val x = who.x
        val y = if (eyeHeight.value) who.eyeY else who.y
        val z = who.z

        val crumbs = trail.crumbs
        val last = crumbs.lastOrNull()
        if (last == null) {
            crumbs.addLast(Crumb(x, y, z, now, 0.0, false))
            trail.broken = false
            return false
        }

        val dx = x - last.x
        val dy = y - last.y
        val dz = z - last.z
        val distanceSq = dx * dx + dy * dy + dz * dz
        val spacing = minDistance.value.toDouble()
        if (distanceSq < spacing * spacing) return false

        val distance = sqrt(distanceSq)
        val step = who.deltaMovement.length()
        val jumped = distance > maxOf(JUMP_GAP, step * 3 + 1)
        val teleport = teleported && distance > TELEPORT_GAP + step * 2
        val gap = jumped || teleport || trail.broken

        crumbs.addLast(Crumb(x, y, z, now, if (gap) last.along else last.along + distance, !gap))
        trail.broken = false
        while (crumbs.size > maxPoints.value) crumbs.removeFirst()
        return teleport
    }

    private fun expireOlderThan(cutoff: Long) {
        for (trail in own.values) trimBefore(trail, cutoff)

        val iterator = others.values.iterator()
        while (iterator.hasNext()) {
            val trail = iterator.next()
            trimBefore(trail, cutoff)
            if (trail.crumbs.isEmpty()) iterator.remove()
        }
    }

    private fun trimBefore(
        trail: Trail,
        cutoff: Long,
    ) {
        val crumbs = trail.crumbs
        while (crumbs.isNotEmpty() && crumbs.first().nanos < cutoff) crumbs.removeFirst()
    }

    /** Queues [trail]'s lines, and its glow when [withGlow]. */
    private fun draw(
        trail: Trail,
        now: Long,
        mine: Boolean,
        withGlow: Boolean,
        camera: Vec3,
    ) {
        val crumbs = trail.crumbs
        val count = crumbs.size
        if (count < 2) return

        if (crumbColors.size < count) crumbColors = IntArray(count * 2)
        for ((index, crumb) in crumbs.withIndex()) crumbColors[index] = colorOf(crumb, index, count, now, mine)

        var previous: Crumb? = null
        for ((index, crumb) in crumbs.withIndex()) {
            val from = previous
            previous = crumb
            if (from == null || !crumb.joined) continue
            lines.add(from.x, from.y, from.z, crumbColors[index - 1], crumb.x, crumb.y, crumb.z, crumbColors[index])
        }

        if (!withGlow) return

        for ((index, crumb) in crumbs.withIndex()) {
            if (index == 0 || !crumb.joined) ribbon.begin(GLOW_CORE)

            // A point at the camera would smear across the whole screen.
            val dx = crumb.x - camera.x
            val dy = crumb.y - camera.y
            val dz = crumb.z - camera.z
            if (dx * dx + dy * dy + dz * dz < NEAR_CLIP_SQ) continue

            val argb = crumbColors[index]
            val alpha = ((argb ushr 24) * GLOW_ALPHA).roundToInt()
            ribbon.point(crumb.x, crumb.y, crumb.z, GLOW_WIDTH, (alpha shl 24) or (argb and 0xFFFFFF))
        }
    }

    /** The colour of a crumb, packed ARGB, with the fade applied. */
    private fun colorOf(
        crumb: Crumb,
        index: Int,
        count: Int,
        now: Long,
        mine: Boolean,
    ): Int {
        val turns = if (cycle.value <= 0f) 0.0 else crumb.along / cycle.value
        val rgb: Int
        val alpha: Int

        when (colorMode.value) {
            COLOR_RAINBOW -> {
                rgb = Color.HSBtoRGB(wrap(turns - phase).toFloat(), saturation.value, 1f) and 0xFFFFFF
                alpha = 255
            }

            COLOR_GRADIENT -> {
                // There and back, so the two colours meet without a seam.
                val w = (1.0 - abs(2.0 * wrap(turns - phase) - 1.0)).toFloat()
                val from = trailColor.value
                val to = secondColor.value
                rgb = (ColorMath.channel(from.r, to.r, w) shl 16) or (ColorMath.channel(from.g, to.g, w) shl 8) or ColorMath.channel(from.b, to.b, w)
                alpha = ColorMath.channel(from.a, to.a, w)
            }

            else -> {
                val color = if (mine) trailColor.value else playerColor.value
                rgb = color.rgb
                alpha = color.a
            }
        }

        val shown =
            when {
                !fade.value -> 1f

                // Old crumbs fade as their time runs out.
                expire.value -> (1.0 - (now - crumb.nanos) / (lifetime.value * 1.0e9)).coerceIn(0.0, 1.0).toFloat()

                // Otherwise the oldest end of the trail fades toward nothing.
                else -> (index + 1).toFloat() / count
            }

        return ((alpha * shown).roundToInt().coerceIn(0, 255) shl 24) or rgb
    }

    private fun wrap(turns: Double): Double = ((turns % 1.0) + 1.0) % 1.0

    /**
     * Line segments with a colour at each end, stored relative to the camera at double precision so
     * a trail far from spawn doesn't jitter, and emitted in one submission.
     */
    private class LineBatch {
        private var positions = FloatArray(6 * 256)
        private var colors = IntArray(2 * 256)
        private var size = 0

        private var cameraX = 0.0
        private var cameraY = 0.0
        private var cameraZ = 0.0

        val isEmpty: Boolean get() = size == 0

        fun reset(
            x: Double,
            y: Double,
            z: Double,
        ) {
            cameraX = x
            cameraY = y
            cameraZ = z
            size = 0
        }

        fun add(
            x1: Double,
            y1: Double,
            z1: Double,
            c1: Int,
            x2: Double,
            y2: Double,
            z2: Double,
            c2: Int,
        ) {
            if (size * 6 == positions.size) {
                positions = positions.copyOf(positions.size * 2)
                colors = colors.copyOf(colors.size * 2)
            }
            val p = size * 6
            positions[p] = (x1 - cameraX).toFloat()
            positions[p + 1] = (y1 - cameraY).toFloat()
            positions[p + 2] = (z1 - cameraZ).toFloat()
            positions[p + 3] = (x2 - cameraX).toFloat()
            positions[p + 4] = (y2 - cameraY).toFloat()
            positions[p + 5] = (z2 - cameraZ).toFloat()
            colors[size * 2] = c1
            colors[size * 2 + 1] = c2
            size++
        }

        /** The line layer wants a normal (the line's direction) and a width on every vertex. */
        fun emit(
            pose: PoseStack.Pose,
            vc: VertexConsumer,
            width: Float,
        ) {
            for (i in 0 until size) {
                val p = i * 6
                val dx = positions[p + 3] - positions[p]
                val dy = positions[p + 4] - positions[p + 1]
                val dz = positions[p + 5] - positions[p + 2]
                val length = sqrt(dx * dx + dy * dy + dz * dz)
                if (length < 1.0e-5f) continue

                val nx = dx / length
                val ny = dy / length
                val nz = dz / length
                vc.addVertex(pose, positions[p], positions[p + 1], positions[p + 2])
                    .setColor(colors[i * 2])
                    .setNormal(pose, nx, ny, nz)
                    .setLineWidth(width)
                vc.addVertex(pose, positions[p + 3], positions[p + 4], positions[p + 5])
                    .setColor(colors[i * 2 + 1])
                    .setNormal(pose, nx, ny, nz)
                    .setLineWidth(width)
            }
        }
    }

    private companion object {
        const val PAGE_LOOK = "Look"
        const val PAGE_TRAIL = "Trail"
        const val PAGE_PLAYERS = "Players"

        val COLOR_MODES = listOf("Static", "Rainbow", "Gradient")
        const val COLOR_STATIC = 0
        const val COLOR_RAINBOW = 1
        const val COLOR_GRADIENT = 2

        /** A step longer than this, and well past the player's speed, is a teleport whatever the server said. */
        const val JUMP_GAP = 8.0

        /** Right after the server moves you, a step this much past your speed is the move, not a walk. */
        const val TELEPORT_GAP = 2.0
        const val TELEPORT_WINDOW_NANOS = 500_000_000L

        /** Tracked players past this many are left out, so a crowd can't grow the cost. */
        const val MAX_OTHERS = 32

        const val GLOW_WIDTH = 0.3f
        const val GLOW_CORE = 0.35f
        const val GLOW_ALPHA = 0.6f

        /** Trails' clip: points this close to the camera are left out of the glow. */
        const val NEAR_CLIP_SQ = 0.6 * 0.6
    }
}
