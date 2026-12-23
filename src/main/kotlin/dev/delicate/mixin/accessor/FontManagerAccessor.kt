package dev.delicate.mixin.accessor

import com.mojang.blaze3d.font.GlyphProvider
import net.minecraft.client.gui.font.FontManager
import net.minecraft.client.gui.font.FontSet
import net.minecraft.resources.Identifier
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

/** The loaded font sets, and the providers the manager closes on its next reload; see [dev.delicate.gui.font.SharpFonts]. */
@Mixin(FontManager::class)
interface FontManagerAccessor {
    @Accessor("fontSets")
    fun delicateFontSets(): Map<Identifier, FontSet>

    @Accessor("providersToClose")
    fun delicateProvidersToClose(): MutableList<GlyphProvider>
}
