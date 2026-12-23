package dev.delicate.mixin

import dev.delicate.gui.font.SharpFonts
import net.minecraft.client.Minecraft
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Rebuilds the fonts for a new GUI scale, after the window has it and before the open screen lays itself out again. */
@Mixin(Minecraft::class)
class MixinMinecraftGuiScale {
    @Inject(
        method = ["resizeDisplay"],
        at = [At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/Window;setGuiScale(I)V", shift = At.Shift.AFTER)],
    )
    private fun delicateRescaleFonts(ci: CallbackInfo) {
        SharpFonts.refresh()
    }
}
