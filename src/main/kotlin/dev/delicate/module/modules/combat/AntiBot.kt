package dev.delicate.module.modules.combat

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.entity.BotDetector
import dev.delicate.util.input.Keys
import net.minecraft.world.entity.player.Player
import java.util.UUID

/** Keeps the aura off things that only look like players. */
class AntiBot :
    Module(
        name = "AntiBot",
        description = "Ignores bots when picking combat targets",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    private val tabList =
        bool("Tab List", "Treat a player with no tab list entry as a bot", true)

    private val invalidName =
        bool("Invalid Name", "Treat an impossible username as a bot", true)

    private val stacked =
        bool("Stacked", "Treat players sharing one position as bots", true)

    private val zeroPing =
        bool("Zero Ping", "Treat a tab entry reporting no latency as a bot", false)

    private val motionless =
        bool("Motionless", "Treat a player who never moves or turns as a bot. Catches AFK players too", false)

    private val motionlessTicks =
        int("Still For", "Ticks without moving or turning before the check fires", 100, 20, 600)
            .visibleWhen { motionless.value }

    private val notify =
        bool("Notify", "Print a line the first time each bot is spotted", false)

    private val announced = HashSet<UUID>()

    override fun onEnable() {
        announced.clear()
        publish()

        onEvent<PreTickEvent> { event ->
            publish()
            BotDetector.tick()

            if (!notify.value) return@onEvent

            val level = event.mc.level ?: return@onEvent
            val self = event.mc.player ?: return@onEvent

            for (player in level.players()) {
                if (player === self) continue
                if (player.uuid in announced) continue

                val reason = BotDetector.reason(player) ?: continue
                announced.add(player.uuid)
                report(player, reason)
            }
        }
    }

    override fun onDisable() {
        BotDetector.enabled = false
        announced.clear()
    }

    override fun onReset(reason: ResetReason) = announced.clear()

    private fun publish() {
        BotDetector.enabled = true
        BotDetector.checkTabList = tabList.value
        BotDetector.checkName = invalidName.value
        BotDetector.checkStacked = stacked.value
        BotDetector.checkZeroPing = zeroPing.value
        BotDetector.checkMotionless = motionless.value
        BotDetector.motionlessTicks = motionlessTicks.value
    }

    private fun report(
        player: Player,
        reason: String,
    ) {
        CommandManager.chat("§5[AntiBot] §r${player.gameProfile.name} §7ignored: $reason")
    }
}
