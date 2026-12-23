package dev.delicate.mixin.accessor

import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Mutable
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(Screen::class)
interface ScreenAccessor {
    /** The heading a screen draws, such as the death screen's "You Died!". Final in vanilla, hence [Mutable]. */
    @Mutable
    @Accessor("title")
    fun delicateSetTitle(title: Component)
}
