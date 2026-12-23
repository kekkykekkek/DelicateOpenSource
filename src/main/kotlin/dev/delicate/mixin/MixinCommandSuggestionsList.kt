package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.gui.kit.Ui
import dev.delicate.mixin.accessor.SuggestionsListAccessor
import dev.delicate.render.Render2D
import dev.delicate.ui.skin.WidgetSkin
import net.minecraft.client.gui.GuiGraphicsExtractor
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyArg
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Vanilla's command suggestions (after a `/`) on a Delicate card, the chosen one on an accent wash, like the client's
 * own `.` suggestions.
 */
@Mixin(targets = ["net.minecraft.client.gui.components.CommandSuggestions\$SuggestionsList"])
abstract class MixinCommandSuggestionsList {
    @Inject(method = ["extractRenderState"], at = [At("HEAD")])
    private fun delicateCard(
        graphics: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        ci: CallbackInfo,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val self = (this as Any) as SuggestionsListAccessor
        val rect = self.delicateRect()
        val x1 = rect.x.toFloat()
        val y1 = rect.y.toFloat()
        val x2 = (rect.x + rect.width).toFloat()
        val y2 = (rect.y + rect.height).toFloat()
        // Over the chat lines drawn before it, not under them.
        graphics.nextStratum()
        WidgetSkin.card(graphics, x1 - 2f, y1 - 2f, x2 + 2f, y2 + 2f)
        val row = self.delicateCurrent() - self.delicateOffset()
        if (row >= 0 && rect.y + ROW_H * (row + 1) <= rect.y + rect.height) {
            Render2D.fillRounded(context = graphics, x1 = x1, y1 = y1 + ROW_H * row, x2 = x2, y2 = y1 + ROW_H * (row + 1), radius = Ui.controlRadius, top = Ui.accentSoft)
        }
    }

    /** Row strips and the scroll bars go; the scroll hints, dotted rules of white, stay but quieter. */
    @WrapOperation(
        method = ["extractRenderState"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fill(IIIII)V")],
    )
    private fun delicateFills(
        graphics: GuiGraphicsExtractor,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        color: Int,
        original: Operation<Void>,
    ) {
        if (color == -1) original.call(graphics, x0, y0, x1, y1, 0x66FFFFFF)
    }

    @ModifyArg(
        method = ["extractRenderState"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Ljava/lang/String;III)V")],
        index = 4,
    )
    private fun delicateTextColour(color: Int): Int = when (color) {
        // The chosen suggestion, yellow in vanilla.
        -256 -> Ui.accentHover

        -5592406 -> Ui.textSecondary

        else -> color
    }

    private companion object {
        private const val ROW_H = 12
    }
}
