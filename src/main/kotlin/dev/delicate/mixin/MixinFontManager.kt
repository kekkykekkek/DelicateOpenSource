package dev.delicate.mixin

import dev.delicate.gui.font.SharpFonts
import net.minecraft.client.gui.font.FontManager
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** A resource reload rebuilds every font from its JSON, so Delicate's are put back at the screen's resolution. */
@Mixin(FontManager::class)
class MixinFontManager {
    @Inject(method = ["apply"], at = [At("TAIL")])
    private fun delicateSharpenFonts(ci: CallbackInfo) {
        SharpFonts.onFontsReloaded(this as Any as FontManager)
    }
}
