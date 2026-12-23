package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.combat.AutoCrystal
import dev.delicate.module.modules.render.KillEffects
import dev.delicate.module.modules.render.NoRender
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.entity.EntityRenderDispatcher
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(EntityRenderDispatcher::class)
abstract class MixinEntityRenderManager {
    @Inject(method = ["shouldRender"], at = [At("HEAD")], cancellable = true)
    private fun <E : Entity> onShouldRender(
        entity: E,
        frustum: Frustum,
        x: Double,
        y: Double,
        z: Double,
        partialTick: Float,
        ci: CallbackInfoReturnable<Boolean>,
    ) {
        if (NoRender.instance?.guarded { it.hides(entity) } == true) ci.returnValue = false
        if (KillEffects.instance?.guarded { it.hides(entity) } == true) ci.returnValue = false
        if (entity is EndCrystal && ModuleManager.get<AutoCrystal>()?.guarded { it.hides(entity) } == true) ci.returnValue = false
    }
}
