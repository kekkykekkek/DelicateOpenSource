package dev.delicate.mixin

import dev.delicate.gui.font.SharpFonts
import net.minecraft.network.chat.FontDescription
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.ModifyVariable

/** Every letter Minecraft lays out asks here for its font; with Font Everywhere on, its default is read as Delicate's. */
@Mixin(targets = ["net.minecraft.client.gui.font.FontManager\$CachedFontProvider"])
abstract class MixinFontProviderRedirect {
    @ModifyVariable(method = ["glyphs"], at = [At("HEAD")], argsOnly = true)
    private fun delicateFont(font: FontDescription): FontDescription = SharpFonts.resolve(font)
}
