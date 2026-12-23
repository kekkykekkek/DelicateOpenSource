package dev.delicate.module.modules.render

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.CameraState
import dev.delicate.render.ColorSource
import dev.delicate.render.FrustumState
import dev.delicate.render.Render2D
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.entity.ProjectileSync
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.entity.projectile.arrow.ThrownTrident
import net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownExperienceBottle
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.material.FluidIds
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.roundToInt

/** Labels thrown projectiles with who threw them, and marks where ender pearls will land. */
class ThrowTracker :
    Module(
        name = "ThrowTracker",
        description = "Shows who threw each pearl, trident or other projectile, and where pearls will land",
        category = Category.RENDER,
    ) {
    val page = pages(PAGE_TRACK, PAGE_DISPLAY, PAGE_COLORS)

    private val range = float("Range", "How far away to track projectiles", 64f, 8f, 256f).on(page, PAGE_TRACK)
    private val pearls = bool("Pearls", "Track ender pearls", true).on(page, PAGE_TRACK)
    private val tridents = bool("Tridents", "Track thrown tridents", true).on(page, PAGE_TRACK)
    private val potions = bool("Potions", "Track thrown potions and experience bottles", false).on(page, PAGE_TRACK)
    private val others = bool("Others", "Track snowballs, eggs and other thrown items", false).on(page, PAGE_TRACK)
    private val arrows = bool("Arrows", "Track arrows", false).on(page, PAGE_TRACK)
    private val self = bool("Self", "Also track what you throw", false).on(page, PAGE_TRACK)
    private val distance = bool("Distance", "Show how far away the projectile is", true).on(page, PAGE_DISPLAY)
    private val landing = bool("Landing", "Mark where an ender pearl will land, with the thrower's name", true).on(page, PAGE_DISPLAY)
    private val notify = bool("Notify", "Say in chat when a player throws an ender pearl", false).on(page, PAGE_DISPLAY)
    private val scale = float("Scale", "Label size", 1f, 0.5f, 2f).on(page, PAGE_DISPLAY)
    private val color = color("Color", default = ModColor(180, 140, 255, 255)).on(page, PAGE_COLORS)
    private val friendColor = color("Friend Color", default = ModColor(95, 235, 140, 255), sync = ColorSource.FRIEND).on(page, PAGE_COLORS)
    private val enemyColor = color("Enemy Color", default = ModColor(255, 110, 20, 255), sync = ColorSource.ENEMY).on(page, PAGE_COLORS)
    private val landingColor = color("Landing Color", default = ModColor(180, 140, 255, 160)).on(page, PAGE_COLORS) { landing.value }

    private class Tracked(
        val name: String,
        val friend: Boolean,
        val enemy: Boolean,
    ) {
        var landing: Vec3? = null
    }

    /** A friend's throw in Friend Color, an enemy's in Enemy Color, anyone else's in [other]. */
    private fun tint(
        info: Tracked,
        other: ModColor,
    ): ModColor = when {
        info.friend -> friendColor.value
        info.enemy -> enemyColor.value
        else -> other
    }

    private val tracked = Int2ObjectOpenHashMap<Tracked>()
    private val projected = FloatArray(2)

    override fun onEnable() {
        tracked.clear()
        onEvent<TickEvent> { update() }
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !landing.value) return@onEvent
            event.ctx.draw {
                for (entry in tracked.values) {
                    val end = entry.landing ?: continue
                    val box = AABB(end, end).inflate(LANDING_HALF)
                    if (!FrustumState.isVisible(box)) continue
                    val c = tint(entry, landingColor.value)
                    BoxStyle.draw(this, box, c.rgb, c.a / 255f)
                }
            }
        }
        onEvent<RenderHudEvent> { event -> drawLabels(event.context) }
    }

    override fun onDisable() = tracked.clear()

    override fun onReset(reason: ResetReason) = tracked.clear()

    private fun update() {
        val level = mc.level ?: return
        val player = mc.player ?: return
        val rangeSq = range.value.toDouble() * range.value
        val seen = HashSet<Int>()

        for (entity in level.entitiesForRendering()) {
            if (entity !is Projectile || !entity.isAlive || !wanted(entity)) continue
            if (player.distanceToSqr(entity) > rangeSq) continue
            val owner = entity.owner
            if (owner === player && !self.value) continue
            seen.add(entity.id)

            val known = tracked.get(entity.id)
            val entry =
                known ?: Tracked(
                    owner?.name?.string ?: UNKNOWN,
                    owner is Player && FriendManager.isFriend(owner.uuid),
                    owner is Player && EnemyManager.isEnemy(owner.uuid),
                )
            if (known == null) tracked.put(entity.id, entry)
            if (entity !is ThrownEnderpearl) continue
            if (landing.value || notify.value) entry.landing = predictLanding(level, entity)
            if (known == null && owner is Player && owner !== player) announce(entry)
        }
        val stale = tracked.int2ObjectEntrySet().iterator()
        while (stale.hasNext()) if (stale.next().intKey !in seen) stale.remove()
    }

    private fun wanted(entity: Projectile): Boolean = when (entity) {
        is ThrownEnderpearl -> pearls.value
        is ThrownTrident -> tridents.value
        is AbstractThrownPotion, is ThrownExperienceBottle -> potions.value
        is ThrowableItemProjectile -> others.value
        is AbstractArrow -> arrows.value
        else -> false
    }

    private fun announce(entry: Tracked) {
        if (!notify.value) return
        val where = entry.landing?.let { " §7→ ${it.x.roundToInt()}, ${it.y.roundToInt()}, ${it.z.roundToInt()}" } ?: ""
        val colour =
            when {
                entry.friend -> "§a"
                entry.enemy -> "§c"
                else -> "§d"
            }
        CommandManager.chat("$colour${entry.name}§r threw an ender pearl$where")
    }

    /** Where the pearl first meets a block; thrown items take gravity and drag before they move. */
    private fun predictLanding(
        level: Level,
        pearl: ThrownEnderpearl,
    ): Vec3? {
        var pos = ProjectileSync.position(pearl)
        var motion = pearl.deltaMovement
        for (step in 0 until MAX_STEPS) {
            val inWater = level.getFluidState(BlockPos.containing(pos)).`is`(FluidIds.WATER)
            motion = motion.add(0.0, -GRAVITY, 0.0).scale(if (inWater) WATER_DRAG else AIR_DRAG)
            val next = pos.add(motion)
            val hit = level.clip(ClipContext(pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, pearl))
            if (hit.type == HitResult.Type.BLOCK) return hit.location
            pos = next
            if (pos.y < level.minY) return null
        }
        return null
    }

    private fun drawLabels(context: GuiGraphicsExtractor) {
        if (tracked.isEmpty() || !CameraState.valid) return
        val level = mc.level ?: return
        val cam = CameraState.cameraPos
        val rangeSq = range.value.toDouble() * range.value

        for (entry in tracked.int2ObjectEntrySet()) {
            val info = entry.value
            val entity = level.getEntity(entry.intKey) ?: continue
            val pos = entity.getPosition(CameraState.tickDelta)
            val distSq = cam.distanceToSqr(pos)
            val text = if (distance.value) "${info.name} §7${Math.sqrt(distSq).roundToInt()}m" else info.name
            label(context, pos.add(0.0, entity.bbHeight + LABEL_LIFT, 0.0), text, info, distSq, rangeSq)

            val end = info.landing
            if (landing.value && end != null) label(context, end.add(0.0, LANDING_LIFT, 0.0), info.name, info, cam.distanceToSqr(end), rangeSq)
        }
    }

    private fun label(
        context: GuiGraphicsExtractor,
        at: Vec3,
        text: String,
        info: Tracked,
        distSq: Double,
        rangeSq: Double,
    ) {
        val cam = CameraState.cameraPos
        val font = mc.font
        val onScreen =
            CameraState.project(
                (at.x - cam.x).toFloat(),
                (at.y - cam.y).toFloat(),
                (at.z - cam.z).toFloat(),
                mc.window.guiScaledWidth,
                mc.window.guiScaledHeight,
                projected,
            )
        if (!onScreen) return
        val alpha = (255 * BoxStyle.fade(distSq, rangeSq)).roundToInt().coerceIn(0, 255)
        if (alpha < MIN_ALPHA) return

        val width = font.fontWidth(text)
        val rgb = tint(info, color.value).argb and 0xFFFFFF
        val pose = context.pose()
        pose.pushMatrix()
        pose.translate(projected[0], projected[1])
        pose.scale(scale.value, scale.value)
        Render2D.roundedRect(context, -width / 2 - 3, -font.lineHeight - 2, width / 2 + 3, 1, 3, (alpha * 0.55f).roundToInt() shl 24)
        context.drawFontShadow(font, text, -width / 2, -font.lineHeight, (alpha shl 24) or rgb)
        pose.popMatrix()
    }

    private companion object {
        const val PAGE_TRACK = "Track"
        const val PAGE_DISPLAY = "Display"
        const val PAGE_COLORS = "Colors"

        const val UNKNOWN = "?"
        const val GRAVITY = 0.03
        const val AIR_DRAG = 0.99
        const val WATER_DRAG = 0.8
        const val MAX_STEPS = 200
        const val LABEL_LIFT = 0.35
        const val LANDING_LIFT = 0.6
        const val LANDING_HALF = 0.2
        const val MIN_ALPHA = 8
    }
}
