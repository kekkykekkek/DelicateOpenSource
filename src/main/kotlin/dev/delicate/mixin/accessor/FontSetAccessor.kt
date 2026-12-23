package dev.delicate.mixin.accessor

import com.mojang.blaze3d.font.GlyphProvider
import net.minecraft.client.gui.font.FontSet
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

/** Every provider a font set was built from, in priority order, filters included. */
@Mixin(FontSet::class)
interface FontSetAccessor {
    @Accessor("allProviders")
    fun delicateAllProviders(): List<GlyphProvider.Conditional>
}
