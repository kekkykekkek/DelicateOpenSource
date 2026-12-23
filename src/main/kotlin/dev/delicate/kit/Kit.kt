package dev.delicate.kit

import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.ItemStack

/** What one slot of a kit holds: the item, and for a potion or a tipped arrow which potion it is. */
data class KitItem(
    val id: String,
    val potion: String? = null,
) {
    fun matches(stack: ItemStack): Boolean = of(stack) == this

    companion object {
        fun of(stack: ItemStack): KitItem? {
            if (stack.isEmpty) return null
            val potion =
                stack
                    .get(DataComponents.POTION_CONTENTS)
                    ?.potion()
                    ?.flatMap { it.unwrapKey() }
                    ?.map { it.identifier().toString() }
                    ?.orElse(null)
            return KitItem(BuiltInRegistries.ITEM.getKey(stack.item).toString(), potion)
        }
    }
}

/** A saved inventory layout: which item belongs in which slot, by `Inventory` slot number. */
class Kit(
    val name: String,
    val slots: Map<Int, KitItem>,
) {
    companion object {
        val HOTBAR = 0..8
        val MAIN = 9..35
        val ARMOR = 36..39
        const val OFFHAND = 40

        /** Every slot a kit covers. */
        val ALL = 0..OFFHAND

        /** [inventory] as it stands now, as a kit called [name]. */
        fun capture(
            name: String,
            inventory: Inventory,
        ): Kit {
            val slots = LinkedHashMap<Int, KitItem>()
            for (slot in ALL) KitItem.of(inventory.getItem(slot))?.let { slots[slot] = it }
            return Kit(name, slots)
        }
    }
}
