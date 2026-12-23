package dev.delicate.mixin

import dev.delicate.DelicateMod
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.movement.ElytraFly
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyArg
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Lets ElytraFly replace the movement `travelFallFlying` passes to `move`, and steer the air steps between chestplate deploys. */
@Mixin(LivingEntity::class)
abstract class MixinLivingEntityElytra {
    @ModifyArg(
        method = ["travelFallFlying"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/world/entity/LivingEntity;move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V",
            ),
        ],
        index = 1,
    )
    private fun hookElytraMovement(movement: Vec3): Vec3 {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val self = this as LivingEntity
        val player = DelicateMod.mc.player ?: return movement
        if (self !== player) return movement

        val elytraFly = ModuleManager.get<ElytraFly>() ?: return movement
        if (!elytraFly.enabled) return movement

        return elytraFly.guarded { it.steerGlide(player, movement) } ?: movement
    }

    @Inject(method = ["travelInAir"], at = [At("HEAD")])
    private fun hookAirStep(
        input: Vec3,
        ci: CallbackInfo,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val self = this as LivingEntity
        val player = DelicateMod.mc.player ?: return
        if (self !== player) return

        val elytraFly = ModuleManager.get<ElytraFly>() ?: return
        if (elytraFly.enabled) elytraFly.guarded { it.steerAir(player) }
    }
}
