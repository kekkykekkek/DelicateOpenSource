package dev.delicate.mixin

import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.entity.LivingEntityRenderer
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** `LivingEntity.getMaxHeadRotationRelativeToBody`. Top level: a mixin class may not declare a public static field. */
private const val MAX_HEAD_TURN = 50f

/** Your own model, drawn with the rotation the server holds while a silent aim is on. */
@Mixin(LivingEntityRenderer::class)
abstract class MixinLivingEntityRendererRotation {
    @Inject(
        method = [
            "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
        ],
        at = [At("TAIL")],
    )
    private fun onExtractRenderState(
        entity: LivingEntity,
        state: LivingEntityRenderState,
        partialTick: Float,
        ci: CallbackInfo,
    ) {
        if (entity !== Minecraft.getInstance().player || !RotationManager.drawsServerRotation || entity.isSleeping) return

        // The head turns up to vanilla's limit from the body; past it the body comes round too.
        var head = Mth.wrapDegrees(RotationManager.renderYaw(partialTick) - state.bodyRot)
        if (head > MAX_HEAD_TURN) {
            state.bodyRot += head - MAX_HEAD_TURN
            head = MAX_HEAD_TURN
        } else if (head < -MAX_HEAD_TURN) {
            state.bodyRot += head + MAX_HEAD_TURN
            head = -MAX_HEAD_TURN
        }
        state.yRot = head
        state.xRot = RotationManager.renderPitch(partialTick)
    }
}
