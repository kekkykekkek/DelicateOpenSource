package dev.delicate.mixin

import dev.delicate.ui.menu.DelicateMainMenu
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Gui
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyVariable
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Swaps the vanilla title screen for [DelicateMainMenu]. */
@Mixin(Gui::class)
class MixinGui {
    @Inject(
        method = ["setScreen"],
        at = [At("HEAD")],
        cancellable = true,
    )
    private fun replaceTitleScreen(
        screen: Screen?,
        ci: CallbackInfo,
    ) {
        // Fabric's client game tests walk vanilla's title screen, so it stays while they run.
        if (shouldReplace(screen)) {
            Minecraft.getInstance().gui.setScreen(DelicateMainMenu())
            ci.cancel()
        }
    }

    // - setScreen(null) without a level builds TitleScreen internally
    @ModifyVariable(method = ["setScreen"], at = [At("STORE")], argsOnly = true)
    private fun replaceFallbackTitleScreen(screen: Screen?): Screen? {
        if (!shouldReplace(screen)) return screen
        return DelicateMainMenu()
    }

    private fun shouldReplace(screen: Screen?): Boolean = screen is TitleScreen && System.getProperty("fabric.client.gametest") == null
}
