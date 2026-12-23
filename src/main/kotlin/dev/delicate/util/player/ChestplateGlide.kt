package dev.delicate.util.player

import dev.delicate.DelicateMod.mc
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.mixin.accessor.InteractionManagerAccessor
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents
import net.minecraft.world.item.enchantment.EnchantmentHelper

/** Glides wearing a chestplate: each deploy swaps the hotbar elytra on and off around START, so it never wears down. */
class ChestplateGlide {
    private var tick = 0
    private var lastStart = Int.MIN_VALUE / 2
    private var groundTick = Int.MIN_VALUE / 2

    /** Whether this tick's input should press jump: Grim's ElytraB wants it released at START and pressed after. */
    private var pressJump = false
    private var rocketQueued = false

    /** A click deploy's rocket, fired from the off hand at this tick's move packet; see [beforeMove]. */
    private var rocketAtMove = false

    /** Set by the owner each tick it wants the glider open. */
    var wanted = false

    /** Every Tick: the elytra goes on for each move packet, not only around a deploy (set by the owner each tick). */
    var everyTick = false

    /** The hotbar slot the elytra came from while it is on for this tick's move packet, else -1. */
    private var wornFrom = -1

    /** When [restore] last put the chestplate back, so a run of them is said once. */
    private var restoredAt = Int.MIN_VALUE / 2

    /** Ticks in a row without a ready glide; see [flightArmed]. */
    private var unreadyTicks = 0

    /** The elytra is on for the move packet going out: still chest flight, though the inventory shows it worn. */
    val wearingThroughMove: Boolean get() = wornFrom >= 0

    fun reset() {
        lastStart = Int.MIN_VALUE / 2
        groundTick = Int.MIN_VALUE / 2
        pressJump = false
        rocketQueued = false
        rocketAtMove = false
        wanted = false
        wornFrom = -1
        unreadyTicks = 0
    }

    /**
     * Whether a chestplate flight is on after this tick: [armed] is whether it was, [chest] whether the glide is ready,
     * and [takeoff] a press of jump that starts it. Ends on landing or after [UNREADY_TICKS] in a row without a ready
     * glide; a shorter gap doesn't end it.
     */
    fun flightArmed(
        armed: Boolean,
        chest: Boolean,
        takeoff: Boolean,
        onGround: Boolean,
    ): Boolean {
        unreadyTicks = if (chest) 0 else minOf(unreadyTicks + 1, UNREADY_TICKS)
        return when {
            chest && takeoff -> true
            onGround || unreadyTicks >= UNREADY_TICKS -> false
            else -> armed
        }
    }

    /** A chestplate (or anything but a glider) on, removable, and an elytra waiting in the hotbar. */
    fun ready(player: LocalPlayer): Boolean {
        val chest = player.getItemBySlot(EquipmentSlot.CHEST)
        if (chest.isEmpty || isGlider(chest)) return false
        if (EnchantmentHelper.has(chest, EnchantmentEffectComponents.PREVENT_ARMOR_CHANGE)) return false
        return elytraSlot(player) >= 0
    }

    /** The hotbar elytra, or -1. */
    fun elytraSlot(player: LocalPlayer): Int = (0..8).firstOrNull { isGlider(player.inventory.getItem(it)) } ?: -1

    /** Durability left on the hotbar elytra, which this never spends. */
    fun durabilityLeft(player: LocalPlayer): Int {
        val slot = elytraSlot(player)
        if (slot < 0) return 0
        val stack = player.inventory.getItem(slot)
        return stack.maxDamage - stack.damageValue
    }

    /** Fires one rocket in the next deploy, when the server counts us as gliding and will spawn it. */
    fun queueRocket() {
        rocketQueued = true
    }

    /** Tick start, before the input packet and the physics: reopens the glider when it is closed and we are airborne. */
    fun preTick(
        player: LocalPlayer,
        preferOffhand: Boolean,
    ) {
        tick++
        pressJump = false
        // A move packet that never went out last tick: the chestplate goes back before anything else.
        afterMove(player)
        if (player.onGround()) groundTick = tick
        // Holding a use or a silent aim, the chest slot goes by inventory click: a hotbar swap moves the held slot,
        // which ends any use, and its use packet carries the camera's rotation.
        val byClick = holdsUse(player) || RotationManager.spoofing
        // Grim cancels a click the server hears after an input with movement keys, sneak or sprint (MultiActionsC).
        // While deploys go by click the keys stay released, and a click waits until the server has heard that.
        if (byClick && wanted && !everyTick) InventoryManager.requestQuiet(player)
        if (everyTick || !wanted || player.isFallFlying || !ready(player)) return
        if (byClick && !InventoryManager.isInventoryQuiet(player)) return
        if (!canStart(player, byClick)) return

        val slot = elytraSlot(player)
        if (byClick) {
            // Elytra on, START while the server sees it, chestplate back. The rocket goes at the move packet, from the
            // off hand only: its use carries the packet's rotation and no held-slot change ends the charge.
            clickSwap(player, slot)
            player.connection.send(ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING))
            player.startFallFlying()
            clickSwap(player, slot)
            if (rocketQueued && player.offhandItem.`is`(Items.FIREWORK_ROCKET)) {
                rocketQueued = false
                rocketAtMove = true
            }
        } else {
            // Elytra on, START while the server sees it, the rocket while it counts us gliding, chestplate back.
            if (!equipSwap(player, slot)) return
            player.connection.send(ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING))
            player.startFallFlying()
            if (rocketQueued) {
                rocketQueued = false
                fireRocket(player, preferOffhand)
            }
            equipSwap(player, slot)
        }

        lastStart = tick
        pressJump = true
    }

    /**
     * At the head of the move packet: a click deploy's rocket goes out first. Every Tick: elytra on, then START, so the
     * server checks the move as elytra flight. [afterMove] shuts it before the server's own tick can wear the elytra.
     */
    fun beforeMove(player: LocalPlayer) {
        if (rocketAtMove) {
            rocketAtMove = false
            if (player.offhandItem.`is`(Items.FIREWORK_ROCKET)) sendUse(player, InteractionHand.OFF_HAND)
        }
        if (!everyTick || !wanted || wornFrom >= 0 || !ready(player) || !canWearThrough(player)) return
        val slot = elytraSlot(player)
        clickSwap(player, slot)
        player.connection.send(ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING))
        wornFrom = slot
        lastStart = tick
    }

    /**
     * Chestplate back, then START again, which without an elytra makes the server shut the glide. Every move then
     * starts from a shut glide.
     */
    fun afterMove(player: LocalPlayer) {
        val slot = wornFrom
        if (slot < 0) return
        wornFrom = -1
        clickSwap(player, slot)
        player.connection.send(ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING))
    }

    /**
     * Every Tick, mid-flight: if a glider is worn that this did not put on (a dropped swap, say), the hotbar's chest
     * piece goes back on so the elytra stops wearing down. Repeats are reported once in chat.
     */
    fun restore(player: LocalPlayer) {
        if (wornFrom >= 0 || player.onGround() || !player.getItemBySlot(EquipmentSlot.CHEST).has(DataComponents.GLIDER)) return
        val menu = player.inventoryMenu
        if (player.containerMenu !== menu || !menu.carried.isEmpty) return
        val slot = (0..8).firstOrNull { it != player.inventory.selectedSlot && isChestPiece(player.inventory.getItem(it)) } ?: return
        clickSwap(player, slot)
        if (tick - restoredAt > RESTORE_NOTE_TICKS) player.sendSystemMessage(Component.literal("ElytraFly: the elytra was left on, so the chestplate went back"))
        restoredAt = tick
    }

    /** Hides the swap from you: its equip sounds and the half-swapped inventory the server echoes in between. */
    fun onReceive(event: PacketReceiveEvent) {
        if (tick - lastStart > ECHO_TICKS) return
        val player = mc.player ?: return
        val packet = event.packet
        val hide =
            when (packet) {
                is ClientboundSoundPacket -> isSwapSound(player, packet)

                // Every Tick's swaps never leave the server half-swapped, so its inventory is always the truth: let it in.
                is ClientboundContainerSetContentPacket ->
                    !everyTick &&
                        packet.containerId() == InventoryMenu.CONTAINER_ID &&
                        isGlider(packet.items().getOrElse(InventoryMenu.ARMOR_SLOT_START + 1) { ItemStack.EMPTY }) &&
                        !isGlider(player.getItemBySlot(EquipmentSlot.CHEST))

                else -> false
            }
        if (hide) event.cancelled = true
    }

    /** Jump is pressed only on deploy ticks, so Grim always sees it released at START and pressed straight after. */
    fun onInput(event: MovementInputEvent) {
        if (wanted && !everyTick) event.jump = pressJump
    }

    private fun canStart(
        player: LocalPlayer,
        byClick: Boolean,
    ): Boolean {
        // Grim refuses START on the ground or the tick after it, and on consecutive ticks (ElytraC).
        if (tick - groundTick < 2 || tick - lastStart < 2) return false
        if (player.isPassenger || player.isInWater || player.abilities.flying) return false
        if (player.hasEffect(MobEffects.LEVITATION)) return false
        // ElytraB: the last input Grim has must show jump released.
        if (PacketLedger.lastInput.jump()) return false
        // Clicks carry no rotation, but need the inventory free and the held slot left alone. Grim cancels a click made
        // while moving, so there the deploy is refused.
        if (byClick) {
            return player.containerMenu === player.inventoryMenu && elytraSlot(player) != player.inventory.selectedSlot &&
                PacketLedger.canSend(PacketLedger.Category.INVENTORY, CLICKS_PER_DEPLOY)
        }
        // Use packets carry a rotation that must match the tick's movement packet (Grim BadPacketsJ).
        return !RotationManager.spoofing
    }

    /** Every Tick's swaps: clicks only, airborne, the inventory free and the held slot left alone. */
    private fun canWearThrough(player: LocalPlayer): Boolean {
        if (player.onGround() || player.isPassenger || player.isInWater || player.abilities.flying) return false
        if (player.hasEffect(MobEffects.LEVITATION)) return false
        val menu = player.inventoryMenu
        return player.containerMenu === menu && menu.carried.isEmpty && elytraSlot(player) != player.inventory.selectedSlot &&
            PacketLedger.canSend(PacketLedger.Category.INVENTORY, CLICKS_PER_DEPLOY)
    }

    /** Anything worn on the chest that is no glider. */
    private fun isChestPiece(stack: ItemStack): Boolean = !stack.isEmpty &&
        !stack.has(DataComponents.GLIDER) &&
        stack.get(DataComponents.EQUIPPABLE)?.slot() == EquipmentSlot.CHEST

    /** Using the main hand's item, which a held-slot change on the server would end, as a spear's charge. */
    private fun holdsUse(player: LocalPlayer): Boolean = player.isUsingItem && player.usedItemHand == InteractionHand.MAIN_HAND

    /** Swaps the chest slot with hotbar [slot] in one inventory click, so the held slot never changes. */
    private fun clickSwap(
        player: LocalPlayer,
        slot: Int,
    ) {
        val gameMode = mc.gameMode ?: return
        gameMode.handleContainerInput(player.inventoryMenu.containerId, CHEST_MENU_SLOT, slot, ContainerInput.SWAP, player)
    }

    /** One use of the hotbar slot on the server only: the equippable swaps itself with the chest slot. */
    private fun equipSwap(
        player: LocalPlayer,
        slot: Int,
    ): Boolean = InventoryManager.withServerSlot(slot) { sendUse(player, InteractionHand.MAIN_HAND) }

    /** A rocket from the offhand or the hotbar, by packet only: the client's own held item is never used. */
    private fun fireRocket(
        player: LocalPlayer,
        preferOffhand: Boolean,
    ) {
        val offhand = player.offhandItem.item == Items.FIREWORK_ROCKET
        val slot = ElytraHelper.findRocketSlot(player)
        when {
            offhand && (preferOffhand || slot < 0) -> sendUse(player, InteractionHand.OFF_HAND)
            slot >= 0 -> InventoryManager.withServerSlot(slot) { sendUse(player, InteractionHand.MAIN_HAND) }
        }
    }

    /** A use packet with the next sequence id and this tick's rotation, without running the item on the client. */
    private fun sendUse(
        player: LocalPlayer,
        hand: InteractionHand,
    ): Boolean {
        val level = mc.level ?: return false
        val gameMode = mc.gameMode ?: return false
        val yaw = player.yRot
        val pitch = player.xRot
        @Suppress("CAST_NEVER_SUCCEEDS")
        (gameMode as InteractionManagerAccessor).invokeStartPrediction(level) { sequence ->
            ServerboundUseItemPacket(hand, sequence, yaw, pitch)
        }
        // Both uses succeed with a swing on the server and restart its attack strength, so the client's attack timer
        // follows.
        Interactions.followServerReset(player, InteractionResult.SUCCESS)
        return true
    }

    /** The equip sound of the chestplate or the elytra, played by the server near us. */
    private fun isSwapSound(
        player: LocalPlayer,
        packet: ClientboundSoundPacket,
    ): Boolean {
        if (player.distanceToSqr(packet.x, packet.y, packet.z) > ECHO_RANGE_SQR) return false
        val sound = packet.sound.value()
        if (sound == equipSound(player.getItemBySlot(EquipmentSlot.CHEST))) return true
        val slot = elytraSlot(player)
        return slot >= 0 && sound == equipSound(player.inventory.getItem(slot))
    }

    private fun equipSound(stack: ItemStack): SoundEvent? = stack.get(DataComponents.EQUIPPABLE)?.equipSound()?.orElse(null)?.value()

    private fun isGlider(stack: ItemStack): Boolean {
        if (stack.isEmpty || !stack.has(DataComponents.GLIDER) || stack.nextDamageWillBreak()) return false
        return stack.get(DataComponents.EQUIPPABLE)?.slot() == EquipmentSlot.CHEST
    }

    private companion object {
        /** How long after a deploy the server's echoes of it can still arrive. */
        const val ECHO_TICKS = 40

        /** The server plays the sound where it last had us, which trails a fast flight. */
        const val ECHO_RANGE_SQR = 32.0 * 32.0

        /** The inventory menu's chest armour slot. */
        const val CHEST_MENU_SLOT = InventoryMenu.ARMOR_SLOT_START + 1

        /** Elytra on, chestplate back. */
        const val CLICKS_PER_DEPLOY = 2

        /** Ten seconds: a run of put-backs closer than this is said once. */
        const val RESTORE_NOTE_TICKS = 200

        /** A second without a ready glide ends a chestplate flight. */
        const val UNREADY_TICKS = 20
    }
}
