package dev.delicate.gui

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.DelicateMod
import dev.delicate.command.CommandManager
import dev.delicate.config.ConfigManager
import dev.delicate.config.GlobalSettings
import dev.delicate.event.EventBus
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.ConnectionJoinEvent
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.setting.Binds
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.network.chat.Component

/** Tells a new player which key opens the ClickGUI: a toast on the title screen and a chat line in game, until they open it. */
object GuiHint {
    private val TOAST = SystemToast.SystemToastId(10_000L)

    /** Long enough after joining that the server's own welcome lines are already in chat. */
    private const val CHAT_DELAY_TICKS = 60

    private var toastShown = false
    private var chatShown = false
    private var chatIn = -1

    fun init() {
        EventBus.on<ConnectionJoinEvent> {
            if (!chatShown && !GlobalSettings.guiOpened) chatIn = CHAT_DELAY_TICKS
        }
        EventBus.on<ClientTickEvent> { event ->
            if (chatIn < 0 || event.mc.player == null || --chatIn > 0) return@on
            chatIn = -1
            if (GlobalSettings.guiOpened) return@on
            chatShown = true
            CommandManager.chat("§7Press §f${keyName()}§7 to open the menu")
        }
    }

    /** Called by the title screen once its intro has played. */
    fun onMenu() {
        if (toastShown || GlobalSettings.guiOpened) return
        toastShown = true
        val title = Component.literal(DelicateMod.NAME).withColor(GuiTheme.accent.let { it.rgb })
        SystemToast.add(DelicateMod.mc.gui.toastManager(), TOAST, title, Component.literal("Press ${keyName()} to open the menu"))
    }

    /** The ClickGUI opened: the player knows the way in now. */
    fun opened() {
        if (GlobalSettings.guiOpened) return
        GlobalSettings.guiOpened = true
        SystemToast.forceHide(DelicateMod.mc.gui.toastManager(), TOAST)
        ConfigManager.markDirty()
    }

    private fun keyName(): String {
        val key = ClickGuiModule.instance?.openKey
        if (key == null || !key.isBound || key.value == InputConstants.KEY_RSHIFT) return "Right Shift"
        return Binds.label(key.value)
    }
}
