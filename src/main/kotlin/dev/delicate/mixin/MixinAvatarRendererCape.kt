package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.client.Cape
import net.minecraft.client.renderer.entity.player.AvatarRenderer
import net.minecraft.client.renderer.entity.state.AvatarRenderState
import net.minecraft.world.entity.Avatar
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(AvatarRenderer::class)
abstract class MixinAvatarRendererCape {
    /** Injected at the tail so the cape swap lands after vanilla has filled in the skin and the cape's flap/lean. */
    @Inject(
        method = ["extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V"],
        at = [At("TAIL")],
    )
    private fun onExtractRenderState(
        entity: Avatar,
        state: AvatarRenderState,
        tickDelta: Float,
        ci: CallbackInfo,
    ) {
        val cape = ModuleManager.get<Cape>() ?: return
        if (cape.enabled) cape.guarded { it.apply(entity, state) }
    }
}
