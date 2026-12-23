package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import com.mojang.blaze3d.buffers.GpuBufferSlice
import com.mojang.blaze3d.resource.GraphicsResourceAllocator
import com.mojang.blaze3d.vertex.PoseStack
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.combat.KillAura
import dev.delicate.module.modules.render.BlockHighlight
import dev.delicate.module.modules.render.Chams
import dev.delicate.module.modules.render.ESP
import dev.delicate.module.modules.render.Freecam
import dev.delicate.module.modules.render.ItemGlow
import dev.delicate.module.modules.render.NoRender
import dev.delicate.module.modules.render.Search
import dev.delicate.render.CameraState
import dev.delicate.render.FrustumState
import dev.delicate.render.ShaderCompat
import dev.delicate.render.effect.ChamsRenderer
import dev.delicate.render.effect.EntityMask
import dev.delicate.render.gpu.BoxMesh
import net.minecraft.client.Camera
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.state.LevelRenderState
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector4f
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(LevelRenderer::class)
abstract class MixinWorldRenderer {
    @Inject(method = ["renderLevel"], at = [At("HEAD")])
    @Suppress("UNUSED", "LongParameterList")
    private fun onRender(
        allocator: GraphicsResourceAllocator,
        deltaTracker: DeltaTracker,
        renderBlockOutline: Boolean,
        camera: Camera,
        viewRotation: Matrix4f,
        projection: Matrix4f,
        cullingProjection: Matrix4f,
        fog: GpuBufferSlice,
        fogColor: Vector4f,
        shouldRenderSky: Boolean,
        ci: CallbackInfo,
    ) {
        // The camera render state carries no projection, so it is passed alongside.
        CameraState.update(Minecraft.getInstance().gameRenderer.levelRenderState.cameraRenderState, viewRotation, projection)
        ShaderCompat.beginLevel(fog, fogColor)
    }

    /** The frustum vanilla culls with this frame. */
    @Inject(method = ["prepareCullFrustum"], at = [At("RETURN")])
    @Suppress("UNUSED")
    private fun onPrepareCullFrustum(
        view: Matrix4f,
        projection: Matrix4f,
        cameraPos: Vec3,
        cir: CallbackInfoReturnable<Frustum>,
    ) {
        FrustumState.current = cir.returnValue
    }

    /**
     * Freecam inside solid blocks: vanilla's smart culling hides everything behind the block the camera sits in, so
     * the world went blank. Spectators get culling turned off there; the free camera gets the same.
     */
    @WrapOperation(
        method = ["renderLevel"],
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

    @Inject(method = ["renderLevel"], at = [At("RETURN")])
    @Suppress("UNUSED")
    private fun onRenderReturn(ci: CallbackInfo) {
        ShaderCompat.flush()
        BoxMesh.flush()
        ModuleManager.get<Search>()?.guarded { it.drawBuffered() }
        ModuleManager.get<ESP>()?.guarded { it.compositeShader() }
        ModuleManager.get<Chams>()?.guarded { it.compositeShader() }
        ModuleManager.get<ItemGlow>()?.guarded { it.composite() }
        ModuleManager.get<KillAura>()?.guarded { it.compositeTarget() }
    }

    /**
     * The main pass is about to draw its features (entities among them) over the opaque terrain; see
     * [EntityMask.beforeSolidFeatures]. The pass body is addMainPass's frame-graph lambda, which keeps its intermediary
     * name under Mojang mappings. Optional, so a renamed lambda costs only the mask's terrain depth.
     */
    @Inject(
        method = ["method_62214"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;renderAllFeatures()V")],
        require = 0,
    )
    @Suppress("UNUSED")
    private fun onBeforeSolidFeatures(ci: CallbackInfo) {
        EntityMask.beforeSolidFeatures()
    }

    /** Entities have been submitted and vanilla has not prepared its frame yet. */
    @Inject(method = ["submitEntities"], at = [At("TAIL")])
    @Suppress("UNUSED")
    private fun onSubmitEntities(
        poseStack: PoseStack,
        levelRenderState: LevelRenderState,
        output: SubmitNodeCollector,
        ci: CallbackInfo,
    ) {
        EntityMask.capture(levelRenderState)
        ChamsRenderer.submit(levelRenderState, ShaderCompat.collector(output))
    }

    /** BlockHighlight draws its own outline, so vanilla's hairline is dropped rather than drawn underneath it. */
    @Inject(method = ["renderBlockOutline"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onSubmitBlockOutline(
        bufferSource: MultiBufferSource.BufferSource,
        poseStack: PoseStack,
        translucent: Boolean,
        levelRenderState: LevelRenderState,
        ci: CallbackInfo,
    ) {
        if (ModuleManager.get<BlockHighlight>()?.guarded { it.hidesVanillaOutline() } == true) ci.cancel()
    }
}
