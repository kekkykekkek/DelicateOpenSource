package dev.delicate.module.modules.misc

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.EntityDeathEvent
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ChatGuard
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.entity.FakePlayerRegistry
import dev.delicate.util.entity.PopTracker
import net.minecraft.world.entity.player.Player
import java.util.UUID

/** Says something in chat when a player you were fighting dies, and keeps your kill streak. */
class AutoEZ :
    Module(
        name = "AutoEZ",
        description = "Sends a message when a player you were fighting dies, and counts your kill streak",
        category = Category.MISC,
    ) {
    private val messages =
        text(
            "Messages",
            "One is picked at random each kill; separate them with |. {name}, {pops} and {streak} are filled in",
            "GG {name} | {name} popped {pops} and still went down | {streak} in a row, {name}",
            MAX_TEXT,
        )
    private val clientSide = bool("Client Side", "Only show the message to yourself", false)
    private val whisper = bool("Whisper", "Send it to the dead player only, with /msg", false)
    private val onTwoBeeTwoTee =
        bool("On 2b2t", "Send on 2b2t too, whose rules can mute or ban an account for automated chat", false)
            .visibleWhen { !clientSide.value }
    private val window = int("Window", "Seconds after you last fought someone that their death still counts", 10, 2, 60)
    private val delay = int("Delay", "Seconds at least between two messages", 3, 0, 30)
    private val fakePlayers = bool("Fake Players", "Count practice dummies too", false)
    private val resetOnDeath = bool("Reset On Death", "Your streak starts over when you die", true)

    /** When each player was last the combat target. */
    private val fought = HashMap<UUID, Long>()
    private var streak = 0
    private var lastMessage = 0L

    override val info: String get() = streak.toString()

    override fun onEnable() {
        fought.clear()
        ChatGuard.warnIfHeld(this, clientSide.value || onTwoBeeTwoTee.value)

        onEvent<ClientTickEvent> {
            val target = CombatManager.getTarget() ?: return@onEvent
            fought[target.uuid] = System.currentTimeMillis()
        }

        onEvent<EntityDeathEvent> { event -> onDeath(event.entity as? Player ?: return@onEvent) }
    }

    override fun onReset(reason: ResetReason) {
        fought.clear()
    }

    private fun onDeath(player: Player) {
        val self = mc.player ?: return
        if (player === self) {
            if (resetOnDeath.value) streak = 0
            fought.clear()
            return
        }
        if (FriendManager.isFriend(player.uuid)) return
        if (!fakePlayers.value && FakePlayerRegistry.isFake(player)) return

        val since = fought.remove(player.uuid) ?: return
        val now = System.currentTimeMillis()
        if (now - since > window.value * 1000L) return

        streak++
        if (now - lastMessage < delay.value * 1000L) return
        lastMessage = now
        send(player, compose(player))
    }

    private fun compose(player: Player): String? {
        val options = messages.value.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (options.isEmpty()) return null
        val name = player.gameProfile.name
        return options
            .random()
            .replace("{name}", name)
            .replace("{pops}", PopTracker.count(player.uuid).toString())
            .replace("{streak}", streak.toString())
    }

    private fun send(
        player: Player,
        line: String?,
    ) {
        if (line == null) return
        when {
            clientSide.value -> CommandManager.chat("§7$line")
            !ChatGuard.allows(this, onTwoBeeTwoTee.value) -> return
            whisper.value -> mc.connection?.sendCommand("msg ${player.gameProfile.name} $line")
            else -> mc.connection?.sendChat(line)
        }
    }

    private companion object {
        const val MAX_TEXT = 512
    }
}
