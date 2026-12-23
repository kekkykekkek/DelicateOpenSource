package dev.delicate.event.events

import dev.delicate.render.RenderPhase
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.DeltaTracker
import net.minecraft.client.gui.GuiGraphicsExtractor

class RenderWorldEvent(
    val ctx: LevelRenderContext,
    val phase: RenderPhase,
)

class RenderHudEvent(
    val context: GuiGraphicsExtractor,
    val tickCounter: DeltaTracker,
)
