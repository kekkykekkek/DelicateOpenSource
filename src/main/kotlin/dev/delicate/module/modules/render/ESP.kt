package dev.delicate.module.modules.render

import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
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
import dev.delicate.render.EspAppear
import dev.delicate.render.FrustumState
import dev.delicate.render.Render2D
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.render.effect.EntityMask
import dev.delicate.render.effect.ShaderLook
import dev.delicate.render.effect.SilhouetteRenderer
import dev.delicate.render.effect.SilhouetteStyle
import dev.delicate.render.scaleAround
import dev.delicate.util.input.Keys
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.TextColor
import net.minecraft.world.entity.AgeableMob
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class ESP :
    Module(
        name = "ESP",
        description = "Highlights entities through walls",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_TARGETS, PAGE_LOOK, PAGE_COLORS, PAGE_ITEM_NAMES)

    private val targets = enum("Targets", TARGETS, TARGETS_GROUPS, "Pick by group, or tick exact entity types in a list").on(page, PAGE_TARGETS)
    private val isList get() = targets.value == TARGETS_LIST

    val players = bool("Players", "Highlight other players", true).on(page, PAGE_TARGETS) { !isList }
    val selfH = bool("Self", "Highlight self", true).on(page, PAGE_TARGETS)
    val mobs = bool("Mobs", "Highlight hostile mobs", true).on(page, PAGE_TARGETS) { !isList }
    val passive = bool("Passive", "Highlight passive mobs", false).on(page, PAGE_TARGETS) { !isList }
    val items = bool("Items", "Highlight dropped items", false).on(page, PAGE_TARGETS) { !isList }
    val crystals = bool("Crystals", "Highlight end crystals", false).on(page, PAGE_TARGETS) { !isList }
    private val entityList =
        entities("Entities", "Entity types to highlight", setOf("minecraft:player", "minecraft:end_crystal"))
            .on(page, PAGE_TARGETS) { isList }
    val mode =
        enum("Mode", MODES, MODE_SHADER, "Shader silhouettes, box outline, vanilla glow, box and glow, or a flat 2D box on screen")
            .on(page, PAGE_LOOK)
    val range = int("Range", "Max distance to highlight", default = 64, min = 8, max = 256).on(page, PAGE_LOOK)

    private val isShader get() = mode.value == MODE_SHADER

    val shaderLook =
        ShaderLook(
            this,
            page,
            PAGE_LOOK,
            defaults = ShaderLook.Defaults(fillOpacity = 45, innerGlow = false, innerRadius = 4f, innerStrength = 0.6f),
            secondaryName = "Secondary Color",
            shown = { isShader },
        )

    private val depth =
        enum("Depth", DEPTHS, DEPTH_THROUGH, "Through walls, or only the parts you can actually see").on(page, PAGE_LOOK) { isShader }

    private val hand = bool("Hand", "Your own hand and held item in first person", false).on(page, PAGE_LOOK) { isShader && HAND_MASK }
    private val handColor = color("Hand Color", default = ModColor(255, 120, 200, 200)).on(page, PAGE_LOOK) { isShader && HAND_MASK && hand.value }

    private val is2D get() = mode.value == MODE_2D

    private val boxStyle = enum("Box Style", BOX_STYLES, BOX_FULL, "A full frame, or just its corners").on(page, PAGE_LOOK) { is2D }
    private val boxWidth = float("Box Width", "Thickness of the frame, in pixels", 1f, 0.5f, 3f).on(page, PAGE_LOOK) { is2D }
    private val boxOutline =
        bool("Box Outline", "A dark edge around the frame so it reads on any background", true).on(page, PAGE_LOOK) { is2D }
    private val boxFill = int("Box Fill", "Opacity of a tint inside the frame", 0, 0, 255).on(page, PAGE_LOOK) { is2D }
    private val healthBar = bool("Health Bar", "A bar beside the frame, absorption in gold on top", true).on(page, PAGE_LOOK) { is2D }

    val playerColor = color("Player Color", default = ModColor(255, 85, 85, 200)).on(page, PAGE_COLORS)
    val friendColor = color("Friend Color", default = ModColor(255, 255, 0, 200), sync = ColorSource.FRIEND).on(page, PAGE_COLORS)
    val enemyColor = color("Enemy Color", default = ModColor(255, 110, 20, 200), sync = ColorSource.ENEMY).on(page, PAGE_COLORS)
    val mobColor = color("Mob Color", default = ModColor(255, 170, 0, 200)).on(page, PAGE_COLORS)
    val passiveColor = color("Passive Color", default = ModColor(100, 220, 100, 200)).on(page, PAGE_COLORS)
    val itemColor = color("Item Color", default = ModColor(100, 200, 255, 200)).on(page, PAGE_COLORS)
    val crystalColor = color("Crystal Color", default = ModColor(200, 90, 255, 200)).on(page, PAGE_COLORS) { crystals.value || isList }

    private val itemNames = bool("Item Names", "Name and count over dropped items, in the item's rarity colour", false).on(page, PAGE_ITEM_NAMES)
    private val itemNameRange = int("Name Range", "How close an item must be for its name", 24, 4, 128).on(page, PAGE_ITEM_NAMES) { itemNames.value }
    private val itemNameScale = float("Name Scale", "Item name size", 0.75f, 0.4f, 1.6f).on(page, PAGE_ITEM_NAMES) { itemNames.value }

    private val projected = FloatArray(2)

    /** Screen bounds of the box being drawn in 2D: min x, min y, max x, max y. */
    private val bounds = FloatArray(4)

    private val style = SilhouetteStyle()

    /** Grows boxes in and fades them out in the Box and Both modes, so entities never pop on or off. */
    private val appear = EspAppear()

    /** The colour [entity] is highlighted in, or null when it is not. It is a setting's scratch: use it straight away. */
    fun colorFor(
        entity: Entity,
        self: Player,
        inFirstPerson: Boolean,
    ): ModColor? {
        if (entity == self && (!selfH.value || inFirstPerson)) return null
        // Where the entity stands, so a rainbow or gradient runs across a crowd instead of flashing in step.
        val phase = entity.x + entity.z
        if (isList) {
            if (entity != self && !entityList.has(entity.type)) return null
            var color =
                when (entity) {
                    is Player -> playerColor.at(phase)
                    is Monster -> mobColor.at(phase)
                    is ItemEntity -> itemColor.at(phase)
                    is EndCrystal -> crystalColor.at(phase)
                    else -> passiveColor.at(phase)
                }
            if (entity is Player) relationColor(entity, phase)?.let { color = it }
            return color
        }

        var color =
            when {
                entity is Player && (entity != self || (selfH.value && !inFirstPerson)) && players.value ->
                    playerColor.at(phase)

                entity is Monster && mobs.value -> mobColor.at(phase)

                entity is AgeableMob && passive.value -> passiveColor.at(phase)

                entity is ItemEntity && items.value -> itemColor.at(phase)

                entity is EndCrystal && crystals.value -> crystalColor.at(phase)

                else -> return null
            }
        if (entity is Player) relationColor(entity, phase)?.let { color = it }
        return color
    }

    /** A friend in Friend Color, an enemy in Enemy Color, anyone else as their kind of entity. */
    private fun relationColor(
        player: Player,
        phase: Double,
    ): ModColor? = when {
        FriendManager.isFriend(player.uuid) -> friendColor.at(phase)
        EnemyManager.isEnemy(player.uuid) -> enemyColor.at(phase)
        else -> null
    }

    /** Vanilla outline colour for [entity], in the Glow and Both modes. */
    fun glowColorFor(entity: Entity): Int? {
        val mode = effectiveMode()
        if (mode != MODE_GLOW && mode != MODE_BOTH) return null
        return highlightColor(entity)
    }

    /** Silhouette colour for [entity], in Shader mode. */
    fun shaderColorFor(entity: Entity): Int? {
        if (effectiveMode() != MODE_SHADER) return null
        return highlightColor(entity)
    }

    /** End of the level render: draws this frame's silhouettes. */
    fun compositeShader() {
        val visibleOnly = effectiveMode() == MODE_SHADER && depth.value == DEPTH_VISIBLE
        // Read by next frame's capture: Visible Only needs the terrain's depth kept.
        EntityMask.wantTerrainDepth(EntityMask.MAIN, visibleOnly)
        if (effectiveMode() != MODE_SHADER || !EntityMask.hasContent) return
        applyStyle()
        style.visibleOnly = visibleOnly
        SilhouetteRenderer.composite(style)
    }

    /** Colour to mask the first-person hand with this frame, or null to leave it alone. */
    fun handMaskColor(): Int? {
        if (!HAND_MASK || effectiveMode() != MODE_SHADER || !hand.value) return null
        val c = handColor.value
        return c.argb(255)
    }

    /** After vanilla draws the hand: the same effect around it. Never hidden; the hand is in front of everything. */
    fun compositeHand() {
        val mask = EntityMask.takeHand() ?: return
        if (effectiveMode() != MODE_SHADER) return
        applyStyle()
        style.visibleOnly = false
        SilhouetteRenderer.composite(style, mask)
    }

    private fun applyStyle() = shaderLook.applyTo(style)

    /** Shader mode drops to boxes when its pipelines failed to compile on this machine. */
    private fun effectiveMode(): Int {
        if (!enabled) return -1
        val selected = mode.value
        return if (selected == MODE_SHADER && !SilhouetteRenderer.available) MODE_BOX else selected
    }

    private fun highlightColor(entity: Entity): Int? {
        val self = mc.player ?: return null
        val camPos = mc.gameRenderer.mainCamera().position()
        val maxDist = range.value.toDouble()
        if (entity.distanceToSqr(camPos) > maxDist * maxDist) return null

        val color = colorFor(entity, self, mc.options.cameraType.isFirstPerson) ?: return null
        return color.argb(255)
    }

    /** Names over dropped items, projected like StorageESP's labels. Independent of the highlight mode. */
    private fun drawItemNames(context: GuiGraphicsExtractor) {
        if (!itemNames.value || !CameraState.valid) return
        val world = mc.level ?: return
        val camPos = CameraState.cameraPos
        val tickDelta = mc.deltaTracker.getGameTimeDeltaPartialTick(true)
        val font = mc.font
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        val limitSq = itemNameRange.value.toDouble() * itemNameRange.value

        for (entity in world.entitiesForRendering()) {
            if (entity !is ItemEntity) continue
            val distSq = entity.distanceToSqr(camPos)
            if (distSq > limitSq) continue
            val box = entity.boundingBox.move(entity.getPosition(tickDelta).subtract(entity.position()))
            if (!FrustumState.isVisible(box)) continue
            val center = box.center
            val onScreen =
                CameraState.project(
                    (center.x - camPos.x).toFloat(),
                    (box.maxY + 0.25 - camPos.y).toFloat(),
                    (center.z - camPos.z).toFloat(),
                    screenW,
                    screenH,
                    projected,
                )
            if (!onScreen) continue

            val stack = entity.item
            val text = if (stack.count > 1) "${stack.hoverName.string} x${stack.count}" else stack.hoverName.string
            val alpha = (255 * BoxStyle.fade(distSq, limitSq)).roundToInt().coerceIn(0, 255)
            if (alpha < 8) continue
            val rgb = TextColor.fromLegacyFormat(stack.rarity.color())?.value ?: 0xFFFFFF
            val width = font.fontWidth(text)

            val pose = context.pose()
            pose.pushMatrix()
            pose.translate(projected[0], projected[1])
            pose.scale(itemNameScale.value, itemNameScale.value)
            Render2D.roundedRect(context, -width / 2 - 3, -font.lineHeight - 2, width / 2 + 3, 1, 3, (alpha * 0.5f).roundToInt() shl 24)
            context.drawFontShadow(font, text, -width / 2, -font.lineHeight, (alpha shl 24) or rgb)
            pose.popMatrix()
        }
    }

    /** The 2D mode: each entity's box projected to the screen and framed there. */
    private fun draw2D(context: GuiGraphicsExtractor) {
        if (effectiveMode() != MODE_2D || !CameraState.valid) return
        val world = mc.level ?: return
        val self = mc.player ?: return
        val camPos = CameraState.cameraPos
        val tickDelta = mc.deltaTracker.getGameTimeDeltaPartialTick(true)
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        val maxDistSq = range.value.toDouble() * range.value
        val inFirstPerson = mc.options.cameraType.isFirstPerson

        Render2D.batch {
            for (entity in world.entitiesForRendering()) {
                if (entity.distanceToSqr(camPos) > maxDistSq) continue
                val color = colorFor(entity, self, inFirstPerson) ?: continue
                val argb = color.argb
                val box = entity.boundingBox.move(entity.getPosition(tickDelta).subtract(entity.position()))
                if (!FrustumState.isVisible(box) || !screenBounds(box, camPos, screenW, screenH)) continue

                frame(context, argb)
                if (healthBar.value && entity is LivingEntity) health(context, entity)
            }
        }
    }

    /** Fills [bounds] with [box]'s extent on screen; false when a corner is behind the camera. */
    private fun screenBounds(
        box: AABB,
        camPos: Vec3,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        bounds[0] = Float.MAX_VALUE
        bounds[1] = Float.MAX_VALUE
        bounds[2] = -Float.MAX_VALUE
        bounds[3] = -Float.MAX_VALUE
        for (corner in 0 until 8) {
            val x = (if (corner and 1 == 0) box.minX else box.maxX) - camPos.x
            val y = (if (corner and 2 == 0) box.minY else box.maxY) - camPos.y
            val z = (if (corner and 4 == 0) box.minZ else box.maxZ) - camPos.z
            if (!CameraState.project(x.toFloat(), y.toFloat(), z.toFloat(), screenW, screenH, projected)) return false
            bounds[0] = min(bounds[0], projected[0])
            bounds[1] = min(bounds[1], projected[1])
            bounds[2] = max(bounds[2], projected[0])
            bounds[3] = max(bounds[3], projected[1])
        }
        return bounds[2] > 0f && bounds[3] > 0f && bounds[0] < screenW && bounds[1] < screenH
    }

    private fun frame(
        context: GuiGraphicsExtractor,
        argb: Int,
    ) {
        val x1 = bounds[0]
        val y1 = bounds[1]
        val x2 = bounds[2]
        val y2 = bounds[3]
        val w = boxWidth.value
        if (boxFill.value > 0) Render2D.fill(context, x1, y1, x2, y2, (boxFill.value shl 24) or (argb and 0xFFFFFF))
        if (boxOutline.value) edges(context, x1 - 1f, y1 - 1f, x2 + 1f, y2 + 1f, w + 2f, OUTLINE)
        edges(context, x1, y1, x2, y2, w, argb or (0xFF shl 24))
    }

    /** The frame's lines, inset from the bounds by their own width; only the corners in the Corners style. */
    private fun edges(
        context: GuiGraphicsExtractor,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        w: Float,
        argb: Int,
    ) {
        if (boxStyle.value == BOX_FULL) {
            Render2D.fill(context, x1, y1, x2, y1 + w, argb)
            Render2D.fill(context, x1, y2 - w, x2, y2, argb)
            Render2D.fill(context, x1, y1 + w, x1 + w, y2 - w, argb)
            Render2D.fill(context, x2 - w, y1 + w, x2, y2 - w, argb)
            return
        }
        val lx = max(w * 2f, (x2 - x1) * CORNER_SHARE)
        val ly = max(w * 2f, (y2 - y1) * CORNER_SHARE)
        Render2D.fill(context, x1, y1, x1 + lx, y1 + w, argb)
        Render2D.fill(context, x2 - lx, y1, x2, y1 + w, argb)
        Render2D.fill(context, x1, y2 - w, x1 + lx, y2, argb)
        Render2D.fill(context, x2 - lx, y2 - w, x2, y2, argb)
        Render2D.fill(context, x1, y1 + w, x1 + w, y1 + ly, argb)
        Render2D.fill(context, x2 - w, y1 + w, x2, y1 + ly, argb)
        Render2D.fill(context, x1, y2 - ly, x1 + w, y2 - w, argb)
        Render2D.fill(context, x2 - w, y2 - ly, x2, y2 - w, argb)
    }

    private fun health(
        context: GuiGraphicsExtractor,
        entity: LivingEntity,
    ) {
        val max = entity.maxHealth
        if (max <= 0f) return
        val x2 = bounds[0] - BAR_GAP
        val x1 = x2 - BAR_WIDTH
        val y1 = bounds[1]
        val y2 = bounds[3]
        val height = y2 - y1
        val healthShare = (entity.health / max).coerceIn(0f, 1f)
        val absorbShare = (entity.absorptionAmount / max).coerceIn(0f, 1f - healthShare)

        Render2D.fill(context, x1 - 1f, y1 - 1f, x2 + 1f, y2 + 1f, OUTLINE)
        val healthTop = y2 - height * healthShare
        Render2D.fill(context, x1, healthTop, x2, y2, Render2D.lerpArgb(HEALTH_LOW, HEALTH_HIGH, healthShare))
        if (absorbShare > 0f) Render2D.fill(context, x1, healthTop - height * absorbShare, x2, healthTop, ABSORPTION)
    }

    override fun onEnable() {
        appear.clear()

        onEvent<RenderHudEvent> { event ->
            draw2D(event.context)
            drawItemNames(event.context)
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            val mode = effectiveMode()
            if (mode != MODE_BOX && mode != MODE_BOTH) return@onEvent
            val world = mc.level ?: return@onEvent
            val self = mc.player ?: return@onEvent

            val camera = event.ctx.gameRenderer().mainCamera()
            val camPos = camera.position()
            val tickDelta = Minecraft.getInstance().deltaTracker.getGameTimeDeltaPartialTick(true)
            val inFirstPerson = mc.options.cameraType.isFirstPerson
            val maxDistSq = (range.value.toDouble() * range.value.toDouble())

            event.ctx.draw {
                appear.beginFrame()
                for (entity in world.entitiesForRendering()) {
                    if (entity.distanceToSqr(camPos) > maxDistSq) continue

                    val color = colorFor(entity, self, inFirstPerson) ?: continue

                    val box = entity.boundingBox.move(entity.getPosition(tickDelta).subtract(entity.position()))
                    if (!FrustumState.isVisible(box)) continue

                    val strength = color.a / 255f
                    val factor = appear.present(entity.id.toLong(), box, color.rgb, strength)
                    BoxStyle.draw(this, box.scaleAround(factor), color.rgb, strength * factor)
                }
                appear.drawLeaving { leaving, rgb, strength -> BoxStyle.draw(this, leaving, rgb, strength) }
            }
        }
    }

    companion object {
        /** Whether anything submits the first-person hand into the mask on this version. */
        private const val HAND_MASK = true

        const val PAGE_TARGETS = "Targets"
        const val PAGE_LOOK = "Look"
        const val PAGE_COLORS = "Colors"
        const val PAGE_ITEM_NAMES = "Item Names"

        private val MODES = listOf("Shader", "Box", "Glow", "Both", "2D")
        private const val MODE_SHADER = 0
        private const val MODE_BOX = 1
        private const val MODE_GLOW = 2
        private const val MODE_BOTH = 3
        private const val MODE_2D = 4

        private val BOX_STYLES = listOf("Full", "Corners")
        private const val BOX_FULL = 0

        /** Share of each side a corner bracket covers. */
        private const val CORNER_SHARE = 0.25f
        private const val BAR_WIDTH = 2f
        private const val BAR_GAP = 3f
        private const val OUTLINE = 0xB4000000.toInt()
        private const val HEALTH_LOW = 0xFFFF4040.toInt()
        private const val HEALTH_HIGH = 0xFF40FF60.toInt()
        private const val ABSORPTION = 0xFFFFC832.toInt()

        private val TARGETS = listOf("Groups", "List")
        private const val TARGETS_GROUPS = 0
        private const val TARGETS_LIST = 1

        private val DEPTHS = listOf("Through Walls", "Visible Only")
        private const val DEPTH_THROUGH = 0
        private const val DEPTH_VISIBLE = 1
    }
}
