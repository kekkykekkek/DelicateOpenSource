package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.combat.SpearGun
import net.minecraft.client.Minecraft
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** SpearGun: the use key it holds down must not let vanilla start a use of its own (Grim BadPacketsJ). */
@Mixin(Minecraft::class)
abstract class MixinMinecraftKeybinds {
    @Inject(method = ["handleKeybinds"], at = [At("HEAD")])
    private fun beforeKeybinds(ci: CallbackInfo) {
        val spearGun = ModuleManager.get<SpearGun>() ?: return
        if (spearGun.enabled) spearGun.guarded { it.beforeKeybinds() }
    }
}
