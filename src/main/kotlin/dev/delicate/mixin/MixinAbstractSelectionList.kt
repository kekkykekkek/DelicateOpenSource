package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.ui.skin.WidgetSkin
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractSelectionList
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At

/**
 * A list's chosen row in Delicate's style. Vanilla draws a white box with a black one inside; the first becomes our
 * selection, the second nothing.
 */
@Mixin(AbstractSelectionList::class)
abstract class MixinAbstractSelectionList {
    @WrapOperation(
        method = ["extractSelection"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fill(IIIII)V", ordinal = 0)],
    )
    private fun delicateSelection(
        graphics: GuiGraphicsExtractor,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        outlineColor: Int,
        original: Operation<Void>,
    ) {
        // White while the list has focus, grey otherwise.
        WidgetSkin.drawSelection(graphics, x0, y0, x1, y1, outlineColor == -1)
    }

    @WrapOperation(
        method = ["extractSelection"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fill(IIIII)V", ordinal = 1)],
    )
    private fun delicateNoInnerBox(
        graphics: GuiGraphicsExtractor,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        color: Int,
        original: Operation<Void>,
    ) {
    }
}
