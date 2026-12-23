package dev.delicate.mixin.accessor

import net.minecraft.client.gui.components.ChatComponent
import net.minecraft.client.multiplayer.chat.GuiMessage
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import org.spongepowered.asm.mixin.gen.Invoker

@Mixin(ChatComponent::class)
interface ChatComponentAccessor {
    /** Every message in the history, newest first. */
    @Accessor("allMessages")
    fun delicateAllMessages(): MutableList<GuiMessage>

    /** Rebuilds the wrapped lines the chat box draws from [delicateAllMessages]. */
    @Invoker("refreshTrimmedMessages")
    fun delicateRefreshTrimmed()
}
