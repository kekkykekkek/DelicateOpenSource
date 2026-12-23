package dev.delicate.mixin

import dev.delicate.command.MacroManager
import dev.delicate.module.ModuleManager
import net.minecraft.client.KeyboardHandler
import net.minecraft.client.Minecraft
import net.minecraft.client.input.KeyEvent
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(KeyboardHandler::class)
abstract class MixinKeyboardHandler {
    /** Module binds and macros, from the key callback itself, so a tap shorter than a tick still counts. */
    @Inject(method = ["keyPress"], at = [At("HEAD")])
    private fun onKeyPress(
        handle: Long,
        action: Int,
        event: KeyEvent,
        ci: CallbackInfo,
    ) {
        val mc = Minecraft.getInstance()
        if (handle != mc.window.handle()) return
        ModuleManager.onKey(mc, event.key(), action, event.modifiers())
        MacroManager.onKey(mc, event.key(), action)
    }
}
