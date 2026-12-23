package dev.delicate.mixin.accessor

import net.minecraft.client.gui.components.CommandSuggestions
import net.minecraft.client.gui.screens.Screen
import net.minecraft.util.FormattedCharSequence
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

/** Where vanilla's command usage hint is drawn, so it can be drawn as one card. */
@Mixin(CommandSuggestions::class)
interface CommandSuggestionsAccessor {
    @Accessor("commandUsage")
    fun delicateUsage(): List<FormattedCharSequence>

    @Accessor("commandUsagePosition")
    fun delicateUsageX(): Int

    @Accessor("commandUsageWidth")
    fun delicateUsageWidth(): Int

    @Accessor("anchorToBottom")
    fun delicateAnchorToBottom(): Boolean

    @Accessor("screen")
    fun delicateScreen(): Screen
}
