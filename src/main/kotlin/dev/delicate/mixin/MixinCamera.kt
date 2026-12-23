package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.FreeLook
import dev.delicate.module.modules.render.Freecam
import dev.delicate.module.modules.render.ViewClip
import dev.delicate.render.BounceSmoothing
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyVariable
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** Moves the camera after vanilla has finished placing it. */
@Mixin(Camera::class)
abstract class MixinCamera {
    // Zoom and ViewModel Hand FOV live in MixinGameRenderer (getFov), AspectRatio in MixinProjection.

    /** ViewClip: where the third-person pull-in starts, which is the distance it wants. */
    @ModifyVariable(method = ["getMaxZoom"], at = [At("HEAD")], argsOnly = true, ordinal = 0)
    private fun onMaxZoomStart(cameraDist: Float): Float = ModuleManager.get<ViewClip>()?.guarded { it.startDistance(cameraDist) } ?: cameraDist

    /** ViewClip Clip: the distance vanilla settled on after hitting a wall, replaced. */
    @Inject(method = ["getMaxZoom"], at = [At("RETURN")], cancellable = true)
    private fun onMaxZoomEnd(
        cameraDist: Float,
        cir: CallbackInfoReturnable<Float>,
    ) {
        val clip = ModuleManager.get<ViewClip>() ?: return
        clip.guarded { it.finalDistance(cir.returnValue) }?.let { cir.returnValue = it }
    }

    /** FreeLook: the angle vanilla places the camera from, swapped for the module's. */
    @WrapOperation(
        method = ["setup"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getViewYRot(F)F")],
    )
    private fun onViewYRot(
        entity: Entity,
        partialTicks: Float,
        original: Operation<Float>,
    ): Float {
        val look = freeLook(entity) ?: return original.call(entity, partialTicks)
        return look.yaw
    }

    @WrapOperation(
        method = ["setup"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getViewXRot(F)F")],
    )
    private fun onViewXRot(
        entity: Entity,
        partialTicks: Float,
        original: Operation<Float>,
    ): Float {
        val look = freeLook(entity) ?: return original.call(entity, partialTicks)
        return look.pitch
    }

    private fun freeLook(entity: Entity): FreeLook? {
        if (entity !== Minecraft.getInstance().player) return null
        val look = ModuleManager.get<FreeLook>() ?: return null
        return if (look.enabled) look else null
    }

    @Shadow
    protected abstract fun setPosition(
        x: Double,
        y: Double,
        z: Double,
    )

    @Shadow
    protected abstract fun setRotation(
        yaw: Float,
        pitch: Float,
    )

    /**
     * Places the camera at the end of setup, before the renderer works out the FOV and culling frustum. Any later and
     * culling follows the body instead.
     */
    @Inject(method = ["setup"], at = [At("TAIL")])
    private fun hookAlign(
        level: Level,
        cameraEntity: Entity,
        detached: Boolean,
        mirrored: Boolean,
        partialTicks: Float,
        ci: CallbackInfo,
    ) {
        val freecam = ModuleManager.get<Freecam>()
        if (freecam == null || !freecam.enabled || !freecam.active) {
            smoothBounce(partialTicks)
            return
        }

        val placed =
            freecam.guarded {
                setRotation(it.camYaw, it.camPitch)
                setPosition(it.renderX(partialTicks), it.renderY(partialTicks), it.renderZ(partialTicks))
            }
        if (placed == null) smoothBounce(partialTicks)
    }

    // Freecam spectator-style culling lives in MixinWorldRenderer (renderLevel).

    @Shadow
    private var eyeHeight = 0f

    @Shadow
    private var eyeHeightOld = 0f

    /**
     * ElytraFly Smooth View: between hops the glider can be shut for a tick, and the eye then rises
     * from gliding height towards standing height.
     */
    private fun smoothBounce(tickProgress: Float) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val camera = (this as Any) as Camera
        val player = camera.entity() as? net.minecraft.world.entity.player.Player ?: return
        if (player !== Minecraft.getInstance().player) return
        val cameraEye = Mth.lerp(tickProgress, eyeHeightOld, eyeHeight)
        val offset = BounceSmoothing.eyeCorrection(player, cameraEye)
        if (offset == 0.0) return
        val pos = camera.position()
        setPosition(pos.x, pos.y + offset, pos.z)
    }
}
