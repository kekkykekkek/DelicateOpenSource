package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.AspectRatio
import dev.delicate.module.modules.render.FreeLook
import dev.delicate.module.modules.render.Freecam
import dev.delicate.module.modules.render.ViewClip
import dev.delicate.module.modules.render.ViewModel
import dev.delicate.module.modules.render.Zoom
import dev.delicate.render.BounceSmoothing
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyArg
import org.spongepowered.asm.mixin.injection.ModifyVariable
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** Moves the camera after vanilla has finished placing it. */
@Mixin(Camera::class)
abstract class MixinCamera {
    /** Where the field of view the world is actually projected with is decided. */
    @Inject(method = ["calculateFov"], at = [At("RETURN")], cancellable = true)
    @Suppress("UNUSED")
    private fun onGetFov(cir: CallbackInfoReturnable<Float>) {
        val zoom = ModuleManager.get<Zoom>() ?: return
        zoom.guarded { it.apply(cir.returnValue) }?.let { cir.returnValue = it }
    }

    /**
     * ViewModel Hand FOV. Vanilla's and Iris's hand passes both read this value, so the setting holds under shaders.
     */
    @Inject(method = ["calculateHudFov"], at = [At("RETURN")], cancellable = true)
    @Suppress("UNUSED")
    private fun onHudFov(cir: CallbackInfoReturnable<Float>) {
        val viewModel = ModuleManager.get<ViewModel>()?.takeIf { it.enabled } ?: return
        viewModel.guarded { it.handFov() }?.let { cir.returnValue = it }
    }

    /** AspectRatio widens the view, so culling has to use the same ratio or edges of the screen pop out. */
    @ModifyArg(
        method = ["createProjectionMatrixForCulling"],
        at = [At(value = "INVOKE", target = "Lorg/joml/Matrix4f;perspective(FFFFZ)Lorg/joml/Matrix4f;")],
        index = 1,
    )
    @Suppress("UNUSED")
    private fun onCullAspect(aspect: Float): Float = ModuleManager.get<AspectRatio>()?.guarded { it.apply(aspect) } ?: aspect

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
        method = ["alignWithEntity"],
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
        method = ["alignWithEntity"],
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
     * Places the camera at the end of alignWithEntity, before update works out the FOV and culling frustum. Any later
     * and culling follows the body instead.
     */
    @Inject(method = ["alignWithEntity"], at = [At("TAIL")])
    private fun hookAlign(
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

    /**
     * Smart culling hides everything behind the block the camera sits in. Vanilla turns it off for spectators there;
     * the free camera gets the same.
     */
    @WrapOperation(
        method = ["extractRenderState"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;isSpectator()Z")],
    )
    private fun onCullSpectator(
        player: LocalPlayer,
        original: Operation<Boolean>,
    ): Boolean {
        if (original.call(player)) return true
        val freecam = ModuleManager.get<Freecam>() ?: return false
        return freecam.enabled && freecam.active
    }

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
