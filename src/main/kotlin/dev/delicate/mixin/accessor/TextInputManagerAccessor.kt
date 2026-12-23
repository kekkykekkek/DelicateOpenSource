package dev.delicate.mixin.accessor

import com.mojang.blaze3d.platform.TextInputManager
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(TextInputManager::class)
interface TextInputManagerAccessor {
    // True while any text field has the keyboard.
    @Accessor("textInputEnabled")
    fun delicateTextInputEnabled(): Boolean
}
