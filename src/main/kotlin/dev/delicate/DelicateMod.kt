package dev.delicate

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.account.ProxyManager
import dev.delicate.command.CommandManager
import dev.delicate.config.ConfigManager
import dev.delicate.event.ClientEvents
import dev.delicate.event.ClientLifecycle
import dev.delicate.event.EventBus
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.gui.ClickGui
import dev.delicate.gui.GuiHint
import dev.delicate.gui.font.SharpFonts
import dev.delicate.kit.KitManager
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.setting.Binds
import dev.delicate.plugin.PluginManager
import dev.delicate.render.BounceSmoothing
import dev.delicate.render.CameraState
import dev.delicate.render.WorldRenderDispatcher
import dev.delicate.ui.menu.DelicateMainMenu
import dev.delicate.util.ActionScheduler
import dev.delicate.util.ChatGuard
import dev.delicate.util.ServerQueue
import dev.delicate.util.ServerStats
import dev.delicate.util.StreamOverlay
import dev.delicate.util.UpdateCheck
import dev.delicate.util.anticheat.FastBreakModel
import dev.delicate.util.anticheat.GrimSelfCheck
import dev.delicate.util.anticheat.NcpModel
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.anticheat.PositionTicks
import dev.delicate.util.anticheat.ServerRules
import dev.delicate.util.anticheat.ServerVersion
import dev.delicate.util.anticheat.TimerBalance
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.combat.crystal.CrystalTracker
import dev.delicate.util.entity.BotDetector
import dev.delicate.util.entity.EntityTracker
import dev.delicate.util.entity.FakePlayerRegistry
import dev.delicate.util.entity.PopTracker
import dev.delicate.util.entity.ProjectileSync
import dev.delicate.util.player.HotbarResync
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.OffhandManager
import dev.delicate.util.player.SessionTicks
import dev.delicate.util.player.Teleports
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationSpoof
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory

object DelicateMod : ClientModInitializer {
    const val NAME = "Delicate"

    /** The jar's own version, from mod_version in gradle.properties. */
    val VERSION: String =
        FabricLoader
            .getInstance()
            .getModContainer("delicate")
            .map { it.metadata.version.friendlyString }
            .orElse(UNKNOWN_VERSION)

    const val UNKNOWN_VERSION = "unknown"

    val logger = LoggerFactory.getLogger(NAME)
    val mc: Minecraft get() = Minecraft.getInstance()

    private var guiKeyWasDown = false

    override fun onInitializeClient() {
        logger.info("$NAME $VERSION loading...")
        // Before anything touches AWT: Java settles "headless" once, and StreamerMode's overlay needs a real window.
        StreamOverlay.allowWindows()

        ClientLifecycle.register(
            RotationManager,
            RotationSpoof,
            InventoryManager,
            HotbarResync,
            OffhandManager,
            TargetManager,
            CombatManager,
            DamageManager,
            ServerStats,
            ServerQueue,
            ServerRules,
            ChatGuard,
            ActionScheduler,
            EntityTracker,
            PopTracker,
            FakePlayerRegistry,
            BotDetector,
            CrystalTracker,
            ProjectileSync,
            NetworkModel,
            PacketLedger,
            PositionTicks,
            FastBreakModel,
            TimerBalance,
            GrimSelfCheck,
            NcpModel,
            CameraState,
            BounceSmoothing,
            CombatCoordinator,
            SessionTicks,
        )

        WorldRenderDispatcher.init()
        ServerStats.init()
        CombatCoordinator.init()
        SessionTicks.init()
        PacketLedger.init()
        NcpModel.init()
        DamageManager.init()
        NetworkModel.init()
        Teleports.init()
        CrystalTracker.init()
        TargetManager.init()
        ProjectileSync.init()
        ServerQueue.init()
        ServerRules.init()
        ServerVersion.init()

        // A saved proxy has to be in place before the first connection, not only once the account screen has been opened.
        ProxyManager.ensureLoaded()
        FriendManager.load(ConfigManager::friendLists)
        EnemyManager.load()
        KitManager.load()

        ModuleManager.init()
        CommandManager.init()
        // Fabric runs this before the options, window and renderer exist. Loading the config turns modules on, so it
        // waits until the game has started. The update check and plugins come after the config because both read it.
        ClientLifecycleEvents.CLIENT_STARTED.register {
            ConfigManager.load("default")
            UpdateCheck.start()
            PluginManager.init()
        }

        ClientEvents.init()
        GuiHint.init()
        dev.delicate.render.XRayGlowModel.register()

        EventBus.on<ClientTickEvent> { event ->
            DamageManager.tick()
            CombatManager.tick()
            handleGuiKey(event.mc)
            SharpFonts.tick()
        }

        logger.info("$NAME loaded — ${ModuleManager.modules.size} modules registered")
    }

    private fun handleGuiKey(client: Minecraft) {
        // A cleared Open Key falls back to Right Shift: there has to be some way back in.
        val openKey = ClickGuiModule.instance?.openKey
        val bind = if (openKey != null && openKey.isBound) openKey.value else InputConstants.KEY_RSHIFT
        val guiKeyDown = Binds.isDown(bind)
        val screen = client.gui.screen()

        val canOpen = screen == null || screen is DelicateMainMenu
        if (guiKeyDown && !guiKeyWasDown && (canOpen || screen is ClickGui)) {
            if (screen is ClickGui) {
                if (screen.consumeBoundKey(Binds.code(bind))) {
                    guiKeyWasDown = true
                    return
                }
                // onClose saves the config and returns to the previous screen.
                screen.onClose()
            } else {
                client.setScreenAndShow(ClickGui(screen))
            }
        }
        guiKeyWasDown = guiKeyDown
    }
}
