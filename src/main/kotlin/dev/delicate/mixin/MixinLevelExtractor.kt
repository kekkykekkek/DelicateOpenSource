package dev.delicate.mixin

import dev.delicate.gui.font.SharpFonts
import net.minecraft.client.renderer.extract.LevelExtractor
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Signs and name tags are laid out while the world is extracted; they keep Minecraft's font. */
@Mixin(LevelExtractor::class)
abstract class MixinLevelExtractor {
    @Inject(method = ["extract"], at = [At("HEAD")])
    private fun delicateWorldTextStart(ci: CallbackInfo) {
        SharpFonts.worldPass = true
    }

    @Inject(method = ["extract"], at = [At("RETURN")])
    private fun delicateWorldTextEnd(ci: CallbackInfo) {
        SharpFonts.worldPass = false
    }
}
