package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import com.mojang.blaze3d.vertex.PoseStack
import dev.delicate.gui.font.SharpFonts
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.ESP
import dev.delicate.module.modules.render.Freecam
import dev.delicate.module.modules.render.HandChams
import dev.delicate.module.modules.render.NoRender
import dev.delicate.module.modules.render.ViewModel
import dev.delicate.module.modules.render.Zoom
import dev.delicate.render.BobState
import dev.delicate.render.ShaderCompat
import dev.delicate.render.effect.EntityMask
import dev.delicate.render.gpu.GpuFrame
import net.minecraft.client.Camera
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.ItemInHandRenderer
import net.minecraft.client.renderer.SubmitNodeCollector
import org.joml.Matrix3f
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(GameRenderer::class)
abstract class MixinGameRenderer {
    @Shadow
    protected abstract fun bobView(
        matrices: PoseStack,
        partialTick: Float,
    )

    @Shadow
    protected abstract fun bobHurt(
        matrices: PoseStack,
        partialTick: Float,
    )

    /**
     * Where both fields of view are decided: the world's (Zoom) when the FOV setting is used, the hand's
     * (ViewModel Hand FOV) when it is not. Iris's own hand pass reads the same value.
     */
    @Inject(method = ["getFov"], at = [At("RETURN")], cancellable = true)
    @Suppress("UNUSED")
    private fun onGetFov(
        camera: Camera,
        partialTick: Float,
        useFovSetting: Boolean,
        cir: CallbackInfoReturnable<Float>,
    ) {
        if (useFovSetting) {
            val zoom = ModuleManager.get<Zoom>() ?: return
            zoom.guarded { it.apply(cir.returnValue) }?.let { cir.returnValue = it }
        } else {
            val viewModel = ModuleManager.get<ViewModel>()?.takeIf { it.enabled } ?: return
            viewModel.guarded { it.handFov() }?.let { cir.returnValue = it }
        }
    }

    /** Freecam with Show Body off stays in first person; the hand is not drawn in front of the free camera. */
    @Inject(method = ["renderItemInHand"], at = [At("HEAD")], cancellable = true)
    private fun hideHandInFreecam(
        partialTick: Float,
        sleeping: Boolean,
        viewRotation: Matrix4f,
        ci: CallbackInfo,
    ) {
        val freecam = ModuleManager.get<Freecam>() ?: return
        if (freecam.enabled && freecam.active) ci.cancel()
    }

    /**
     * Vanilla's hand submit, then the same hand again into the hand mask (HandChams first, else ESP) while its matrices
     * are still set. The submit turns the pose it's given, so the mask gets a copy.
     * WrapOperation because Iris redirects this call to hide vanilla hands under shaders.
     */
    @WrapOperation(
        method = ["renderItemInHand"],
        require = 0,
        at =
        [
            At(
                value = "INVOKE",
                target =
                "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;" +
                    "Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/player/LocalPlayer;I)V",
            ),
        ],
    )
    @Suppress("UNUSED")
    private fun onSubmitHands(
        renderer: ItemInHandRenderer,
        frameInterp: Float,
        poseStack: PoseStack,
        collector: SubmitNodeCollector,
        player: LocalPlayer,
        light: Int,
        original: Operation<Void>,
    ) {
        val color = ModuleManager.get<HandChams>()?.guarded { it.maskColor() } ?: ModuleManager.get<ESP>()?.guarded { it.handMaskColor() }
        val pose = color?.let { Matrix4f(poseStack.last().pose()) }
        val normal = color?.let { Matrix3f(poseStack.last().normal()) }

        original.call(renderer, frameInterp, poseStack, collector, player, light)

        if (color != null && pose != null && normal != null) {
            EntityMask.captureHand(color) { storage ->
                // Under a shader pack the hand goes in twice (see ShaderCompat.allHands), each time from a fresh copy.
                ShaderCompat.allHands {
                    val copy =
                        PoseStack().apply {
                            last().pose().set(pose)
                            last().normal().set(normal)
                        }
                    renderer.renderHandsWithItems(frameInterp, copy, storage, player, light)
                }
            }
        }
    }

    /** The hand is drawn: whichever effect masked it goes around it. */
    @Inject(method = ["renderItemInHand"], at = [At("TAIL")], require = 0)
    @Suppress("UNUSED")
    private fun onRenderItemInHand(ci: CallbackInfo) {
        val handChams = ModuleManager.get<HandChams>()
        if (handChams?.guarded { it.maskColor() } != null) handChams.guarded { it.composite() } else ModuleManager.get<ESP>()?.guarded { it.compositeHand() }
    }

    @Inject(method = ["render"], at = [At("HEAD")])
    @Suppress("UNUSED")
    private fun onRenderFrame(ci: CallbackInfo) {
        GpuFrame.begin()
    }

    /** Signs and name tags are drawn with Minecraft's font; see [SharpFonts.worldPass]. */
    @Inject(method = ["renderLevel"], at = [At("RETURN")])
    @Suppress("UNUSED")
    private fun onRenderWorldEnd(ci: CallbackInfo) {
        SharpFonts.worldPass = false
    }

    @Inject(method = ["renderLevel"], at = [At("HEAD")])
    @Suppress("UNUSED")
    private fun onRenderWorld(
        deltaTracker: DeltaTracker,
        ci: CallbackInfo,
    ) {
        SharpFonts.worldPass = true
        val mc = Minecraft.getInstance()
        val camera = mc.gameRenderer.mainCamera
        // The same partial tick vanilla bobs the level with.
        val partialTick = camera.partialTickTime
        val tmp = PoseStack()

        bobHurt(tmp, partialTick)
        if (mc.options.bobView().get()) {
            bobView(tmp, partialTick)
        }

        // The view rotation renderLevel builds from the camera.
        val view = Matrix4f().rotation(camera.rotation().conjugate(Quaternionf()))
        BobState.bobPose.set(tmp.last().pose())
        BobState.noBobCorrection
            .set(view)
            .invert()
            .mul(tmp.last().pose().invert())
            .mul(view)
    }

    @Inject(method = ["bobHurt"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onBobHurt(
        matrices: PoseStack,
        partialTick: Float,
        ci: CallbackInfo,
    ) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.hurtCam)) ci.cancel()
    }

    @Inject(method = ["bobView"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onBobView(
        matrices: PoseStack,
        partialTick: Float,
        ci: CallbackInfo,
    ) {
        val noRender = ModuleManager.get<NoRender>()
        if (noRender != null && noRender.enabled && noRender.bobbing.value) {
            ci.cancel()
        }
    }
}
