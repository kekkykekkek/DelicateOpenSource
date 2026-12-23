package dev.delicate.event.events

import dev.delicate.render.RenderPhase
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext
import net.minecraft.client.DeltaTracker
import net.minecraft.client.gui.GuiGraphics

class RenderWorldEvent(
    val ctx: WorldRenderContext,
    val phase: RenderPhase,
)

class RenderHudEvent(
    val context: GuiGraphics,
    val tickCounter: DeltaTracker,
)
