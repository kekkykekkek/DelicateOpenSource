package dev.delicate.module.modules.render

import dev.delicate.event.events.TotemPopEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.ColorSource
import dev.delicate.render.effect.ChamsGhost
import dev.delicate.render.effect.ChamsLook
import dev.delicate.render.effect.ChamsRenderer
import dev.delicate.render.effect.ChamsStyle
import dev.delicate.render.effect.EntityMask
import dev.delicate.render.effect.ShaderLook
import dev.delicate.render.effect.SilhouetteRenderer
import dev.delicate.render.effect.SilhouetteStyle
import dev.delicate.render.gpu.GpuFrame
import dev.delicate.util.input.Keys
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.animal.Animal
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.entity.player.Player
import kotlin.math.sqrt

class Chams :
    Module(
        name = "Chams",
        description = "Recolours players, crystals and mobs, filled or outlined, through walls if you like",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val page = enum("Page", PAGES, 0, "Which group of settings to show")

    // ---- Look ----
    val render =
        enum("Render", RENDERS, RENDER_SHADER, "Shader: a glowing outline and tint around the model on screen. Model: recolours the model itself")
            .on(PAGE_LOOK)
    private val isShader get() = render.value == RENDER_SHADER

    val shaderLook = ShaderLook(this, page, PAGE_LOOK, shown = { isShader })

    val mode = enum("Mode", MODES, BASE_SHADED, "Flat colour, colour with the model's shading, or the real texture tinted").on(PAGE_LOOK) { !isShader }
    val hidden = enum("Hidden", HIDDEN_MODES, HIDDEN_SAME, "What shows through walls: nothing, the same colours, or the hidden colour. Shader: Off shows only what you can see").on(PAGE_LOOK)
    val culling = bool("Culling", "Skip back faces, so a model's far side doesn't show through its front", true).on(PAGE_LOOK) { !isShader }
    val blend = bool("Blend", "Add light instead of covering what is behind: a glowing look", false).on(PAGE_LOOK) { !isShader }
    val opacity = int("Opacity", "Opacity of the chams", default = 140, min = 20, max = 255).on(PAGE_LOOK) { !isShader }
    val lineWidth = int("Line Width", "Width of Line chams, in pixels", 1, 1, 4).on(PAGE_LOOK) { !isShader }
    val fade = bool("Fade", "Thin the chams out as things come close to you, so they don't cover what you are fighting", false).on(PAGE_LOOK) { !isShader }
    val fadeRadius =
        int("Fade Radius", "Fading starts this far out, as a share of the range, in percent", 50, 5, 100).on(PAGE_LOOK) { !isShader && fade.value }

    // ---- Effects ----
    val rim = bool("Rim", "Light the edges that turn away from you", true).on(PAGE_EFFECTS) { !isShader }
    val rimStrength = float("Rim Strength", "How bright the rim gets", 0.6f, 0.05f, 1f).on(PAGE_EFFECTS) { !isShader && rim.value }
    val rimSharpness = int("Rim Sharpness", "Higher keeps the rim to the very edge", 2, 1, 16).on(PAGE_EFFECTS) { !isShader && rim.value }
    val shine = bool("Shine", "A band of light sweeping across", true).on(PAGE_EFFECTS) { !isShader }
    val shineStrength = float("Shine Strength", "Brightness of the band", 0.45f, 0.05f, 1f).on(PAGE_EFFECTS) { !isShader && shine.value }
    val shineSpeed = float("Shine Speed", "Sweeps per second", 0.5f, 0.1f, 3f).on(PAGE_EFFECTS) { !isShader && shine.value }
    val shineWidth = float("Shine Width", "Width of the band", 0.08f, 0.02f, 0.6f).on(PAGE_EFFECTS) { !isShader && shine.value }
    val pattern =
        enum(
            "Pattern",
            PATTERNS,
            0,
            "Overlay pattern. Glass clears each face's middle and lights its edges, so every part of the model reads " +
                "as a lit glass block; best with Both, where the lines turn a lighter tint with a soft halo",
        ).on(PAGE_EFFECTS) { !isShader }
    val hologram = bool("Hologram", "See-through middle, solid edges", false).on(PAGE_EFFECTS) { !isShader }
    val core = float("Core", "How solid the middle stays", 0.35f, 0f, 1f).on(PAGE_EFFECTS) { !isShader && hologram.value }
    val pulse = bool("Pulse", "Breathe the rim and opacity", true).on(PAGE_EFFECTS) { !isShader }
    val pulseSpeed = float("Pulse Speed", "Breaths per second", 1.2f, 0.5f, 7.5f).on(PAGE_EFFECTS) { !isShader && pulse.value }
    val rainbow = bool("Rainbow", "Cycle the colour over time and height", false).on(PAGE_EFFECTS) { !isShader }
    val rainbowSpeed = float("Rainbow Speed", "Cycles per second", 0.3f, 0.1f, 1.5f).on(PAGE_EFFECTS) { !isShader && rainbow.value }

    val crystalShaderLook =
        ShaderLook(
            this,
            page,
            PAGE_CRYSTALS,
            prefix = "Crystal ",
            defaults = ShaderLook.Defaults(fillOpacity = 60, glowRadius = 10f, glowStrength = 0.7f, innerStrength = 0.5f),
            shown = { isShader },
        )

    // ---- Targets ----
    private val targets = enum("Targets", TARGETS, TARGETS_GROUPS, "Pick by group, or tick exact entity types in a list").on(PAGE_TARGETS)
    private val isList get() = targets.value == TARGETS_LIST

    val players = enum("Players", STYLES, STYLE_FILL, "How other players are drawn").on(PAGE_TARGETS)
    val self = enum("Self", STYLES, STYLE_FILL, "How you are drawn in third person; HandChams covers first person").on(PAGE_TARGETS)
    val crystals = enum("Crystals", STYLES, STYLE_FILL, "How end crystals are drawn").on(PAGE_TARGETS)
    val hostiles = enum("Hostiles", STYLES, STYLE_OFF, "How hostile mobs are drawn; in List mode, everything that isn't a player or crystal").on(PAGE_TARGETS)
    val animals = enum("Animals", STYLES, STYLE_OFF, "How animals are drawn").on(PAGE_TARGETS) { !isList }
    private val entityList =
        entities("Entities", "Entity types to apply chams to; anything not a player or crystal is drawn as Hostiles", setOf("minecraft:player", "minecraft:end_crystal"))
            .on(PAGE_TARGETS) { isList }
    val pop = enum("Pop", STYLES, STYLE_OFF, "When a player pops a totem, leave their pose behind rising and fading, drawn this way").on(PAGE_TARGETS)
    val popTime = float("Pop Time", "Seconds a pop ghost lasts", 1.5f, 0.3f, 4f).on(PAGE_TARGETS) { pop.value != STYLE_OFF }

    // ---- Ranges ----
    val playerRange = int("Players Range", "Max distance for players", default = 128, min = 8, max = 512).on(PAGE_RANGES)
    val crystalRange = int("Crystals Range", "Max distance for end crystals", default = 128, min = 8, max = 512).on(PAGE_RANGES)
    val otherRange = int("Others Range", "Max distance for everything else", default = 64, min = 8, max = 512).on(PAGE_RANGES)

    // ---- Colors ----
    val friends = bool("Friends", "Draw friends in Friend Color", true).on(PAGE_COLORS)
    val playerColor = color("Player Color", default = ModColor(r = 255, g = 80, b = 80, a = 255)).on(PAGE_COLORS)
    val selfColor = color("Self Color", default = ModColor(r = 255, g = 120, b = 200, a = 255)).on(PAGE_COLORS) { self.value != STYLE_OFF }
    val friendColor = color("Friend Color", default = ModColor(r = 80, g = 255, b = 120, a = 255), sync = ColorSource.FRIEND).on(PAGE_COLORS) { friends.value }
    val enemies = bool("Enemies", "Draw enemies in Enemy Color", true).on(PAGE_COLORS)
    val enemyColor = color("Enemy Color", default = ModColor(r = 255, g = 110, b = 20, a = 255), sync = ColorSource.ENEMY).on(PAGE_COLORS) { enemies.value }
    val crystalColor = color("Crystal Color", default = ModColor(r = 80, g = 220, b = 255, a = 255)).on(PAGE_COLORS)
    val mobColor = color("Mob Color", default = ModColor(r = 255, g = 170, b = 0, a = 255)).on(PAGE_COLORS)
    val animalColor = color("Animal Color", default = ModColor(r = 120, g = 255, b = 200, a = 255)).on(PAGE_COLORS)
    val lineColor =
        color("Line Color", "Colour of Line chams", ModColor(255, 255, 255, 255))
            .on(PAGE_COLORS) { !isShader }
    val ownLineColors = bool("Own Line Colors", "Draw lines in each target's own colour rather than Line Color", false).on(PAGE_COLORS) { !isShader }
    val hiddenColor =
        color("Hidden Color", "Colour of everything behind walls", ModColor(r = 170, g = 90, b = 255, a = 255))
            .on(PAGE_COLORS) { !isShader && hidden.value == HIDDEN_CUSTOM }
    val rimColor = color("Rim Color", default = ModColor(255, 255, 255, 255)).on(PAGE_COLORS) { !isShader && rim.value }
    val popFill = color("Pop Fill", default = ModColor(255, 255, 255, 120)).on(PAGE_COLORS) { pop.value != STYLE_OFF }
    val popLine = color("Pop Line", default = ModColor(255, 255, 255, 255)).on(PAGE_COLORS) { pop.value != STYLE_OFF }

    private val shaderStyle = SilhouetteStyle()
    private val crystalStyle = SilhouetteStyle()

    private var refreshedFrame = -1L
    private var playerLook = ChamsLook(0, 0)
    private var selfLook = ChamsLook(0, 0)
    private var friendLook = ChamsLook(0, 0)
    private var enemyLook = ChamsLook(0, 0)
    private var crystalLook = ChamsLook(0, 0)
    private var mobLook = ChamsLook(0, 0)
    private var animalLook = ChamsLook(0, 0)

    /** Players who popped since the last extract, waiting for their render state to be kept as a ghost. */
    private val pendingPops = HashSet<Int>()

    override fun onEnable() {
        onEvent<TotemPopEvent> { event ->
            if (pop.value != STYLE_OFF) pendingPops += event.player.id
        }
    }

    override fun onDisable() {
        pendingPops.clear()
        ChamsRenderer.ghosts.clear()
    }

    /** Called as [entity]'s render state is built: attaches its chams and keeps a popped player's pose as a ghost. */
    fun decorate(
        entity: Entity,
        state: EntityRenderState,
    ) {
        if (!enabled) return
        if (isShader && SilhouetteRenderer.available) {
            val layer = if (entity is EndCrystal) EntityMask.CRYSTALS else EntityMask.CHAMS
            shaderColorFor(entity)?.let { state.setData(layer.key, it) }
        } else if (ChamsRenderer.available) {
            lookFor(entity)?.let { state.setData(ChamsRenderer.LOOK, it) }
        }
        if (!ChamsRenderer.available) return
        if (pendingPops.remove(entity.id)) {
            ChamsRenderer.ghostMs = (popTime.value * 1000f).toLong()
            ChamsRenderer.ghosts += ChamsGhost(state, System.currentTimeMillis(), popLook())
        }
    }

    private fun shaderColorFor(entity: Entity): Int? {
        if (!inRange(entity)) return null
        val color =
            when {
                entity == mc.player -> selfColor.value.takeIf { self.value != STYLE_OFF }

                isList && !entityList.has(entity.type) -> null

                entity is Player ->
                    when {
                        players.value == STYLE_OFF -> null
                        friends.value && FriendManager.isFriend(entity.uuid) -> friendColor.value
                        enemies.value && EnemyManager.isEnemy(entity.uuid) -> enemyColor.value
                        else -> playerColor.value
                    }

                entity is EndCrystal -> crystalColor.value.takeIf { crystals.value != STYLE_OFF }

                isList || entity is Monster -> mobColor.value.takeIf { hostiles.value != STYLE_OFF }

                entity is Animal -> animalColor.value.takeIf { animals.value != STYLE_OFF }

                else -> null
            } ?: return null
        return color.argb or OPAQUE
    }

    private fun inRange(entity: Entity): Boolean {
        val range =
            when (entity) {
                is Player -> playerRange.value
                is EndCrystal -> crystalRange.value
                else -> otherRange.value
            }.toDouble()
        return entity.distanceToSqr(mc.gameRenderer.mainCamera().position()) <= range * range
    }

    fun compositeShader() {
        val visibleOnly = enabled && isShader && hidden.value == HIDDEN_OFF
        EntityMask.wantTerrainDepth(EntityMask.CHAMS, visibleOnly)
        EntityMask.wantTerrainDepth(EntityMask.CRYSTALS, visibleOnly)
        // Requests above run even when off, so a disabled module withdraws them.
        if (!enabled || !isShader) return

        val style = shaderStyle
        shaderLook.applyTo(style)
        style.visibleOnly = visibleOnly
        SilhouetteRenderer.composite(style, EntityMask.CHAMS)

        val crystal = crystalStyle
        crystalShaderLook.applyTo(crystal)
        crystal.visibleOnly = visibleOnly
        SilhouetteRenderer.composite(crystal, EntityMask.CRYSTALS)
    }

    /** The chams [entity] gets this frame, or null for none. */
    private fun lookFor(entity: Entity): ChamsLook? {
        refresh()
        val camera = mc.gameRenderer.mainCamera().position()
        val distanceSq = entity.distanceToSqr(camera)
        val range =
            when (entity) {
                is Player -> playerRange.value
                is EndCrystal -> crystalRange.value
                else -> otherRange.value
            }.toDouble()
        if (distanceSq > range * range) return null

        val look = baseLook(entity) ?: return null
        if (!fade.value) return look
        val start = range * fadeRadius.value / 100.0
        val distance = sqrt(distanceSq)
        if (distance >= start) return look
        return faded(look, (distance / start).toFloat().coerceAtLeast(FADE_FLOOR))
    }

    private fun baseLook(entity: Entity): ChamsLook? {
        val look =
            when {
                entity == mc.player -> selfLook

                isList && !entityList.has(entity.type) -> return null

                entity is Player ->
                    when {
                        friends.value && FriendManager.isFriend(entity.uuid) -> friendLook
                        enemies.value && EnemyManager.isEnemy(entity.uuid) -> enemyLook
                        else -> playerLook
                    }

                entity is EndCrystal -> crystalLook

                isList -> mobLook

                entity is Monster -> mobLook

                entity is Animal -> animalLook

                else -> return null
            }
        return look.takeIf { it.fill || it.line }
    }

    /** Settings into the shared style and looks, once a frame. */
    private fun refresh() {
        val frame = GpuFrame.index
        if (frame == refreshedFrame) return
        refreshedFrame = frame

        val style = ChamsRenderer.style
        style.base = ChamsStyle.Base.entries[mode.value]
        style.throughWalls = hidden.value != HIDDEN_OFF
        style.cull = culling.value
        style.additive = blend.value
        style.lineWidth = lineWidth.value
        style.rimStrength = if (rim.value) rimStrength.value else 0f
        style.rimPower = rimSharpness.value
        style.rimColor = rimColor.value.rgb
        style.shineStrength = if (shine.value) shineStrength.value else 0f
        style.shineSpeed = shineSpeed.value
        style.shineWidth = shineWidth.value
        style.pattern = ChamsStyle.Pattern.entries[pattern.value]
        style.core = if (hologram.value) core.value else 1f
        style.pulse = pulse.value
        style.pulseSpeed = pulseSpeed.value
        style.rainbow = rainbow.value
        style.rainbowSpeed = rainbowSpeed.value

        playerLook = look(playerColor.value, players.value)
        selfLook = look(selfColor.value, self.value)
        friendLook = look(friendColor.value, players.value)
        enemyLook = look(enemyColor.value, players.value)
        crystalLook = look(crystalColor.value, crystals.value)
        mobLook = look(mobColor.value, hostiles.value)
        animalLook = look(animalColor.value, animals.value)
    }

    private fun look(
        color: ModColor,
        style: Int,
    ): ChamsLook {
        val visible = argb(color)
        val hiddenArgb = if (hidden.value == HIDDEN_CUSTOM) argb(hiddenColor.value) else visible
        val line = if (ownLineColors.value) argb(color) else argb(lineColor.value)
        val lineHidden = if (hidden.value == HIDDEN_CUSTOM) argb(hiddenColor.value) else line
        return ChamsLook(visible, hiddenArgb, line, lineHidden, style == STYLE_FILL || style == STYLE_BOTH, style == STYLE_LINE || style == STYLE_BOTH)
    }

    private fun popLook(): ChamsLook {
        val style = pop.value
        val fill = argb(popFill.value)
        val line = argb(popLine.value)
        return ChamsLook(fill, fill, line, line, style == STYLE_FILL || style == STYLE_BOTH, style == STYLE_LINE || style == STYLE_BOTH)
    }

    private fun faded(
        look: ChamsLook,
        left: Float,
    ): ChamsLook = ChamsLook(scale(look.visible, left), scale(look.hidden, left), scale(look.lineVisible, left), scale(look.lineHidden, left), look.fill, look.line)

    private fun scale(
        argb: Int,
        left: Float,
    ): Int = (((argb ushr 24) * left).toInt() shl 24) or (argb and 0xFFFFFF)

    /** The colour's own alpha scaled by the module opacity. */
    private fun argb(color: ModColor): Int {
        val alpha = color.a * opacity.value / 255
        return (alpha shl 24) or (color.rgb)
    }

    /** Shows this setting on [section] of the Page selector, and only while [extra] holds. */
    private fun <S : Setting<*>> S.on(
        section: String,
        extra: () -> Boolean = { true },
    ): S = visibleWhen { page.current == section && extra() }

    companion object {
        private const val PAGE_LOOK = "Look"
        private const val PAGE_EFFECTS = "Effects"
        private const val PAGE_TARGETS = "Targets"
        private const val PAGE_RANGES = "Ranges"
        private const val PAGE_COLORS = "Colors"
        private const val PAGE_CRYSTALS = "Crystals"
        private val PAGES = listOf(PAGE_LOOK, PAGE_EFFECTS, PAGE_CRYSTALS, PAGE_TARGETS, PAGE_RANGES, PAGE_COLORS)

        private val RENDERS = listOf("Shader", "Model")
        private const val RENDER_SHADER = 0

        private const val OPAQUE = 0xFF shl 24

        private val STYLES = listOf("Off", "Fill", "Line", "Both")
        private const val STYLE_OFF = 0
        private const val STYLE_FILL = 1
        private const val STYLE_LINE = 2
        private const val STYLE_BOTH = 3

        private val MODES = listOf("Flat", "Shaded", "Textured")
        private const val BASE_SHADED = 1

        private val HIDDEN_MODES = listOf("Off", "Same", "Custom")
        private const val HIDDEN_OFF = 0
        private const val HIDDEN_SAME = 1
        private const val HIDDEN_CUSTOM = 2

        private val PATTERNS = listOf("None", "Scanlines", "Grid", "Sparkle", "Glass")

        private val TARGETS = listOf("Groups", "List")
        private const val TARGETS_GROUPS = 0
        private const val TARGETS_LIST = 1

        /** The faintest a close target fades to, so it never vanishes outright. */
        private const val FADE_FLOOR = 0.15f
    }
}
