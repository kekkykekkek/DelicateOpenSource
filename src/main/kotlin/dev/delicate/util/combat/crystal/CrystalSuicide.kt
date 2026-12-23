package dev.delicate.util.combat.crystal

import dev.delicate.util.player.InventoryManager
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents
import net.minecraft.world.item.enchantment.EnchantmentHelper

/** Force Suicide's No Armor: each piece of armour goes on the ground, so the crystals meant for you get through. */
object CrystalSuicide {
    /** Inventory menu slots of the armour, head to feet. */
    private val ARMOR = listOf(EquipmentSlot.HEAD to 5, EquipmentSlot.CHEST to 6, EquipmentSlot.LEGS to 7, EquipmentSlot.FEET to 8)

    /** Throws one piece of armour a call, skipping any Curse of Binding keeps on. */
    fun dropArmor(player: LocalPlayer) {
        if (player.containerMenu !== player.inventoryMenu) return
        val piece = ARMOR.firstOrNull { (slot, _) -> worn(player, slot) } ?: return
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.WAIT)) return
        val interaction = Minecraft.getInstance().gameMode ?: return
        interaction.handleContainerInput(player.inventoryMenu.containerId, piece.second, 1, ContainerInput.THROW, player)
    }

    private fun worn(
        player: LocalPlayer,
        slot: EquipmentSlot,
    ): Boolean {
        val stack = player.getItemBySlot(slot)
        return !stack.isEmpty && !EnchantmentHelper.has(stack, EnchantmentEffectComponents.PREVENT_ARMOR_CHANGE)
    }
}
