package dev.delicate.render

import dev.delicate.event.EventBus
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.render.gpu.EspPipelines
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents

object WorldRenderDispatcher {
    fun init() {
        EspPipelines.init()
        ShaderCompat.init()
        // 1.21.11 has no COLLECT_SUBMITS; BEFORE_DEBUG_RENDER fires while the frame is still being collected,
        // before the main pass draws the level's submits, which is the same moment.
        WorldRenderEvents.BEFORE_DEBUG_RENDER.register { frameCtx ->
            ColorSync.beginFrame()
            DrawScope.beginFrame()
            // Under a shader pack the modules' submits are collected and drawn over the pack's finished frame.
            val ctx = ShaderCompat.context(frameCtx)
            EventBus.post(RenderWorldEvent(ctx, RenderPhase.AFTER_ENTITIES))
            EventBus.post(RenderWorldEvent(ctx, RenderPhase.END_MAIN))
        }
    }
}

enum class RenderPhase { END_MAIN, AFTER_ENTITIES }
