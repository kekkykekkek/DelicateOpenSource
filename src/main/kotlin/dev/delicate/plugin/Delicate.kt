package dev.delicate.plugin

import dev.delicate.DelicateMod
import dev.delicate.config.ConfigManager
import dev.delicate.friend.FriendManager
import dev.delicate.util.ActionScheduler
import dev.delicate.util.ServerStats
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.entity.PopTracker
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import java.util.UUID
import java.util.function.Predicate

/**
 * The client's services, for plugins: the same rotations, hotbar, placement and combat state Delicate's own modules
 * use, so a plugin's module shares the head and hotbar with them, follows the anti-cheat settings, and lets go of
 * everything when it is switched off. Covered by [PluginApi.VERSION].
 *
 * An `owner` is whatever holds a request, normally the module making it; disabling a module releases its rotation,
 * hotbar slot and queued placements. A higher `priority` wins; the client's modules use 2 (utility) to 60 (surround).
 *
 * ```kotlin
 * Delicate.rotations.lookAt(this, target)
 * if (Delicate.placement.canPlace(pos)) Delicate.placement.place(this, pos, Delicate.hotbar.find(Items.OBSIDIAN))
 * ```
 */
object Delicate {
    @JvmField val friends = Friends

    @JvmField val rotations = Rotations

    @JvmField val hotbar = Hotbar

    @JvmField val placement = Placement

    @JvmField val combat = Combat

    @JvmField val server = Server

    /** The priority the client's utility modules use; a plugin module that has no reason to outrank them uses it too. */
    const val UTILITY = 2

    object Friends {
        fun isFriend(entity: Entity?): Boolean = entity is Player && FriendManager.isFriend(entity.uuid)

        fun isFriend(uuid: UUID): Boolean = FriendManager.isFriend(uuid)

        fun isFriend(name: String): Boolean = FriendManager.findByName(name) != null

        /** Adds [player]; false when they already were one. */
        fun add(player: Player): Boolean = FriendManager.add(player.uuid, player.name.string).also { ConfigManager.markDirty() }

        fun remove(uuid: UUID): Boolean = FriendManager.remove(uuid).also { ConfigManager.markDirty() }

        /** Every friend's last known name. */
        fun names(): List<String> = FriendManager.all().map { it.lastName }
    }

    object Rotations {
        /** Faces [yaw] and [pitch] for [owner] until [release]; server-side only when the user keeps rotations silent. */
        @JvmOverloads
        fun request(
            owner: Any,
            yaw: Float,
            pitch: Float,
            priority: Int = UTILITY,
        ) = RotationManager.submit(owner, yaw, pitch, priority)

        /** Faces [point] from the player's eyes. */
        @JvmOverloads
        fun lookAt(
            owner: Any,
            point: Vec3,
            priority: Int = UTILITY,
        ) {
            val player = DelicateMod.mc.player ?: return
            val (yaw, pitch) = RotationUtil.rotationsTo(player.eyePosition, point)
            request(owner, yaw, pitch, priority)
        }

        /** Faces the middle of [entity]. */
        @JvmOverloads
        fun lookAt(
            owner: Any,
            entity: Entity,
            priority: Int = UTILITY,
        ) = lookAt(owner, entity.boundingBox.center, priority)

        /** Gives the head back to whoever else wants it, easing rather than snapping. */
        fun release(owner: Any) = RotationManager.withdraw(owner)

        /** Whether the head is [owner]'s and has reached its target, so an action now is seen at that look. */
        fun isFacing(owner: Any): Boolean = RotationManager.isSettled(owner)
    }

    object Hotbar {
        /** The first hotbar slot (0-8) holding one of [items], or -1. */
        fun find(vararg items: Item): Int = InventoryManager.findHotbarSlot(*items)

        /** The first hotbar slot (0-8) whose stack matches [test], or -1. */
        fun find(test: Predicate<ItemStack>): Int = InventoryManager.findHotbarSlot { test.test(it) }

        /**
         * Runs [action] holding [slot], then goes back to the slot before once the action's packets are out. False
         * when the slot cannot be taken now (another module holds it, or the anti-cheat settings rule it out).
         */
        fun withSlot(
            slot: Int,
            action: Runnable,
        ): Boolean = InventoryManager.withSlot(slot) { action.run() }

        /** Keeps [slot] selected for [owner] until [release]. */
        @JvmOverloads
        fun hold(
            owner: Any,
            slot: Int,
            priority: Int = UTILITY,
        ) = InventoryManager.requestSlot(owner, slot, priority)

        fun release(owner: Any) = InventoryManager.releaseSlot(owner)
    }

    object Placement {
        /** Whether a block can go at [pos] now: the space is free and there is a face in reach to place against. */
        fun canPlace(pos: BlockPos): Boolean {
            val player = DelicateMod.mc.player ?: return false
            val level = DelicateMod.mc.level ?: return false
            return BlockPlacer.resolve(level, player, pos) != null
        }

        /**
         * Places the block in hotbar [slot] at [pos] for [owner], without moving the visible hotbar. It aims first
         * and places once the server holds the look, as the client's own modules do; [onPlaced] runs when the click
         * is sent. False when there is nothing to place against or [slot] is not a hotbar slot.
         */
        @JvmOverloads
        fun place(
            owner: Any,
            pos: BlockPos,
            slot: Int,
            priority: Int = UTILITY,
            onPlaced: Runnable? = null,
        ): Boolean {
            if (slot !in 0..8) return false
            val player = DelicateMod.mc.player ?: return false
            val level = DelicateMod.mc.level ?: return false
            val target = BlockPlacer.resolve(level, player, pos) ?: return false
            BlockPlacer.submit(
                owner = owner,
                target = target,
                mode = PlaceMode.STRICT,
                priority = priority,
                silentSlot = slot,
                onPlaced = onPlaced?.let { { it.run() } },
            )
            return true
        }

        /** Whether [owner] still has a placement waiting for its look. */
        fun isPending(owner: Any): Boolean = ActionScheduler.hasPending(owner)
    }

    object Combat {
        /** The player the client's combat modules are fighting, or null. */
        val target: Player? get() = CombatManager.getTarget()

        /** Totems [player] has popped since the client started watching them. */
        fun pops(player: Player): Int = PopTracker.count(player.uuid)

        /** Damage an end crystal exploding at [pos] would do to [target], after armour and effects. */
        fun crystalDamage(
            pos: Vec3,
            target: LivingEntity,
        ): Float = DamageManager.calculateCrystalDamage(pos, target)
    }

    object Server {
        /** Ticks per second the server is managing, from the time between its updates; 20 when unknown. */
        val tps: Float get() = ServerStats.tps

        /** The player's latency in milliseconds, or -1 when unknown. */
        val ping: Int
            get() {
                val mc = DelicateMod.mc
                val player = mc.player ?: return -1
                return mc.connection?.getPlayerInfo(player.uuid)?.latency ?: -1
            }

        /** The address of the server being played on, or null in singleplayer and menus. */
        val address: String? get() = DelicateMod.mc.currentServer?.ip

        val singleplayer: Boolean get() = DelicateMod.mc.hasSingleplayerServer()
    }
}
