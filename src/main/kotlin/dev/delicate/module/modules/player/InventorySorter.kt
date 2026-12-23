package dev.delicate.module.modules.player

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.Binds
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.DispenserMenu
import net.minecraft.world.inventory.HopperMenu
import net.minecraft.world.inventory.ShulkerBoxMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** Sorts an inventory or a storage container when you press the sort key over it. */
class InventorySorter :
    Module(
        name = "InventorySorter",
        description = "Middle-click, or your Sort Key, in an inventory or chest to sort it",
        category = Category.PLAYER,
    ) {
    private val sortKey =
        keybind("Sort Key", "Press over a container or your inventory to sort it; any key, mouse button or combo", Binds.mouse(Binds.mouseFromSdl(InputConstants.MOUSE_BUTTON_MIDDLE)))
    private val sortBy = enum("Sort By", listOf("Type", "Name", "Count"), 0, "Order by the item's place in the game's list, its name, or stack size")
    private val merge = bool("Merge", "Combine partial stacks of the same item first", true)
    private val hotbar = bool("Hotbar", "Include the hotbar when sorting your inventory", false)
    private val delay = int("Delay", "Ticks between steps", 1, 0, 10)
    private val inventoryPolicy =
        enum(
            "Click Policy",
            InventoryManager.ClickPolicy.labels,
            1,
            "Grim cancels inventory clicks while you move. Wait sorts once you stop; Pause lets go of movement for a tick; Off clicks anyway",
        )

    /** Menu slot numbers being sorted, in the order they should fill. */
    private var region: IntArray = IntArray(0)
    private var containerId = -1
    private var cooldown = 0

    override fun onEnable() {
        stop()
        onEvent<PreTickEvent> { event ->
            if (region.isEmpty()) return@onEvent
            val player = event.mc.player ?: return@onEvent stop()
            val menu = player.containerMenu
            if (menu.containerId != containerId || event.mc.gui.screen() !is AbstractContainerScreen<*>) return@onEvent stop()
            if (cooldown > 0) {
                cooldown--
                return@onEvent
            }
            if (!menu.carried.isEmpty) return@onEvent
            if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(inventoryPolicy.current))) return@onEvent
            if (!step(player, menu)) stop()
            cooldown = delay.value
        }
    }

    override fun onDisable() = stop()

    private fun stop() {
        region = IntArray(0)
        containerId = -1
        cooldown = 0
    }

    /** A key or mouse button went down over a container screen. True when it starts a sort, so the screen ignores it. */
    fun onInput(
        screen: Screen,
        hovered: Slot?,
        code: Int,
        mouse: Boolean,
        mods: Int,
    ): Boolean {
        val bind = sortKey.value
        if (!enabled || !Binds.matches(bind, code, mouse)) return false
        if (Binds.mods(bind) != 0 && Binds.mods(bind) != Binds.comboMods(mods)) return false
        // In creative the middle click stays vanilla's stack clone.
        if (mouse && code == Binds.mouseFromSdl(InputConstants.MOUSE_BUTTON_MIDDLE) && mc.player?.hasInfiniteMaterials() == true) return false
        return requestSort(screen, hovered)
    }

    private fun requestSort(
        screen: Screen,
        hovered: Slot?,
    ): Boolean {
        if (hovered == null || screen is CreativeModeInventoryScreen) return false
        val player = mc.player ?: return false
        val menu = player.containerMenu
        val slots = menu.slots

        val ownInventory = hovered.container is Inventory
        // Only plain storage: a furnace's, brewing stand's or crafting grid's slots each have a job.
        if (!ownInventory && menu !is ChestMenu && menu !is ShulkerBoxMenu && menu !is DispenserMenu && menu !is HopperMenu) return false
        val picked = ArrayList<Int>()
        for (menuSlot in slots.indices) {
            val slot = slots[menuSlot]
            if (ownInventory) {
                if (slot.container !is Inventory) continue
                // Container index: 0-8 hotbar, 9-35 the main inventory; armour and offhand are left alone.
                val index = slot.containerSlot
                if (index in MAIN_INVENTORY || (hotbar.value && index in HOTBAR)) picked.add(menuSlot)
            } else if (slot.container === hovered.container) {
                picked.add(menuSlot)
            }
        }
        if (picked.size < 2) return false

        // The hotbar comes after the main inventory in the grid, so it is sorted last.
        if (ownInventory) picked.sortBy { slots[it].containerSlot.let { index -> if (index in HOTBAR) index + HOTBAR_AFTER else index } }
        region = picked.toIntArray()
        containerId = menu.containerId
        cooldown = 0
        return true
    }

    /** Makes one merge or one swap. False once the region is merged and in order. */
    private fun step(
        player: LocalPlayer,
        menu: AbstractContainerMenu,
    ): Boolean {
        val stacks = region.map { menu.slots[it].item }
        if (merge.value && mergeOnce(player, menu, stacks)) return true

        val desired = stacks.filter { !it.isEmpty }.sortedWith(order())
        for (position in stacks.indices) {
            val want = desired.getOrNull(position) ?: return false
            val here = stacks[position]
            if (!here.isEmpty && ItemStack.isSameItemSameComponents(here, want)) continue
            val from = (position + 1 until stacks.size).firstOrNull { ItemStack.isSameItemSameComponents(stacks[it], want) } ?: continue
            click(player, menu, region[from])
            click(player, menu, region[position])
            if (!here.isEmpty) click(player, menu, region[from])
            return true
        }
        return false
    }

    /** Tops up the first partial stack from a later one of the same item. */
    private fun mergeOnce(
        player: LocalPlayer,
        menu: AbstractContainerMenu,
        stacks: List<ItemStack>,
    ): Boolean {
        for (into in stacks.indices) {
            val target = stacks[into]
            if (target.isEmpty || target.count >= target.maxStackSize) continue
            for (from in into + 1 until stacks.size) {
                val source = stacks[from]
                if (source.isEmpty || !ItemStack.isSameItemSameComponents(source, target)) continue
                click(player, menu, region[from])
                click(player, menu, region[into])
                // Whatever did not fit goes back where it came from.
                if (!menu.carried.isEmpty) click(player, menu, region[from])
                return true
            }
        }
        return false
    }

    private fun order(): Comparator<ItemStack> {
        val byType = compareBy<ItemStack> { BuiltInRegistries.ITEM.getId(it.item) }
        val primary =
            when (sortBy.value) {
                SORT_NAME -> compareBy<ItemStack> { it.hoverName.string.lowercase() }.then(byType)
                SORT_COUNT -> compareByDescending<ItemStack> { it.count }.then(byType)
                else -> byType
            }
        // Same item, different components (enchantments, names) sit together in a fixed order.
        return primary.thenBy { it.components.hashCode() }.thenByDescending { it.count }
    }

    private fun click(
        player: LocalPlayer,
        menu: AbstractContainerMenu,
        menuSlot: Int,
    ) {
        mc.gameMode?.handleContainerInput(menu.containerId, menuSlot, 0, ContainerInput.PICKUP, player)
    }

    private companion object {
        const val SORT_NAME = 1
        const val SORT_COUNT = 2

        val HOTBAR = 0..8
        val MAIN_INVENTORY = 9..35
        const val HOTBAR_AFTER = 100
    }
}
