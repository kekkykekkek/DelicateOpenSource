package dev.delicate.mixin

import dev.delicate.render.effect.EntityMask
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** The level's solid features are about to draw over opaque terrain; see [EntityMask.beforeSolidFeatures]. */
@Mixin(targets = ["net.minecraft.client.renderer.feature.FeatureRenderDispatcher\$PreparedFrame"])
abstract class MixinPreparedFrame {
    // Optional: without it ESP's Visible Only has no terrain depth and shows everything.
    @Inject(method = ["executeSolid"], at = [At("HEAD")], require = 0)
    @Suppress("UNUSED")
    private fun onExecuteSolid(ci: CallbackInfo) {
        EntityMask.beforeSolidFeatures()
    }
}
