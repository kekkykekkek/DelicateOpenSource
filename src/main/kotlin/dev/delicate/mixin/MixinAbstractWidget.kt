package dev.delicate.mixin

import dev.delicate.ui.skin.WidgetSkin
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.network.chat.Component
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.ModifyVariable

/** Button and slider labels in the client's font, to match the restyled widgets. */
@Mixin(AbstractWidget::class)
abstract class MixinAbstractWidget {
    @ModifyVariable(
        method = ["extractScrollingStringOverContents"],
        at = [At("HEAD")],
        argsOnly = true,
    )
    private fun delicateFont(message: Component): Component = WidgetSkin.label(message)
}
