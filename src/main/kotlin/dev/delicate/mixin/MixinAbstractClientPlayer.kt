package dev.delicate.mixin

import dev.delicate.render.BounceSmoothing
import net.minecraft.client.Minecraft
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.util.Mth
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** ElytraFly Smooth View: the field of view follows the movement-speed attribute. */
@Mixin(AbstractClientPlayer::class)
abstract class MixinAbstractClientPlayer {
    @Inject(method = ["getFieldOfViewModifier"], at = [At("RETURN")], cancellable = true)
    private fun onFovModifier(
        firstPerson: Boolean,
        effectScale: Float,
        cir: CallbackInfoReturnable<Float>,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val self = (this as Any) as AbstractClientPlayer
        if (self !== Minecraft.getInstance().player) return
        if (!BounceSmoothing.isBouncing(self)) return
        // Sprinting adds 30% to movement speed: vanilla's modifier is (1.3 + 1) / 2.
        cir.returnValue = Mth.lerp(effectScale, 1f, 1.15f)
    }
}
