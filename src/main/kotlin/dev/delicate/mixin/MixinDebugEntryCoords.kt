package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.StreamerMode
import net.minecraft.client.gui.components.debug.DebugEntryChunkGeneration
import net.minecraft.client.gui.components.debug.DebugEntryLookingAtBlock
import net.minecraft.client.gui.components.debug.DebugEntryLookingAtFluid
import net.minecraft.client.gui.components.debug.DebugEntryPosition
import net.minecraft.client.gui.components.debug.DebugEntrySectionPosition
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** The F3 lines that give away where you are, left out while StreamerMode hides them. */
@Mixin(
    DebugEntryPosition::class,
    DebugEntrySectionPosition::class,
    DebugEntryLookingAtBlock::class,
    DebugEntryLookingAtFluid::class,
    DebugEntryChunkGeneration::class,
)
abstract class MixinDebugEntryCoords {
    @Inject(method = ["display"], at = [At("HEAD")], cancellable = true)
    private fun onDisplay(ci: CallbackInfo) {
        if (ModuleManager.get<StreamerMode>()?.guarded { it.hidesDebug() } == true) ci.cancel()
    }
}
