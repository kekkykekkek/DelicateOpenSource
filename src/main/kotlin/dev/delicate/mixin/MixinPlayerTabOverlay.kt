package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.ExtraTab
import dev.delicate.module.modules.render.NameProtect
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerTabOverlay
import net.minecraft.client.multiplayer.PlayerInfo
import net.minecraft.network.chat.Component
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** The name the player list shows. */
@Mixin(PlayerTabOverlay::class)
abstract class MixinPlayerTabOverlay {
    @Inject(method = ["getNameForDisplay"], at = [At("RETURN")], cancellable = true)
    private fun onNameForDisplay(
        info: PlayerInfo,
        cir: CallbackInfoReturnable<Component>,
    ) {
        val protect = ModuleManager.get<NameProtect>()
        if (protect != null && protect.tabList.value) {
            val original = cir.returnValue
            val replacement = protect.guarded { it.nameFor(info.profile.id) }
            if (original != null && replacement != null) cir.returnValue = Component.literal(replacement).setStyle(original.style)
        }

        val name = cir.returnValue ?: return
        ModuleManager.get<ExtraTab>()?.guarded { it.recolor(info, name) }?.let { cir.returnValue = it }
    }

    /** ExtraTab: past vanilla's 80, and friends first. */
    @Inject(method = ["getPlayerInfos"], at = [At("RETURN")], cancellable = true)
    private fun onPlayerInfos(cir: CallbackInfoReturnable<List<PlayerInfo>>) {
        val extra = ModuleManager.get<ExtraTab>() ?: return
        val all = Minecraft.getInstance().player?.connection?.listedOnlinePlayers ?: return
        extra.guarded { it.players(all) }?.let { cir.returnValue = it }
    }

    /** ExtraTab Ping Numbers: the latency in place of the bars, right-aligned in the same slot. */
    @Inject(method = ["extractPingIcon"], at = [At("HEAD")], cancellable = true)
    private fun onPingIcon(
        graphics: GuiGraphicsExtractor,
        slotWidth: Int,
        xo: Int,
        yo: Int,
        info: PlayerInfo,
        ci: CallbackInfo,
    ) {
        val extra = ModuleManager.get<ExtraTab>() ?: return
        if (extra.guarded { it.numbers() } != true) return
        val ms = info.latency
        val color = extra.guarded { it.pingColor(ms) } ?: return
        val text = if (ms < 0) "?" else ms.toString()
        val font = Minecraft.getInstance().font
        graphics.text(font, text, xo + slotWidth - 1 - font.width(text), yo, color)
        ci.cancel()
    }
}
