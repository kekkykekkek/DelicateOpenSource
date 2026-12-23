package dev.delicate.kit

import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** One click in the open container: the menu slot, the button, and the kind of click. */
class KitClick(
    val slot: Int,
    val button: Int,
    val input: ContainerInput,
)

/**
 * Works out, one click at a time, how to bring a container's items to the slots that are short of them: the slots of
 * [kit], or your partial stacks when there is none. Stateless, so a refused click is simply planned again.
 */
class KitTransfer(
    private val kit: Kit?,
) {
    /**
     * The next click, or null when nothing more can move. [containerSlots] is how many of [menu]'s first slots are the
     * container's; [allowed] limits what may be taken.
     */
    fun next(
        player: LocalPlayer,
        menu: AbstractContainerMenu,
        containerSlots: Int,
        allowed: (ItemStack) -> Boolean = { true },
    ): KitClick? {
        val inventory = player.inventory
        val container = menu.slots.subList(0, containerSlots)
        val carried = menu.carried
        if (!carried.isEmpty) return settle(inventory, menu, container, carried)

        for (slot in ORDER) {
            val have = inventory.getItem(slot)
            val want = want(slot, have) ?: continue
            if (slot == Kit.OFFHAND) {
                // The offhand is not in the menu, only a swap reaches it: one that leaves it with more than it had.
                val source = container.firstOrNull { allowed(it.item) && want(it.item) && it.item.count > have.count } ?: continue
                return KitClick(source.index, Kit.OFFHAND, ContainerInput.SWAP)
            }
            if (menuSlot(menu, inventory, slot) == null) continue
            val source = container.firstOrNull { allowed(it.item) && want(it.item) } ?: continue
            if (have.isEmpty && slot in Kit.HOTBAR) return KitClick(source.index, slot, ContainerInput.SWAP)
            return KitClick(source.index, 0, ContainerInput.PICKUP)
        }

        // Armour cannot be put on from here: it is taken into a spare slot, to be equipped once the container is shut.
        if (spare(inventory, menu) == null) return null
        for (item in missingArmor(inventory)) {
            val source = container.firstOrNull { allowed(it.item) && item.matches(it.item) } ?: continue
            return KitClick(source.index, 0, ContainerInput.PICKUP)
        }
        return null
    }

    /** What each slot short of its items would take, armour included: a shulker box is worth unpacking for as many as it can serve. */
    fun needs(inventory: Inventory): List<(ItemStack) -> Boolean> {
        val needs = ArrayList<(ItemStack) -> Boolean>()
        for (slot in ORDER) want(slot, inventory.getItem(slot))?.let { needs.add(it) }
        for (item in missingArmor(inventory)) needs.add { item.matches(it) }
        return needs
    }

    /** The cursor holds a stack: it goes on a slot that wants it, and what is left over goes back where it came from. */
    private fun settle(
        inventory: Inventory,
        menu: AbstractContainerMenu,
        container: List<Slot>,
        carried: ItemStack,
    ): KitClick? {
        for (slot in ORDER) {
            if (slot == Kit.OFFHAND) continue
            val want = want(slot, inventory.getItem(slot)) ?: continue
            if (!want(carried)) continue
            val target = menuSlot(menu, inventory, slot) ?: continue
            return KitClick(target.index, 0, ContainerInput.PICKUP)
        }
        if (missingArmor(inventory).any { it.matches(carried) }) {
            spare(inventory, menu)?.let { return KitClick(it.index, 0, ContainerInput.PICKUP) }
        }
        val back =
            container.firstOrNull { it.item.isEmpty && it.mayPlace(carried) }
                ?: container.firstOrNull { ItemStack.isSameItemSameComponents(it.item, carried) && it.item.count < it.getMaxStackSize(carried) }
                ?: spare(inventory, menu)
        return back?.let { KitClick(it.index, 0, ContainerInput.PICKUP) }
    }

    /** What [slot], holding [have], would still take, or null when it wants nothing more. */
    private fun want(
        slot: Int,
        have: ItemStack,
    ): ((ItemStack) -> Boolean)? {
        if (kit == null) {
            if (have.isEmpty || have.count >= have.maxStackSize) return null
            return { ItemStack.isSameItemSameComponents(it, have) }
        }
        val item = kit.slots[slot] ?: return null
        if (have.isEmpty) return { item.matches(it) }
        // Something else sits there: it is left alone rather than thrown out.
        if (!item.matches(have) || have.count >= have.maxStackSize) return null
        return { ItemStack.isSameItemSameComponents(it, have) }
    }

    /** The kit's armour that is neither worn nor carried. */
    private fun missingArmor(inventory: Inventory): List<KitItem> {
        val kit = kit ?: return emptyList()
        return Kit.ARMOR.mapNotNull { kit.slots[it] }.filter { item -> Kit.ALL.none { item.matches(inventory.getItem(it)) } }
    }

    /** An empty slot of your own the kit has no plans for, the main inventory before the hotbar; failing that any empty one. */
    private fun spare(
        inventory: Inventory,
        menu: AbstractContainerMenu,
    ): Slot? {
        val empty = (Kit.MAIN + Kit.HOTBAR).filter { inventory.getItem(it).isEmpty }
        val slot = empty.firstOrNull { kit?.slots?.containsKey(it) != true } ?: empty.firstOrNull() ?: return null
        return menuSlot(menu, inventory, slot)
    }

    private fun menuSlot(
        menu: AbstractContainerMenu,
        inventory: Inventory,
        slot: Int,
    ): Slot? = menu.slots.firstOrNull { it.container === inventory && it.containerSlot == slot }

    private companion object {
        /** The hotbar first, then the offhand, then the rest: what a fight needs is back in hand soonest. */
        val ORDER = Kit.HOTBAR + Kit.OFFHAND + Kit.MAIN
    }
}
