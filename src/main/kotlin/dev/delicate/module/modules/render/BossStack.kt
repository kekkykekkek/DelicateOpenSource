package dev.delicate.module.modules.render

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.LerpingBossEvent
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.util.Mth
import net.minecraft.world.BossEvent

/** Tidies the boss bars. */
class BossStack :
    Module(
        name = "BossStack",
        description = "Stacks repeated boss bars into one with a count, and shrinks or trims them",
        category = Category.RENDER,
    ) {
    private val stack = bool("Stack", "Draw bars with the same name once, with a count", true)
    private val showCount = bool("Count", "Show how many bars a stacked one stands for", true).visibleWhen { stack.value }
    private val hideBars = bool("Hide Bars", "Only show the names", false)
    private val hideNames = bool("Hide Names", "Only show the bars", false)
    private val scale = float("Scale", "Size of the bars", 1f, 0.5f, 1.5f)
    private val spacing = int("Spacing", "Pixels between bars. Vanilla is 19", 19, 8, 30)
    private val maxBars = int("Max Bars", "Most bars to draw. Vanilla stops a third of the way down", 6, 1, 20)

    private class Entry(
        val event: LerpingBossEvent,
        var count: Int,
    )

    private val entries = LinkedHashMap<String, Entry>()

    /** Draws [events] in place of vanilla's overlay. */
    fun draw(
        graphics: GuiGraphicsExtractor,
        events: Collection<LerpingBossEvent>,
    ) {
        if (events.isEmpty()) return

        entries.clear()
        for (event in events) {
            // Keyed by name alone when stacking; by identity otherwise so each bar keeps its row.
            val key = if (stack.value) event.name.string else event.id.toString()
            val existing = entries[key]
            if (existing != null) existing.count++ else entries[key] = Entry(event, 1)
        }

        graphics.nextStratum()
        val font = mc.font
        val factor = scale.value
        val centre = graphics.guiWidth() / 2f

        val pose = graphics.pose()
        pose.pushMatrix()
        pose.translate(centre, 0f)
        pose.scale(factor, factor)

        var y = FIRST_BAR_Y
        var drawn = 0
        for (entry in entries.values) {
            if (drawn >= maxBars.value) break
            val event = entry.event

            if (!hideBars.value) drawBar(graphics, -BAR_WIDTH / 2, y, event)

            if (!hideNames.value) {
                val name =
                    if (stack.value && showCount.value && entry.count > 1) {
                        event.name.copy().append(Component.literal(" x${entry.count}").withStyle(ChatFormatting.GRAY))
                    } else {
                        event.name
                    }
                val width = font.width(name)
                graphics.text(font, name, -width / 2, y - NAME_OFFSET, -1)
            }

            y += if (hideBars.value) NAME_OFFSET + 2 else spacing.value
            drawn++
        }

        pose.popMatrix()
    }

    private fun drawBar(
        graphics: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        event: BossEvent,
    ) {
        layer(graphics, x, y, event, BAR_WIDTH, BACKGROUND, NOTCHED_BACKGROUND)
        val width = Mth.lerpDiscrete(event.progress, 0, BAR_WIDTH)
        if (width > 0) layer(graphics, x, y, event, width, PROGRESS, NOTCHED_PROGRESS)
    }

    /** One layer of a bar, as vanilla draws it: the colour, then the notches over it. */
    private fun layer(
        graphics: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        event: BossEvent,
        width: Int,
        sprites: List<Identifier>,
        notched: List<Identifier>,
    ) {
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, sprites[event.color.ordinal], BAR_WIDTH, BAR_HEIGHT, 0, 0, x, y, width, BAR_HEIGHT)
        if (event.overlay != BossEvent.BossBarOverlay.PROGRESS) {
            graphics.blitSprite(
                RenderPipelines.GUI_TEXTURED,
                notched[event.overlay.ordinal - 1],
                BAR_WIDTH,
                BAR_HEIGHT,
                0,
                0,
                x,
                y,
                width,
                BAR_HEIGHT,
            )
        }
    }

    private companion object {
        const val BAR_WIDTH = 182
        const val BAR_HEIGHT = 5
        const val FIRST_BAR_Y = 12
        const val NAME_OFFSET = 9

        // In BossBarColor and BossBarOverlay order, as vanilla indexes them.
        val COLORS = listOf("pink", "blue", "red", "green", "yellow", "purple", "white")
        val NOTCHES = listOf("notched_6", "notched_10", "notched_12", "notched_20")

        val BACKGROUND = COLORS.map { Identifier.withDefaultNamespace("boss_bar/${it}_background") }
        val PROGRESS = COLORS.map { Identifier.withDefaultNamespace("boss_bar/${it}_progress") }
        val NOTCHED_BACKGROUND = NOTCHES.map { Identifier.withDefaultNamespace("boss_bar/${it}_background") }
        val NOTCHED_PROGRESS = NOTCHES.map { Identifier.withDefaultNamespace("boss_bar/${it}_progress") }
    }
}
