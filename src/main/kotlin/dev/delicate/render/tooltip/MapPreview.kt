package dev.delicate.render.tooltip

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.state.MapRenderState
import net.minecraft.resources.Identifier
import net.minecraft.world.inventory.tooltip.TooltipComponent
import net.minecraft.world.item.MapItem
import net.minecraft.world.level.saveddata.maps.MapId
import kotlin.math.roundToInt

/** A filled map drawn in its tooltip, markers included, on the paper background. */
class MapPreview(
    private val mapId: MapId,
    private val scale: Float,
) : TooltipComponent,
    ClientTooltipComponent {
    private val renderState = MapRenderState()

    private val size get() = (PAPER * scale).roundToInt()

    private fun loaded() = Minecraft.getInstance().level?.let { MapItem.getSavedData(mapId, it) } != null

    override fun getHeight(font: Font): Int = if (loaded()) size + BOTTOM_GAP else font.lineHeight + BOTTOM_GAP

    override fun getWidth(font: Font): Int = if (loaded()) size else font.width(NOT_LOADED)

    override fun extractText(
        graphics: GuiGraphicsExtractor,
        font: Font,
        x: Int,
        y: Int,
    ) {
        if (!loaded()) graphics.text(font, NOT_LOADED, x, y, NOT_LOADED_COLOR)
    }

    override fun extractImage(
        font: Font,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        graphics: GuiGraphicsExtractor,
    ) {
        val mc = Minecraft.getInstance()
        val level = mc.level ?: return
        val data = MapItem.getSavedData(mapId, level) ?: return

        val side = size
        graphics.blit(RenderPipelines.GUI_TEXTURED, BACKGROUND, x, y, 0f, 0f, side, side, side, side)

        mc.mapRenderer.extractRenderState(mapId, data, renderState)

        // The paper is 144 wide around the 128-pixel map, so the map sits 8 in.
        val pose = graphics.pose()
        pose.pushMatrix()
        pose.translate(x.toFloat(), y.toFloat())
        pose.scale(scale, scale)
        pose.translate(MARGIN, MARGIN)
        graphics.map(renderState)
        pose.popMatrix()
    }

    private companion object {
        val BACKGROUND: Identifier = Identifier.withDefaultNamespace("textures/map/map_background.png")
        const val PAPER = 144f
        const val MARGIN = 8f
        const val BOTTOM_GAP = 2
        const val NOT_LOADED = "Map not loaded yet"
        const val NOT_LOADED_COLOR = 0xFFAAAAAA.toInt()
    }
}
