package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.misc.BetterChat
import dev.delicate.module.modules.render.Crosshair
import dev.delicate.module.modules.render.NoRender
import net.minecraft.client.DeltaTracker
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.Hud
import net.minecraft.client.gui.components.ChatComponent
import net.minecraft.resources.Identifier
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(Hud::class)
abstract class MixinHud {
    /** BetterChat Keep History: leaving a server leaves the chat as it was. */
    @WrapOperation(method = ["onDisconnected"], at = [At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/ChatComponent;clearMessages(Z)V")])
    private fun keepChat(
        chat: ChatComponent,
        history: Boolean,
        original: Operation<Void>,
    ) {
        val better = ModuleManager.get<BetterChat>()
        if (better != null && better.enabled && better.keepHistory.value) return
        original.call(chat, history)
    }

    @Inject(method = ["extractCrosshair"], at = [At("HEAD")], cancellable = true)
    private fun onCrosshair(
        graphics: GuiGraphicsExtractor,
        deltaTracker: DeltaTracker,
        ci: CallbackInfo,
    ) {
        val crosshair = ModuleManager.get<Crosshair>() ?: return
        if (crosshair.guarded { it.draw(graphics) } == true) ci.cancel()
    }

    @Inject(method = ["extractPortalOverlay"], at = [At("HEAD")], cancellable = true)
    private fun onPortal(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.portal)) ci.cancel()
    }

    @Inject(method = ["extractConfusionOverlay"], at = [At("HEAD")], cancellable = true)
    private fun onConfusion(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.nausea)) ci.cancel()
    }

    @Inject(method = ["extractVignette"], at = [At("HEAD")], cancellable = true)
    private fun onVignette(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.vignette)) ci.cancel()
    }

    @Inject(method = ["extractBossOverlay"], at = [At("HEAD")], cancellable = true)
    private fun onBossOverlay(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.bossBars)) ci.cancel()
    }

    @Inject(method = ["extractScoreboardSidebar"], at = [At("HEAD")], cancellable = true)
    private fun onScoreboard(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.scoreboard)) ci.cancel()
    }

    /** Pumpkin and other equipped camera masks, and the powder snow frost, all come through here. */
    @Inject(method = ["extractTextureOverlay"], at = [At("HEAD")], cancellable = true)
    private fun onTextureOverlay(
        graphics: GuiGraphicsExtractor,
        texture: Identifier,
        alpha: Float,
        ci: CallbackInfo,
    ) {
        val mod = NoRender.instance ?: return
        val frost = texture.path == "textures/misc/powder_snow_outline.png"
        if (if (frost) mod.on(mod.powderSnow) else mod.on(mod.pumpkin)) ci.cancel()
    }

    @Inject(method = ["extractSpyglassOverlay"], at = [At("HEAD")], cancellable = true)
    private fun onSpyglass(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.spyglass)) ci.cancel()
    }

    @Inject(method = ["extractEffects"], at = [At("HEAD")], cancellable = true)
    private fun onEffects(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.potionIcons)) ci.cancel()
    }

    @Inject(method = ["extractOverlayMessage"], at = [At("HEAD")], cancellable = true)
    private fun onOverlayMessage(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.actionBar)) ci.cancel()
    }

    @Inject(method = ["extractTitle"], at = [At("HEAD")], cancellable = true)
    private fun onTitle(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.titles)) ci.cancel()
    }
}
