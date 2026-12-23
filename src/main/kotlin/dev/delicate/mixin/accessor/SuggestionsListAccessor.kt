package dev.delicate.mixin.accessor

import net.minecraft.client.renderer.Rect2i
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

/** Where vanilla's command suggestion list sits and which row is chosen. */
@Mixin(targets = ["net.minecraft.client.gui.components.CommandSuggestions\$SuggestionsList"])
interface SuggestionsListAccessor {
    @Accessor("rect")
    fun delicateRect(): Rect2i

    @Accessor("offset")
    fun delicateOffset(): Int

    @Accessor("current")
    fun delicateCurrent(): Int
}
