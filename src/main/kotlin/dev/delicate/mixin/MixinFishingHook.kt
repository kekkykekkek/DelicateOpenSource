package dev.delicate.mixin

import dev.delicate.DelicateMod
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.combat.Velocity
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.projectile.FishingHook
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(FishingHook::class)
abstract class MixinFishingHook {
    /** Velocity No Fishing Pull: the client reels the local player in itself, on the hook's entity event. */
    @Inject(method = ["pullEntity"], at = [At("HEAD")], cancellable = true)
    private fun hookPullEntity(
        entity: Entity,
        ci: CallbackInfo,
    ) {
        if (entity !== DelicateMod.mc.player) return
        if (ModuleManager.get<Velocity>()?.guarded { it.ignoresFishingPull() } == true) ci.cancel()
    }
}
