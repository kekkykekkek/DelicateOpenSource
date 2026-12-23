package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.Tooltips
import net.minecraft.world.inventory.tooltip.TooltipComponent
import net.minecraft.world.item.ItemStack
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable
import java.util.Optional

@Mixin(ItemStack::class)
abstract class MixinItemStackTooltip {
    /** Every tooltip image comes through here. */
    @Inject(method = ["getTooltipImage"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onTooltipImage(cir: CallbackInfoReturnable<Optional<TooltipComponent>>) {
        val tooltips = ModuleManager.get<Tooltips>() ?: return
        val stack = this as Any as ItemStack
        val image = tooltips.guarded { it.tooltipImage(stack) } ?: return
        cir.returnValue = Optional.of(image)
    }
}
