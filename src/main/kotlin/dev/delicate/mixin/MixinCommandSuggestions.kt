package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.mixin.accessor.CommandSuggestionsAccessor
import dev.delicate.ui.skin.WidgetSkin
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.CommandSuggestions
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** A command's usage hint ("/give <targets> <item>") on one Delicate card instead of a black strip per line. */
@Mixin(CommandSuggestions::class)
abstract class MixinCommandSuggestions {
    @Inject(method = ["extractUsage"], at = [At("HEAD")])
    private fun delicateUsageCard(
        graphics: GuiGraphicsExtractor,
        ci: CallbackInfo,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val self = (this as Any) as CommandSuggestionsAccessor
        val lines = self.delicateUsage().size
        if (lines == 0) return
        val bottom = self.delicateAnchorToBottom()
        val height = self.delicateScreen().height
        // Vanilla's own line positions: upwards from above the chat bar, or downwards from the top.
        val first = if (bottom) height - 27 else 72
        val last = if (bottom) height - 27 - 12 * (lines - 1) else 72 + 12 * (lines - 1)
        val top = minOf(first, last)
        val x = self.delicateUsageX()
        // Over the chat lines drawn before it, not under them.
        graphics.nextStratum()
        WidgetSkin.card(graphics, x - 4f, top - 1f, (x + self.delicateUsageWidth() + 4).toFloat(), (maxOf(first, last) + 12 + 1).toFloat())
    }

    @WrapOperation(
        method = ["extractUsage"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fill(IIIII)V")],
    )
    private fun delicateNoUsageStrip(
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
