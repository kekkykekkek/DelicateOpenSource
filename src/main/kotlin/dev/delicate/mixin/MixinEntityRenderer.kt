package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.combat.KillAura
import dev.delicate.module.modules.render.Animations
import dev.delicate.module.modules.render.Chams
import dev.delicate.module.modules.render.ESP
import dev.delicate.module.modules.render.ItemGlow
import dev.delicate.module.modules.render.ItemPhysics
import dev.delicate.module.modules.render.NameProtect
import dev.delicate.render.BounceSmoothing
import dev.delicate.render.effect.EntityMask
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.client.renderer.entity.state.HumanoidRenderState
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(EntityRenderer::class)
abstract class MixinEntityRenderer {
    @Inject(
        method = ["createRenderState(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"],
        at = [At("TAIL")],
    )
    private fun onGetAndUpdateRenderState(
        entity: Entity,
        tickDelta: Float,
        ci: CallbackInfoReturnable<EntityRenderState>,
    ) {
        val state = ci.returnValue

        // just kidding!
        if (state is HumanoidRenderState) BounceSmoothing.applyTo(entity, state, tickDelta)

        ModuleManager.get<ESP>()?.guarded { esp ->
            esp.glowColorFor(entity)?.let { state.outlineColor = it }
            esp.shaderColorFor(entity)?.let { state.setData(EntityMask.COLOR, it) }
        }
        ModuleManager.get<Chams>()?.guarded { it.decorate(entity, state) }
        ModuleManager.get<KillAura>()?.guarded { it.targetMaskColor(entity) }?.let { state.setData(EntityMask.TARGET.key, it) }

        if (entity is ItemEntity) {
            ModuleManager.get<ItemPhysics>()?.let {
                state.setData(ItemPhysics.ON_GROUND, entity.onGround())
                state.setData(ItemPhysics.IN_WATER, entity.isInWater)
            }
            ModuleManager.get<ItemGlow>()?.guarded { it.glowColorFor(entity) }?.let { state.setData(EntityMask.ITEMS.key, it) }
        }

        if (entity is Player) {
            val protect = ModuleManager.get<NameProtect>()
            if (protect != null && protect.nametags.value) {
                val tag = state.nameTag
                if (tag != null) {
                    protect.guarded { it.nameFor(entity.uuid) }?.let { state.nameTag = Component.literal(it).setStyle(tag.style) }
                }
            }
        }

        ModuleManager.get<Animations>()?.guarded { it.decorate(entity, state) }
    }
}
