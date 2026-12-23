package dev.delicate.mixin

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.player.InventoryTweaks
import dev.delicate.module.modules.render.ViewClip
import dev.delicate.module.modules.render.Zoom
import dev.delicate.module.setting.Binds
import net.minecraft.client.Minecraft
import net.minecraft.client.MouseHandler
import net.minecraft.client.input.MouseButtonInfo
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyArg
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(MouseHandler::class)
abstract class MixinMouseHandler {
    /**
     * Module binds on mouse buttons. A release also ends InventoryTweaks' shift-drag here, as a screen may not pass it
     * on.
     */
    @Inject(method = ["onButton"], at = [At("HEAD")])
    private fun onButton(
        handle: Long,
        info: MouseButtonInfo,
        action: Int,
        ci: CallbackInfo,
    ) {
        val mc = Minecraft.getInstance()
        if (handle != mc.window.handle()) return
        ModuleManager.onMouse(mc, Binds.mouseFromSdl(info.button()), action, info.modifiers())
        if (action == InputConstants.RELEASE) ModuleManager.get<InventoryTweaks>()?.guarded { it.onReleased(info.button()) }
    }

    /** Zoom Scroll and ViewClip Scroll: the wheel zooms, or moves the third-person camera, instead of changing slot. */
    @Inject(method = ["onScroll"], at = [At("HEAD")], cancellable = true)
    private fun onScroll(
        handle: Long,
        xoffset: Double,
        yoffset: Double,
        ci: CallbackInfo,
    ) {
        if (ModuleManager.get<Zoom>()?.guarded { it.onScroll(yoffset) } == true || ModuleManager.get<ViewClip>()?.guarded { it.onScroll(yoffset) } == true) ci.cancel()
    }

    /** Zoom Sensitivity: the turn handed to the player, scaled down while zoomed in. */
    @ModifyArg(
        method = ["turnPlayer"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;turn(DD)V")],
        index = 0,
    )
    private fun scaleTurnX(dx: Double): Double = dx * (ModuleManager.get<Zoom>()?.guarded { it.sensitivityScale() } ?: 1.0)

    @ModifyArg(
        method = ["turnPlayer"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;turn(DD)V")],
        index = 1,
    )
    private fun scaleTurnY(dy: Double): Double = dy * (ModuleManager.get<Zoom>()?.guarded { it.sensitivityScale() } ?: 1.0)
}
