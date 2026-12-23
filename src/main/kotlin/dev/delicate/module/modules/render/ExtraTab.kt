package dev.delicate.module.modules.render

import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.ColorSource
import net.minecraft.client.multiplayer.PlayerInfo
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.TextColor
import net.minecraft.world.level.GameType

/** A longer, more useful player list. */
class ExtraTab :
    Module(
        name = "ExtraTab",
        description = "More players in the tab list, friends first, ping as numbers",
        category = Category.RENDER,
    ) {
    private val maxPlayers = int("Max Players", "How many players the list may show; vanilla stops at 80", 200, 80, 1000)
    private val sort = enum("Sort", listOf("Vanilla", "Ping", "Name"), 0, "Order of the list; Ping puts the lowest latency first")
    private val friendsFirst = bool("Friends First", "List friends above everyone else", true)
    private val onlyFriends = bool("Only Friends", "List only friends and yourself", false)
    private val pingNumbers = bool("Ping Numbers", "Show latency in milliseconds instead of bars", true)
    private val highlight = bool("Highlight", "Colour friends, enemies and yourself", true)
    private val friendColor = color("Friend Color", default = ModColor(85, 255, 255, 255), sync = ColorSource.FRIEND).visibleWhen { highlight.value }
    private val enemyColor = color("Enemy Color", default = ModColor(255, 110, 20, 255), sync = ColorSource.ENEMY).visibleWhen { highlight.value }
    private val selfColor = color("Self Color", default = ModColor(255, 170, 255, 255)).visibleWhen { highlight.value }

    /** The list to draw, or null to leave vanilla's. */
    fun players(all: Collection<PlayerInfo>): List<PlayerInfo>? {
        if (!enabled) return null
        val self = mc.player?.uuid
        val shown = if (onlyFriends.value) all.filter { it.profile.id == self || FriendManager.isFriend(it.profile.id) } else all
        val order =
            when (sort.value) {
                1 -> PING_ORDER
                2 -> NAME_ORDER
                else -> VANILLA_ORDER
            }
        var sorted = shown.sortedWith(order)
        // Stable, so the chosen order holds inside each group.
        if (friendsFirst.value) sorted = sorted.sortedByDescending { FriendManager.isFriend(it.profile.id) }
        return sorted.take(maxPlayers.value)
    }

    /** [name] recoloured for a friend, an enemy or you; null leaves it as it is. */
    fun recolor(
        info: PlayerInfo,
        name: Component,
    ): Component? {
        if (!enabled || !highlight.value) return null
        val id = info.profile.id
        val argb =
            when {
                id == mc.player?.uuid -> selfColor.value.argb
                FriendManager.isFriend(id) -> friendColor.value.argb
                EnemyManager.isEnemy(id) -> enemyColor.value.argb
                else -> return null
            }
        return name.copy().withStyle { it.withColor(TextColor.fromRgb(argb and 0xFFFFFF)) }
    }

    /** Whether ping should be drawn as a number; see [pingColor]. */
    fun numbers(): Boolean = enabled && pingNumbers.value

    private companion object {
        /** `PlayerTabOverlay.PLAYER_COMPARATOR`, so the list reads the way vanilla's does. */
        val VANILLA_ORDER: Comparator<PlayerInfo> =
            Comparator
                .comparingInt<PlayerInfo> { -it.tabListOrder }
                .thenComparingInt { if (it.gameMode == GameType.SPECTATOR) 1 else 0 }
                .thenComparing { p: PlayerInfo -> p.team?.name ?: "" }
                .thenComparing({ p: PlayerInfo -> p.profile.name }, String.CASE_INSENSITIVE_ORDER)

        val NAME_ORDER: Comparator<PlayerInfo> = Comparator.comparing({ p: PlayerInfo -> p.profile.name }, String.CASE_INSENSITIVE_ORDER)

        /** Unknown latency (negative) goes last rather than first. */
        val PING_ORDER: Comparator<PlayerInfo> =
            Comparator
                .comparingInt<PlayerInfo> { if (it.latency < 0) Int.MAX_VALUE else it.latency }
                .thenComparing(NAME_ORDER)
    }

    fun pingColor(ms: Int): Int = when {
        ms < 0 -> 0xFFAAAAAA.toInt()
        ms < 100 -> 0xFF55FF55.toInt()
        ms < 250 -> 0xFFFFFF55.toInt()
        ms < 500 -> 0xFFFFAA00.toInt()
        else -> 0xFFFF5555.toInt()
    }
}
