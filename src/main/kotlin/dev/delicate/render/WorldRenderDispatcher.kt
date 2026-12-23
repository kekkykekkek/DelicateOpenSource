package dev.delicate.render

import dev.delicate.event.EventBus
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.render.gpu.EspPipelines
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents

object WorldRenderDispatcher {
    fun init() {
        EspPipelines.init()
        ShaderCompat.init()
        LevelRenderEvents.COLLECT_SUBMITS.register { frameCtx ->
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
