package dev.delicate.util.player

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.mixin.accessor.FireworkRocketAccessor
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.PacketLedger
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.projectile.FireworkRocketEntity
import net.minecraft.world.item.CrossbowItem
import net.minecraft.world.item.Items

/**
 * The mechanical half of elytra flight, shared by ElytraFly and ElytraBoost so the two cannot drift
 * apart on takeoff or rocket handling.
 */
object ElytraHelper {
    private val mc
        get() = Minecraft.getInstance()

    fun isWearing(player: LocalPlayer): Boolean {
        val chest = player.getItemBySlot(EquipmentSlot.CHEST)
        return LivingEntity.canGlideUsing(chest, EquipmentSlot.CHEST)
    }

    /** Durability left on the equipped elytra, or [Int.MAX_VALUE] when it cannot break. */
    fun durabilityLeft(player: LocalPlayer): Int {
        val chest = player.getItemBySlot(EquipmentSlot.CHEST)
        if (chest.maxDamage <= 0) return Int.MAX_VALUE
        return chest.maxDamage - chest.damageValue
    }

    /** True when the player is airborne and free to deploy. */
    fun canDeploy(player: LocalPlayer): Boolean {
        if (player.onGround()) return false
        if (player.isInWater) return false
        if (player.onClimbable()) return false
        return !player.isFallFlying
    }

    /** Sends the deploy packet by hand. Prefer [Takeoff]; this flags Grim `ElytraB`. */
    fun deploy(player: LocalPlayer) {
        player.connection.send(
            ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING),
        )
    }

    /** Takes off by pressing jump so vanilla sends the deploy in the order Grim `ElytraB` expects. */
    class Takeoff {
        private var pending = false

        fun request() {
            pending = true
        }

        fun cancel() {
            pending = false
        }

        fun onInput(
            event: MovementInputEvent,
            player: LocalPlayer,
        ) {
            if (!pending) return

            if (!canDeploy(player) || !isWearing(player)) {
                pending = false
                return
            }

            if (event.wasJumping) {
                // Release this tick to create a press edge.
                event.jump = false
                return
            }

            event.jump = true
            pending = false
        }
    }

    /** Whether a rocket is attached to [player] and still pushing them. */
    fun boosted(player: LocalPlayer): Boolean = player
        .level()
        .getEntitiesOfClass(FireworkRocketEntity::class.java, player.boundingBox.inflate(ROCKET_SEARCH))
        .any {
            @Suppress("CAST_NEVER_SUCCEEDS")
            it.isAlive && (it as FireworkRocketAccessor).getAttachedToEntity() === player
        }

    /**
     * About how many more ticks the rockets on [player] will push, or 0 for none. The server picks each rocket's life
     * at random, so this uses the average for its flight duration.
     */
    fun boostTicksLeft(player: LocalPlayer): Int {
        var left = 0
        for (rocket in player.level().getEntitiesOfClass(FireworkRocketEntity::class.java, player.boundingBox.inflate(ROCKET_SEARCH))) {
            @Suppress("CAST_NEVER_SUCCEEDS")
            val accessor = rocket as FireworkRocketAccessor
            if (!rocket.isAlive || accessor.getAttachedToEntity() !== player) continue
            val flight = rocket.item.get(DataComponents.FIREWORKS)?.flightDuration() ?: 1
            left = maxOf(left, ROCKET_TICKS_PER_FLIGHT * (flight + 1) + ROCKET_TICKS_SPREAD - accessor.getLife())
        }
        return left.coerceAtLeast(0)
    }

    /** An attached rocket sits on the player; this only has to find it. */
    private const val ROCKET_SEARCH = 3.0

    /** `FireworkRocketEntity`: ten ticks a flight level, plus two random spreads that average five more. */
    private const val ROCKET_TICKS_PER_FLIGHT = 10
    private const val ROCKET_TICKS_SPREAD = 5

    /** The longest use a hotbar rocket waits out, in ticks: a bite or a drink (a honey bottle is 40), a crossbow's load. */
    private const val WAIT_OUT_TICKS = 100

    /** How long past a full load a hotbar rocket still waits for the crossbow's release, in ticks. */
    private const val RELEASE_TICKS = 10

    /** [rocketSource] answers: the off hand's rocket, or none at all. A hotbar rocket is its slot, 0 to 8. */
    private const val FROM_OFFHAND = -1
    private const val NO_ROCKET = -2

    fun findRocketSlot(player: LocalPlayer): Int {
        for (i in 0..8) {
            if (player.inventory.getItem(i).item == Items.FIREWORK_ROCKET) return i
        }
        return -1
    }

    /**
     * Fires one rocket, preferring the offhand so the hotbar selection is left alone. A held-slot change would end a
     * main-hand use, so without an offhand rocket this returns false through a short use ([WAIT_OUT_TICKS] or less) and
     * interrupts a longer one. Also false while [rocketHeldBack]; try again next tick.
     */
    fun useRocket(
        player: LocalPlayer,
        preferOffhand: Boolean,
        silent: Boolean,
    ): Boolean {
        val interaction = mc.gameMode ?: return false
        if (rocketHeldBack(player, preferOffhand, silent)) return false
        val source = rocketSource(player, preferOffhand)
        if (source == NO_ROCKET) return false
        if (source == FROM_OFFHAND) {
            interaction.useItem(player, InteractionHand.OFF_HAND)
            return true
        }

        val use = {
            interaction.useItem(player, InteractionHand.MAIN_HAND)
            Unit
        }

        // A swap the slot rules refuse fires nothing, so the answer is theirs.
        return if (silent) InventoryManager.withServerSlot(source, use) else InventoryManager.withSlot(source, use)
    }

    /**
     * Whether [useRocket] holds its rocket back this tick despite having some: a use was just let go (Grim's
     * experimental `PacketOrderI`), a hotbar swap may not go (`PacketOrderE`, or a slot another module holds), or a
     * short main-hand use would be ended by it. Check this before warning that rockets ran out.
     */
    fun rocketHeldBack(
        player: LocalPlayer,
        preferOffhand: Boolean,
        silent: Boolean,
    ): Boolean {
        val source = rocketSource(player, preferOffhand)
        if (source == NO_ROCKET) return false
        if (AntiCheatConfig.experimental && PacketLedger.tick.released) return true
        if (source == FROM_OFFHAND) return false
        if (swapRefused(player, source, silent)) return true
        if (!player.isUsingItem || player.usedItemHand != InteractionHand.MAIN_HAND) return false
        val stack = player.useItem
        if (stack.item is CrossbowItem) return player.ticksUsingItem < CrossbowItem.getChargeDuration(stack, player) + RELEASE_TICKS
        return stack.getUseDuration(player) <= WAIT_OUT_TICKS
    }

    /** Where [useRocket] takes its rocket from now: the off hand, a hotbar slot, or [NO_ROCKET]. */
    private fun rocketSource(
        player: LocalPlayer,
        preferOffhand: Boolean,
    ): Int {
        val offhand = player.offhandItem.item == Items.FIREWORK_ROCKET
        val holdingUse = player.isUsingItem && player.usedItemHand == InteractionHand.MAIN_HAND
        if (offhand && (preferOffhand || holdingUse)) return FROM_OFFHAND
        val slot = findRocketSlot(player)
        return when {
            slot >= 0 -> slot
            offhand -> FROM_OFFHAND
            else -> NO_ROCKET
        }
    }

    /** Whether the swap to hotbar [slot] would be refused now: what [InventoryManager.withServerSlot] or withSlot refuse. */
    private fun swapRefused(
        player: LocalPlayer,
        slot: Int,
        silent: Boolean,
    ): Boolean = if (silent) {
        InventoryManager.sentSlot() != slot && InventoryManager.slotLocked()
    } else {
        player.inventory.selectedSlot != slot && (InventoryManager.blocked(slot) || InventoryManager.slotLocked())
    }
}
