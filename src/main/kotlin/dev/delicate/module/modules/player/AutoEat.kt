package dev.delicate.module.modules.player

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.input.Keys
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.ItemList
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.InteractionHand
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** Eats when hungry, and golden apples when hurt or burning. */
class AutoEat :
    Module(
        name = "AutoEat",
        description = "Eats when hungry, and golden apples when hurt or burning",
        category = Category.PLAYER,
        key = Keys.UNKNOWN,
    ) {
    val hunger = int("Hunger", "Eat when hunger ≤ this", 16, 1, 20)
    val gappleHP = float("Gapple HP", "Eat g-apples when health ≤ this (0 = disabled)", 10f, 0f, 20f)

    val useOffhand = bool("Use Offhand", "Eat from offhand if possible", true)
    val pauseOnUse = bool("Pause Use", "Wait while you use something else, like a bow or a shield. Off puts it down to eat", true)
    val eatRotten = bool("Eat Bad Food", "Allow harmful foods (rotten flesh, etc.)", false)
    private val finish = bool("Finish", "Always finish the bite you started, even once you are no longer hungry", true)
    private val fireGapple = bool("Fire Gapple", "Eat a golden apple while burning without Fire Resistance", false)
    private val absorptionCheck =
        bool("Absorption Check", "Skip golden apples while you still have their absorption hearts", true)
    private val pauseCombat = bool("Pause In Combat", "Hold off on ordinary food while you are in a fight", false)
    private val prefer =
        enum("Prefer", listOf("Saturation", "Hunger"), 0, "Pick the food that fills saturation most, or the one that fills hunger most")
    private val searchInventory =
        bool("Search Inventory", "Bring food down to the hotbar from the rest of your inventory when the hotbar has none", true)
    private val moving =
        enum(
            "Moving",
            InventoryManager.ClickPolicy.labels,
            0,
            "Grim cancels inventory clicks while you move. Pause lets go of movement for a tick, Wait clicks once you stop, Off clicks anyway",
        ).visibleWhen { searchInventory.value }
    private val blacklist = text("Blacklist", "Foods never to eat, as item ids separated by commas", "", 512)

    private val listed = ItemList(blacklist)

    /** The hand of the bite this module started, while it runs. */
    private var biting: InteractionHand? = null

    /** Whether this module holds the use key down, so it knows to hand it back. */
    private var holdingKey = false

    /** Ticks to wait before trying another bite, after one the game didn't start. */
    private var retry = 0

    /** Whether this module has a slot request in that it hasn't let go of itself. */
    private var requested = false

    /** Ticks to leave the hotbar alone, after you moved off the slot this module put you on. */
    private var yieldTicks = 0

    private val badFoods =
        setOf(
            Items.ROTTEN_FLESH,
            Items.POISONOUS_POTATO,
            Items.PUFFERFISH,
            Items.SPIDER_EYE,
            Items.CHICKEN,
            Items.CHORUS_FRUIT,
        )

    override fun onEnable() {
        biting = null
        holdingKey = false
        retry = 0
        requested = false
        yieldTicks = 0

        // The start of the tick: before the game reads the use key, and after the hotbar has moved for this tick.
        onEvent<PreTickEvent> { event -> tick(event.mc) }
    }

    override fun onDisable() {
        stopEating(Minecraft.getInstance())
    }

    override fun onReset(reason: ResetReason) {
        // Hands the use key back too, so a reset mid-bite doesn't leave it held down.
        stopEating(Minecraft.getInstance())
        retry = 0
        yieldTicks = 0
    }

    private fun tick(mc: Minecraft) {
        val player = mc.player ?: return
        if (retry > 0) retry--
        if (yieldTicks > 0) yieldTicks--

        // Our request is gone without us letting go: you moved the hand off our slot, so leave the hotbar to you for a while.
        if (requested && !InventoryManager.hasRequest(this)) {
            requested = false
            yieldTicks = YIELD_TICKS
        }

        // Our bite is running: keep the key down so the game doesn't stop it.
        val hand = biting
        if (hand != null && player.isUsingItem && player.usedItemHand == hand) {
            if (finish.value || wantsToEat(player)) {
                holdKey(mc)
                return
            }
        }

        // The bite is over, or was cut short: hand the key back before the game could click with it.
        if (hand != null) stopEating(mc)

        // Not about to bite this tick: let go of the slot asked for on an earlier tick, or the hotbar stays locked to it.
        if (!wantsToEat(player)) return release()

        // You're using something yourself: wait, or with Pause Use off, put it down and eat next tick.
        if (player.isUsingItem) {
            release()
            if (!pauseOnUse.value) mc.gameMode?.releaseUsingItem(player)
            return
        }
        if (mc.screen != null || retry > 0) return release()

        // While you have the hotbar, only the offhand is used, and nothing is brought down to the hotbar.
        val target =
            pickBestFood(player, hotbar = yieldTicks == 0) ?: run {
                release()
                if (yieldTicks == 0) fetchFood(mc, player)
                return
            }
        if (target.offhand) {
            release()
            startBite(mc, player, InteractionHand.OFF_HAND)
            return
        }

        // The slot moves at the start of a tick, so a bite from a slot not yet held starts on the next one. Yields to
        // your own scroll or number key.
        InventoryManager.requestSlot(this, target.slot, SLOT_PRIORITY, yieldToPlayer = true)
        requested = true
        if (player.inventory.selectedSlot == target.slot) startBite(mc, player, InteractionHand.MAIN_HAND)
    }

    private fun wantsToEat(player: LocalPlayer): Boolean = needsGapple(player) || needsFood(player)

    private fun needsGapple(player: LocalPlayer): Boolean {
        if (absorptionCheck.value && player.absorptionAmount > 0f) return false

        val burning = fireGapple.value && player.isOnFire && !player.hasEffect(MobEffects.FIRE_RESISTANCE)
        return burning || (gappleHP.value > 0f && player.health <= gappleHP.value)
    }

    private fun needsFood(player: LocalPlayer): Boolean = player.foodData.foodLevel <= hunger.value && !(pauseCombat.value && CombatManager.inCombat())

    /** Starts eating from [hand] with the game's use-item action, which uses the item and never the block you look at. */
    private fun startBite(
        mc: Minecraft,
        player: LocalPlayer,
        hand: InteractionHand,
    ) {
        val gameMode = mc.gameMode ?: return
        gameMode.useItem(player, hand)

        if (player.isUsingItem && player.usedItemHand == hand) {
            biting = hand
            holdKey(mc)
        } else {
            release()
            retry = RETRY_TICKS
        }
    }

    private fun holdKey(mc: Minecraft) {
        mc.options.keyUse.isDown = true
        holdingKey = true
    }

    private fun release() {
        InventoryManager.releaseSlot(this)
        requested = false
    }

    private fun stopEating(mc: Minecraft) {
        biting = null
        release()
        if (!holdingKey) return

        // Back to how you hold the key yourself, so a click you're making carries on and nothing else does.
        mc.options.keyUse.isDown = physicallyHeld(mc)
        holdingKey = false
    }

    /** Whether you're holding the use key or button down yourself. */
    private fun physicallyHeld(mc: Minecraft): Boolean {
        if (mc.screen != null) return false

        val key = KeyBindingHelper.getBoundKeyOf(mc.options.keyUse)
        return when (key.type) {
            InputConstants.Type.MOUSE ->
                when (key.value) {
                    InputConstants.MOUSE_BUTTON_LEFT -> mc.mouseHandler.isLeftPressed

                    InputConstants.MOUSE_BUTTON_RIGHT -> mc.mouseHandler.isRightPressed

                    InputConstants.MOUSE_BUTTON_MIDDLE -> mc.mouseHandler.isMiddlePressed

                    // SDL offers no poll for the side buttons; a bite bound to one stops on release only.
                    else -> false
                }

            InputConstants.Type.KEYSYM -> Keys.isDown(key.value)

            // GLFW reads keys by key code only; a scancode bind has no code to read.
            InputConstants.Type.SCANCODE -> false
        }
    }

    /** With no food in the hotbar or offhand, swaps a stack down from the rest of the inventory. */
    private fun fetchFood(
        mc: Minecraft,
        player: LocalPlayer,
    ) {
        if (!searchInventory.value) return

        val gameMode = mc.gameMode ?: return
        val inventory = player.inventory
        val gapple = needsGapple(player)

        var source = -1
        var best = Float.NEGATIVE_INFINITY
        for (i in MAIN_START..MAIN_END) {
            val score = scoreFood(player, inventory.getItem(i), gapple) ?: continue
            if (score > best) {
                best = score
                source = i
            }
        }
        if (source == -1) return

        val destination = spareHotbarSlot(player)
        if (destination == -1) return

        // Pause movement a tick before clicking (Grim `MultiActionsC`), as the policy says.
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(moving.current))) return

        // Inventory slots 9-35 are the same numbers in the player's own menu.
        val menu = player.inventoryMenu
        gameMode.handleInventoryMouseClick(menu.containerId, source, destination, ClickType.SWAP, player)
    }

    /** An empty hotbar slot, else one holding nothing you'd fight or build with. -1 for none. */
    private fun spareHotbarSlot(player: LocalPlayer): Int {
        val inventory = player.inventory
        for (i in 0..8) {
            if (inventory.getItem(i).isEmpty) return i
        }

        for (i in 8 downTo 0) {
            if (i == inventory.selectedSlot) continue

            val stack = inventory.getItem(i)
            if (stack.has(DataComponents.TOOL) || stack.has(DataComponents.WEAPON) || stack.has(DataComponents.FOOD)) continue
            if (stack.`is`(Items.TOTEM_OF_UNDYING) || stack.`is`(Items.END_CRYSTAL) || stack.`is`(Items.OBSIDIAN)) continue
            return i
        }
        return -1
    }

    private data class FoodTarget(
        val slot: Int,
        val offhand: Boolean,
    )

    private fun pickBestFood(
        player: LocalPlayer,
        hotbar: Boolean = true,
    ): FoodTarget? {
        val gapple = needsGapple(player)
        var best: FoodTarget? = null
        var bestScore = Float.NEGATIVE_INFINITY

        if (useOffhand.value) {
            scoreFood(player, player.offhandItem, gapple)?.let {
                best = FoodTarget(-1, true)
                bestScore = it
            }
        }
        if (!hotbar) return best

        for (i in 0..8) {
            val score = scoreFood(player, player.inventory.getItem(i), gapple) ?: continue
            if (score > bestScore) {
                best = FoodTarget(i, false)
                bestScore = score
            }
        }
        return best
    }

    /** How good [stack] is to eat now, or null when it isn't food, isn't wanted, or the game wouldn't let you eat it. */
    private fun scoreFood(
        player: LocalPlayer,
        stack: ItemStack,
        needsGapple: Boolean,
    ): Float? {
        if (stack.isEmpty) return null
        val food = stack.get(DataComponents.FOOD) ?: return null

        if (!eatRotten.value && stack.item in badFoods) return null
        if (stack in listed) return null

        // On cooldown the game won't start the bite, and trying again would pull the hotbar back to it over and over.
        if (player.cooldowns.isOnCooldown(stack)) return null

        val isGapple = stack.item == Items.GOLDEN_APPLE || stack.item == Items.ENCHANTED_GOLDEN_APPLE
        if (isGapple && !needsGapple) return null
        if (!isGapple && !needsFood(player)) return null

        // Full up: only food you can always eat goes down.
        if (!player.canEat(food.canAlwaysEat())) return null

        val base = if (prefer.value == 0) food.saturation * 2f + food.nutrition * 0.5f else food.nutrition + food.saturation * 0.5f
        return if (isGapple) base + 1000f else base
    }

    private companion object {
        const val SLOT_PRIORITY = 30

        /** Ticks before trying again after the game didn't start a bite. */
        const val RETRY_TICKS = 10

        /** Ticks the hotbar is left to you after you move off the food: two seconds. */
        const val YIELD_TICKS = 40

        /** The main inventory, below the hotbar. */
        const val MAIN_START = 9
        const val MAIN_END = 35
    }
}
