package dev.delicate.module.modules.client

import dev.delicate.DelicateMod
import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.ConnectionJoinEvent
import dev.delicate.event.events.EntitiesRemovedEvent
import dev.delicate.event.events.EntityDeathEvent
import dev.delicate.event.events.EntitySpawnEvent
import dev.delicate.event.events.ModuleToggleEvent
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.TotemPopEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.mixin.accessor.ChatComponentAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.modules.render.HudModule
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ServerQueue
import net.minecraft.client.GuiMessage
import net.minecraft.client.GuiMessageTag
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl
import net.minecraft.world.phys.Vec3
import java.util.UUID

/** Chat lines for things worth knowing the moment they happen. */
class Notifications :
    Module(
        name = "Notifications",
        description = "Chat messages for module toggles, totem pops, deaths after pops, pearls, and players joining or leaving",
        category = Category.CLIENT,
        hidden = true,
    ) {
    private val toggles = bool("Toggles", "Say in chat when a module is switched on or off", true)
    private val replaceToggles =
        bool("Replace Toggles", "Each toggle message replaces the last one instead of stacking", true)
            .visibleWhen { toggles.value }
    private val pops = bool("Totem Pops", "Say in chat when a player pops a totem", true)
    private val popDeaths = bool("Pop Deaths", "Say in chat when a player dies after popping", true)
    private val self = bool("Self", "Include your own pops", true)
    private val friends = bool("Friends", "Include friends' pops", true)
    private val replacePops =
        bool("Replace Pops", "A player's newest pop line replaces their previous one", true)
            .visibleWhen { pops.value }
    private val pearls = bool("Pearls", "Say in chat when another player throws an ender pearl, then where it lands", true)
    private val joins =
        bool("Joins & Leaves", "Say in chat when a player joins or leaves the server, read from the tab list even where the server hides it", false)
    private val joinsFriendsOnly = bool("Only Friends", "Only for friends and enemies", false).visibleWhen { joins.value }

    /** When the current connection started; the tab list that arrives with it is not news. */
    private var connectedAt = 0L

    /** Pops since each player's last death, which is what a pop count means mid-fight. */
    private val lifePops = HashMap<UUID, Int>()

    private var lastToggleLine: GuiMessage? = null

    /** Other players' pearls in flight, by entity id. */
    private val flying = HashMap<Int, Pearl>()

    private class Pearl(
        val entity: ThrownEnderpearl,
        val owner: String,
        val start: Vec3,
        var line: GuiMessage?,
    )
    private val lastPopLine = HashMap<UUID, GuiMessage>()

    override fun onRegister() {
        EventBus.on<ModuleToggleEvent> { event ->
            if (!enabled || !toggles.value) return@on
            val module = event.module
            if (module === this || module is HudModule) return@on
            if (mc.player == null) return@on
            val state = if (event.enabled) "§aon" else "§coff"
            lastToggleLine = say("§f${module.name} §7$state", if (replaceToggles.value) lastToggleLine else null)
        }

        EventBus.on<TotemPopEvent> { event ->
            val player = event.player
            val n = (lifePops[player.uuid] ?: 0) + 1
            lifePops[player.uuid] = n
            if (!enabled || !pops.value || !include(player)) return@on
            val previous = if (replacePops.value) lastPopLine[player.uuid] else null
            say("${nameOf(player)} §7popped §f$n §7${totems(n)}", previous)?.let { lastPopLine[player.uuid] = it }
        }

        EventBus.on<ConnectionJoinEvent> { connectedAt = System.currentTimeMillis() }

        EventBus.on<PacketReceiveEvent> { event ->
            if (!enabled || !joins.value || ServerQueue.inQueue) return@on
            if (System.currentTimeMillis() - connectedAt < JOIN_GRACE_MS) return@on
            when (val packet = event.packet) {
                is ClientboundPlayerInfoUpdatePacket -> {
                    val added = packet.newEntries()
                    // A burst is a tab list being resent, not people arriving.
                    if (added.isEmpty() || added.size > MAX_JOIN_BURST) return@on
                    val names = added.mapNotNull { entry -> entry.profile?.let { entry.profileId to it.name } }
                    mc.execute { names.forEach { (id, name) -> announce(id, name, joined = true) } }
                }

                is ClientboundPlayerInfoRemovePacket -> {
                    val ids = packet.profileIds()
                    if (ids.size > MAX_JOIN_BURST) return@on
                    mc.execute {
                        for (id in ids) {
                            val name = mc.connection?.getPlayerInfo(id)?.profile?.name ?: continue
                            announce(id, name, joined = false)
                        }
                    }
                }
            }
        }

        EventBus.on<EntitySpawnEvent> { event ->
            val pearl = event.entity as? ThrownEnderpearl ?: return@on
            val owner = pearl.owner as? Player ?: return@on
            if (!enabled || !pearls.value || owner === mc.player) return@on
            val name = nameOf(owner)
            flying[pearl.id] = Pearl(pearl, name, pearl.position(), say("$name §7threw a pearl", null))
        }

        EventBus.on<EntitiesRemovedEvent> { event ->
            if (flying.isEmpty()) return@on
            val player = mc.player
            event.ids.forEach { id ->
                val pearl = flying.remove(id) ?: return@forEach
                // Out of tracking range it was only forgotten by the client, not landed.
                if (!enabled || !pearls.value || player == null || pearl.entity.distanceTo(player) > PEARL_TRACK_RANGE) return@forEach
                val at = pearl.entity.blockPosition()
                val travelled = pearl.entity.position().distanceTo(pearl.start)
                say(
                    "${pearl.owner}§7's pearl landed at §f${at.x}, ${at.y}, ${at.z} §7(§f${travelled.toInt()}m§7)",
                    pearl.line,
                )
            }
        }

        EventBus.on<EntityDeathEvent> { event ->
            val player = event.entity as? Player ?: return@on
            val n = lifePops.remove(player.uuid) ?: 0
            lastPopLine.remove(player.uuid)
            if (!enabled || !popDeaths.value || n == 0 || !include(player)) return@on
            say("${nameOf(player)} §7died after popping §f$n §7${totems(n)}", null)
        }
    }

    override fun onReset(reason: ResetReason) {
        flying.clear()
        if (reason == ResetReason.RESPAWN) return
        lifePops.clear()
        lastPopLine.clear()
        lastToggleLine = null
    }

    private fun include(player: Player): Boolean {
        if (player === mc.player) return self.value
        if (FriendManager.isFriend(player.uuid)) return friends.value
        return true
    }

    private fun nameOf(player: Player): String {
        val colour =
            when {
                player === mc.player -> "§d"
                FriendManager.isFriend(player.uuid) -> "§b"
                EnemyManager.isEnemy(player.uuid) -> "§c"
                else -> "§f"
            }
        return colour + player.gameProfile.name
    }

    private fun totems(n: Int) = if (n == 1) "totem" else "totems"

    private fun announce(
        id: UUID,
        name: String,
        joined: Boolean,
    ) {
        if (id == mc.player?.uuid) return
        val friend = FriendManager.isFriend(id)
        val enemy = EnemyManager.isEnemy(id)
        if (joinsFriendsOnly.value && !friend && !enemy) return
        val colour =
            when {
                friend -> "\u00a7b"
                enemy -> "\u00a7c"
                else -> "\u00a7f"
            }
        say("$colour$name ${if (joined) "\u00a7ajoined" else "\u00a7cleft"}", null)
    }

    /** Adds a line in the client's chat style, removing [replacing] first if it is still in the history. */
    private fun say(
        text: String,
        replacing: GuiMessage?,
    ): GuiMessage? {
        val chat = mc.gui.chat
        val history = (chat as ChatComponentAccessor).delicateAllMessages()
        if (replacing != null && history.removeIf { it === replacing }) chat.delicateRefreshTrimmed()
        chat.addMessage(Component.literal("§8[§5${DelicateMod.NAME}§8] §r$text"), null, GuiMessageTag.systemSinglePlayer())
        // Newest first.
        return history.firstOrNull()
    }

    private companion object {
        const val JOIN_GRACE_MS = 5000L
        const val MAX_JOIN_BURST = 3

        /** Just inside the 64 blocks a client tracks a pearl. */
        const val PEARL_TRACK_RANGE = 60f
    }
}
