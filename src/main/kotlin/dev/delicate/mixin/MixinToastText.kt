package dev.delicate.mixin

import dev.delicate.ui.skin.WidgetSkin
import net.minecraft.client.gui.components.toasts.RecipeToast
import net.minecraft.client.gui.components.toasts.TutorialToast
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.ModifyArg

/** The recipe and tutorial toasts print dark text for vanilla's light cards; on Delicate's dark ones it is made light. */
@Mixin(RecipeToast::class, TutorialToast::class)
abstract class MixinToastText {
    @ModifyArg(
        method = ["extractRenderState"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIIZ)V",
            ),
        ],
        index = 4,
        require = 0,
    )
    private fun delicateLightText(color: Int): Int = WidgetSkin.toastText(color)

    @ModifyArg(
        method = ["extractRenderState"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/util/FormattedCharSequence;IIIZ)V",
            ),
        ],
        index = 4,
        require = 0,
    )
    private fun delicateLightLines(color: Int): Int = WidgetSkin.toastText(color)

    /** The tutorial toast bakes its purple title into the text's style, which outranks the colour it is drawn with. */
    @ModifyArg(
        method = ["<init>"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/network/chat/MutableComponent;withColor(I)Lnet/minecraft/network/chat/MutableComponent;",
            ),
        ],
        require = 0,
    )
    private fun delicateLightTitle(color: Int): Int = WidgetSkin.toastText(color) and 0xFFFFFF
}
