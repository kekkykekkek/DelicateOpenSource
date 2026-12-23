package dev.delicate.mixin

import dev.delicate.event.EventBus
import dev.delicate.event.events.ChatMessageEvent
import dev.delicate.mixin.accessor.ChatComponentAccessor
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.misc.BetterChat
import dev.delicate.module.modules.misc.ChatFilter
import dev.delicate.module.modules.misc.PMSound
import dev.delicate.module.modules.render.NameProtect
import dev.delicate.module.modules.render.StreamerMode
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.components.ChatComponent
import net.minecraft.network.chat.Component
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Constant
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyConstant
import org.spongepowered.asm.mixin.injection.ModifyVariable
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Every line that reaches the chat box comes through here, whatever sent it. */
@Mixin(ChatComponent::class)
abstract class MixinChatComponent {
    @ModifyVariable(
        method = [
            "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;" +
                "Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V",
        ],
        at = [At("HEAD")],
        argsOnly = true,
        ordinal = 0,
    )
    private fun onAddMessage(message: Component): Component {
        EventBus.post(ChatMessageEvent(message))
        var out = message

        ModuleManager.get<PMSound>()?.guarded { it.heard(message) }

        val filter = ModuleManager.get<ChatFilter>()

        @Suppress("CAST_NEVER_SUCCEEDS")
        val history = (this as ChatComponentAccessor).delicateAllMessages()
        val count = filter?.guarded { it.fold(message, history) } ?: 1

        val protect = ModuleManager.get<NameProtect>()
        if (protect != null && protect.chat.value) protect.guarded { if (it.active()) out = it.protect(out) }
        ModuleManager.get<StreamerMode>()?.guarded { out = it.mask(out) }

        val chat = ModuleManager.get<BetterChat>()
        if (chat != null && chat.enabled) chat.guarded { out = it.decorate(out, message) }

        if (count > 1) out = Component.empty().append(out).append(Component.literal(" (x$count)").withStyle(ChatFormatting.GRAY))
        filter?.guarded { it.remember(out, message, count) }
        return out
    }

    /** After a fold took a line out of the history, the wrapped lines still show it until rebuilt. */
    @Inject(
        method = [
            "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;" +
                "Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V",
        ],
        at = [At("RETURN")],
    )
    private fun afterAddMessage(ci: CallbackInfo) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        if (ModuleManager.get<ChatFilter>()?.guarded { it.takeRefresh() } == true) (this as ChatComponentAccessor).delicateRefreshTrimmed()
    }

    // Lifts vanilla's inlined 100-line history limit.
    @ModifyConstant(
        method = ["addMessageToQueue", "addMessageToDisplayQueue", "addRecentChat"],
        constant = [Constant(intValue = 100)],
    )
    private fun historyLimit(original: Int): Int {
        val chat = ModuleManager.get<BetterChat>() ?: return original
        if (!chat.enabled) return original
        return chat.history.value
    }
}
