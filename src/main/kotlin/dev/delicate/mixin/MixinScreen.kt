package dev.delicate.mixin

import dev.delicate.config.GlobalSettings
import dev.delicate.gui.ClickGui
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(Screen::class)
abstract class MixinScreen {
    @Inject(
        method = ["extractBlurredBackground"],
        at = [At("HEAD")],
        cancellable = true,
    )
    @Suppress("CAST_NEVER_SUCCEEDS", "USELESS_IS_CHECK")
    private fun gateBlur(
        context: GuiGraphicsExtractor,
        ci: CallbackInfo,
    ) {
        val self: Any = this as Any
        if (self is ClickGui && !GlobalSettings.blur) ci.cancel()
    }
}
