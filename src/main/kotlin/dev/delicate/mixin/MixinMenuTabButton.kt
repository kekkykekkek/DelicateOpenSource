package dev.delicate.mixin

import dev.delicate.ui.skin.WidgetSkin
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.network.chat.Component
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyArg
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Tab labels (Create World and other tabbed screens) in the client's font, the chosen tab marked by an accent bar. */
@Mixin(targets = ["net.minecraft.client.gui.components.tabs.MenuTabBar\$MenuTabButton"])
abstract class MixinMenuTabButton {
    @ModifyArg(
        method = ["extractLabel"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/gui/ActiveTextCollector;acceptScrollingWithDefaultCenter(Lnet/minecraft/network/chat/Component;IIII)V",
            ),
        ],
        index = 0,
    )
    private fun delicateLabel(message: Component): Component = WidgetSkin.label(message)

    /** Vanilla lifts the chosen tab's label with its panel; without the panel, every label sits on one line. */
    @ModifyArg(
        method = ["extractLabel"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/gui/ActiveTextCollector;acceptScrollingWithDefaultCenter(Lnet/minecraft/network/chat/Component;IIII)V",
            ),
        ],
        index = 3,
    )
    private fun delicateLabelTop(top: Int): Int {
        @Suppress("CAST_NEVER_SUCCEEDS")
        return ((this as Any) as AbstractWidget).y + LABEL_DROP
    }

    private companion object {
        /** Where vanilla puts the labels of the tabs that are not chosen. */
        private const val LABEL_DROP = 3
    }

    /** The chosen tab is not lifted onto a panel of its own; the bar under its label is enough. */
    @Inject(method = ["extractMenuBackground"], at = [At("HEAD")], cancellable = true)
    private fun delicateNoTabPanel(ci: CallbackInfo) {
        ci.cancel()
    }

    @Inject(method = ["extractFocusUnderline"], at = [At("HEAD")], cancellable = true)
    private fun delicateUnderline(
        graphics: GuiGraphicsExtractor,
        font: Font,
        color: Int,
        ci: CallbackInfo,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val self = (this as Any) as AbstractWidget
        WidgetSkin.drawTabUnderline(graphics, font, self.message, self.x, self.width, self.y + self.height, color == -1)
        ci.cancel()
    }
}
