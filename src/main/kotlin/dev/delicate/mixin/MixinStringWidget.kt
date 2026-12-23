package dev.delicate.mixin

import dev.delicate.ui.skin.WidgetSkin
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.components.StringWidget
import net.minecraft.network.chat.Component
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyVariable
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Screen titles and section headings in the client's font, matching the widgets. */
@Mixin(StringWidget::class)
abstract class MixinStringWidget {
    @Inject(
        method = ["<init>(IIIILnet/minecraft/network/chat/Component;Lnet/minecraft/client/gui/Font;)V"],
        at = [At("TAIL")],
    )
    private fun delicateFont(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        message: Component,
        font: Font,
        ci: CallbackInfo,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        ((this as Any) as StringWidget).setMessage(message)
    }

    /** The one constructor that sizes the widget to its text; measure it again in the new font. */
    @Inject(
        method = ["<init>(Lnet/minecraft/network/chat/Component;Lnet/minecraft/client/gui/Font;)V"],
        at = [At("TAIL")],
    )
    private fun fitWidth(
        message: Component,
        font: Font,
        ci: CallbackInfo,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val self = (this as Any) as StringWidget
        self.width = font.width(self.message.visualOrderText)
    }

    @ModifyVariable(
        method = ["setMessage"],
        at = [At("HEAD")],
        argsOnly = true,
    )
    private fun wrapMessage(message: Component): Component = WidgetSkin.label(message)
}
