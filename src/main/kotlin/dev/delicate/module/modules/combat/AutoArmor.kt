package dev.delicate.module.modules.combat

import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.input.Keys
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments

/** Wears the best armour you are carrying. */
class AutoArmor :
    Module(
        name = "AutoArmor",
        description = "Wears your best armour, scored by protection and what you are fighting",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    private val delay = int("Delay", "Ticks between equips", 3, 0, 40)
    private val priority =
        enum(
            "Priority",
            listOf("Protection", "Blast", "Projectile"),
            0,
            "Which protection enchantment counts most: generic Protection, Blast Protection for crystal fights, or Projectile for bows",
        )
    private val blastLegs = bool("Blast Legs", "Always wear Blast Protection leggings when you have them", true)
    private val keepElytra = bool("Keep Elytra", "Don't replace a worn elytra", true).alias("KeepElytra")
    private val ignoreBinding = bool("Ignore Binding", "Never put on armour with Curse of Binding", true)
    private val minDurability =
        int("Min Durability", "Swap out a piece below this much durability left, in percent, if you have another", 5, 0, 50)
    private val hotbarEquip =
        bool("Hotbar Equip", "Put on armour from the hotbar by using it, which works while you move", true)
    private val pauseWhileUsing = bool("Pause Using", "Don't equip while eating/drawing/blocking", true).alias("PauseUsing")
    private val avoidThorns = bool("Avoid Thorns", "Never put on armour with Thorns, which wears it down faster", false)
    private val antiBreak =
        bool(
            "Anti Break",
            "Take off a piece below Min Durability even with nothing to replace it, so it is not lost",
            false,
        )
    private val combatRange =
        float(
            "Combat Range",
            "Hold inventory swaps while an enemy player is this close, as each one stops you for a tick. Hotbar equips still go. 0 never",
            0f,
            0f,
            16f,
        )

    private val inventoryPolicy =
        enum(
            "Moving",
            InventoryManager.ClickPolicy.labels,
            0,
            "Grim cancels inventory clicks while you sprint or hold a movement key. Pause lets go " +
                "of movement for one tick to equip; Wait equips only once you stop; Off clicks anyway",
        )

    private var tickCounter = 0

    /** ElytraTarget swaps the elytra and the chestplate itself, mid-air: a swap of ours could drop it out of the glide. */
    private fun elytraTargetFlying(): Boolean = ModuleManager.get<ElytraTarget>()?.flying == true

    override fun onEnable() {
        tickCounter = 0

        // Hotbar equips are item uses, so they go at the start of the tick with vanilla's own.
        onEvent<PreTickEvent> {
            if (!hotbarEquip.value) return@onEvent
            val player = mc.player ?: return@onEvent
            // The delay counts on the tick event below; here it is only read.
            if (mc.gui.screen() != null || tickCounter < delay.value) return@onEvent
            if (pauseWhileUsing.value && player.isUsingItem) return@onEvent
            if (elytraTargetFlying()) return@onEvent
            val (slot, _) = bestUpgrade(hotbarOnly = true) ?: return@onEvent
            val gameMode = mc.gameMode ?: return@onEvent
            if (InventoryManager.swapUnlessHeld(slot) { gameMode.useItem(player, InteractionHand.MAIN_HAND) }) tickCounter = 0
        }

        onEvent<TickEvent> {
            val player = mc.player ?: return@onEvent
            val handler = player.containerMenu

            if (mc.gui.screen() != null && mc.gui.screen() !is InventoryScreen) return@onEvent
            if (pauseWhileUsing.value && player.isUsingItem) return@onEvent
            if (elytraTargetFlying() || !ready()) return@onEvent

            if (enemyNear(player)) return@onEvent

            // With hotbar equips on, the hotbar is theirs; clicks cover the rest of the inventory.
            val upgrade = bestUpgrade(hotbarOnly = false, skipHotbar = hotbarEquip.value)
            if (upgrade == null) {
                if (antiBreak.value) takeOffWorn(player)
                return@onEvent
            }
            val (slot, armorSlot) = upgrade
            if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(inventoryPolicy.current))) return@onEvent

            val handlerSlot = if (slot < 9) slot + 36 else slot
            val im = mc.gameMode ?: return@onEvent
            val syncId = handler.containerId
            im.handleContainerInput(syncId, handlerSlot, 0, ContainerInput.PICKUP, player)
            im.handleContainerInput(syncId, armorSlot, 0, ContainerInput.PICKUP, player)
            im.handleContainerInput(syncId, handlerSlot, 0, ContainerInput.PICKUP, player)
            tickCounter = 0
        }
    }

    private fun enemyNear(player: LocalPlayer): Boolean {
        val range = combatRange.value
        if (range <= 0f) return false
        val level = mc.level ?: return false
        return level.players().any { it !== player && !FriendManager.isFriend(it.uuid) && it.isAlive && it.distanceTo(player) <= range }
    }

    /** Anti Break: a worn piece below Min Durability goes back into the inventory. */
    private fun takeOffWorn(player: LocalPlayer) {
        if ((0 until MAIN_INVENTORY).none { player.inventory.getItem(it).isEmpty }) return
        for ((equip, menuSlot) in MENU_SLOT) {
            val worn = player.getItemBySlot(equip)
            if (!wornOut(worn) || hasBinding(worn)) continue
            if (keepElytra.value && worn.`is`(Items.ELYTRA)) continue
            if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(inventoryPolicy.current))) return
            mc.gameMode?.handleContainerInput(player.inventoryMenu.containerId, menuSlot, 0, ContainerInput.QUICK_MOVE, player)
            tickCounter = 0
            return
        }
    }

    private fun wornOut(stack: ItemStack): Boolean = stack.isDamageableItem && stack.maxDamage > 0 && (stack.maxDamage - stack.damageValue) * 100 / stack.maxDamage < minDurability.value

    private fun ready(): Boolean {
        if (tickCounter < delay.value) {
            tickCounter++
            return false
        }
        return true
    }

    /** The inventory slot holding the biggest upgrade over what is worn, and the armour menu slot it goes into. */
    private fun bestUpgrade(
        hotbarOnly: Boolean,
        skipHotbar: Boolean = false,
    ): Pair<Int, Int>? {
        val player = mc.player ?: return null
        var best: Pair<Int, Int>? = null
        var bestGain = 0.0
        val range = if (hotbarOnly) 0..8 else 0 until 36
        for (slot in range) {
            if (skipHotbar && slot < 9) continue
            val stack = player.inventory.getItem(slot)
            if (stack.isEmpty) continue
            val equip = stack.get(DataComponents.EQUIPPABLE)?.slot() ?: continue
            val menuSlot = MENU_SLOT[equip] ?: continue
            if (ignoreBinding.value && hasBinding(stack)) continue
            if (avoidThorns.value && level(stack, Enchantments.THORNS) > 0) continue
            if (antiBreak.value && wornOut(stack)) continue

            val worn = player.getItemBySlot(equip)
            if (keepElytra.value && worn.`is`(Items.ELYTRA)) continue
            // Binding keeps a worn piece on anyway; clicking it would do nothing.
            if (hasBinding(worn)) continue

            val gain = score(stack, equip) - score(worn, equip)
            if (gain > bestGain) {
                bestGain = gain
                best = slot to menuSlot
            }
        }
        return best
    }

    private fun score(
        stack: ItemStack,
        slot: EquipmentSlot,
    ): Double {
        if (stack.isEmpty) return 0.0
        val modifiers = stack.get(DataComponents.ATTRIBUTE_MODIFIERS)
        val armor = modifiers?.compute(Attributes.ARMOR, 0.0, slot) ?: 0.0
        val toughness = modifiers?.compute(Attributes.ARMOR_TOUGHNESS, 0.0, slot) ?: 0.0

        val protection = level(stack, Enchantments.PROTECTION)
        val blast = level(stack, Enchantments.BLAST_PROTECTION)
        val projectile = level(stack, Enchantments.PROJECTILE_PROTECTION)
        val favoured =
            when (priority.value) {
                1 -> blast * 2.0 + protection
                2 -> projectile * 2.0 + protection
                else -> protection * 2.0 + (blast + projectile) * 0.5
            }
        var score = armor * 10 + toughness * 4 + favoured * 3

        if (blastLegs.value && slot == EquipmentSlot.LEGS && blast > 0) score += 1000

        // A piece about to break is barely worth wearing when there is another.
        if (stack.isDamageableItem && stack.maxDamage > 0) {
            val left = (stack.maxDamage - stack.damageValue) * 100 / stack.maxDamage
            if (left < minDurability.value) score *= 0.1
            score += left * 0.01
        }
        return score
    }

    private fun level(
        stack: ItemStack,
        key: ResourceKey<Enchantment>,
    ): Int {
        val level = mc.level ?: return 0
        return level
            .registryAccess()
            .lookupOrThrow(Registries.ENCHANTMENT)
            .get(key)
            .map { EnchantmentHelper.getItemEnchantmentLevel(it, stack) }
            .orElse(0)
    }

    private fun hasBinding(stack: ItemStack): Boolean = !stack.isEmpty && level(stack, Enchantments.BINDING_CURSE) > 0

    private companion object {
        const val MAIN_INVENTORY = 36

        val MENU_SLOT =
            mapOf(
                EquipmentSlot.HEAD to 5,
                EquipmentSlot.CHEST to 6,
                EquipmentSlot.LEGS to 7,
                EquipmentSlot.FEET to 8,
            )
    }
}
