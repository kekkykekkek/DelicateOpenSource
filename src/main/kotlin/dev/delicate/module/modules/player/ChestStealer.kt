package dev.delicate.module.modules.player

import dev.delicate.command.CommandManager
import dev.delicate.event.events.PreTickEvent
import dev.delicate.kit.KitClick
import dev.delicate.kit.KitManager
import dev.delicate.kit.KitTransfer
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.world.ChestAura
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.NcpModel
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.ItemList
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.DispenserMenu
import net.minecraft.world.inventory.HopperMenu
import net.minecraft.world.inventory.ShulkerBoxMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import kotlin.random.Random

/** Moves stacks between an open container and your inventory, a click at a time. */
class ChestStealer :
    Module(
        name = "ChestStealer",
        description = "Empties the containers you open, fills them, or tops you back up from them",
        category = Category.PLAYER,
    ) {
    private val mode =
        enum(
            "Mode",
            listOf(MODE_STEAL, MODE_DUMP, MODE_REFILL, MODE_REKIT),
            0,
            "Steal takes from the container, Dump fills it from your inventory. Refill only tops up the stacks you already " +
                "carry. Rekit puts your kit back in its slots: save one with the kit command",
        )
    private val shulkers = bool("Shulkers", "Also work on shulker boxes", true)
    private val others = bool("Hoppers & Droppers", "Also work on hoppers, dispensers and droppers", false)
    private val filter =
        enum("Filter", listOf("Off", "Only Listed", "Skip Listed"), 0, "Limit which items move")
            .visibleWhen { mode.current != MODE_REKIT }
    private val items =
        text("Items", "Item ids for the filter, separated by commas", "shulker_box,totem_of_undying,enchanted_golden_apple", 512)
            .visibleWhen { filter.value != 0 && mode.current != MODE_REKIT }
    private val dumpHotbar = bool("Dump Hotbar", "Dump also empties the hotbar", false).visibleWhen { mode.current == MODE_DUMP }
    private val openDelay =
        int(
            "Open Delay",
            "Milliseconds to wait after the container opens, for its contents to arrive. Under the AntiCheat module's " +
                "NoCheatPlus it is at least the time NoCheatPlus wants between opening a container and clicking in it",
            120,
            0,
            1000,
        )
    private val delay = int("Delay", "Milliseconds between clicks", 80, 0, 500)
    private val randomDelay = int("Random", "Up to this many extra milliseconds per click, so clicks are not evenly spaced", 30, 0, 300)
    private val autoClose = bool("Auto Close", "Close the container once nothing more can move", true)

    private val listed = ItemList(items)
    private var menuId = -1
    private var openedAt = 0L
    private var nextClickAt = 0L

    /** The kit a rekit was last told is missing, so the reminder is said once per container. */
    private var warnedMenu = -1

    override val info: String?
        get() = if (mode.current == MODE_REKIT) KitManager.current()?.name ?: "No Kit" else mode.current

    override fun onEnable() {
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val menu = player.containerMenu
            val containerSlots = containerSlots(menu) ?: return@onEvent

            val now = System.currentTimeMillis()
            if (menu.containerId != menuId) {
                menuId = menu.containerId
                openedAt = now
                nextClickAt = 0L
            }
            // Nothing has been synced yet, or not for long enough to trust.
            val wait = if (AntiCheatConfig.ncp) maxOf(openDelay.value.toLong(), NcpModel.containerClickDelay()) else openDelay.value.toLong()
            if (menu.stateId == 0 || now - openedAt < wait) return@onEvent
            if (now < nextClickAt) return@onEvent

            val click =
                when (mode.current) {
                    MODE_REFILL -> KitTransfer(null).next(player, menu, containerSlots, ::wanted)
                    MODE_REKIT -> rekit(player, menu, containerSlots)
                    else -> shiftClick(menu, containerSlots)
                }

            if (click == null) {
                val auraRunning = ModuleManager.get<ChestAura>()?.enabled == true
                if ((autoClose.value || auraRunning) && menu.carried.isEmpty) player.closeContainer()
                return@onEvent
            }
            if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.WAIT)) return@onEvent

            event.mc.gameMode?.handleContainerInput(menu.containerId, click.slot, click.button, click.input, player)
            nextClickAt = now + delay.value + if (randomDelay.value > 0) Random.nextInt(randomDelay.value + 1) else 0
        }
    }

    override fun onDisable() {
        menuId = -1
        warnedMenu = -1
    }

    /** Steal and Dump: a shift-click on the next stack that can move, once the cursor is free. */
    private fun shiftClick(
        menu: AbstractContainerMenu,
        containerSlots: Int,
    ): KitClick? {
        if (!menu.carried.isEmpty) return null
        val container = menu.slots.subList(0, containerSlots)
        val inventory = menu.slots.subList(containerSlots, menu.slots.size)
        val source =
            if (mode.current == MODE_STEAL) {
                container.firstOrNull { wanted(it.item) && fits(it.item, inventory) }
            } else {
                // The player's 36 come main inventory first, hotbar last.
                val dumpable = if (dumpHotbar.value) inventory else inventory.subList(0, MAIN_SLOTS)
                dumpable.firstOrNull { wanted(it.item) && fits(it.item, container) }
            }
        return source?.let { KitClick(it.index, 0, ContainerInput.QUICK_MOVE) }
    }

    private fun rekit(
        player: LocalPlayer,
        menu: AbstractContainerMenu,
        containerSlots: Int,
    ): KitClick? {
        val kit = KitManager.current()
        if (kit == null) {
            if (warnedMenu != menu.containerId) {
                warnedMenu = menu.containerId
                CommandManager.chat("§5[ChestStealer] §cNo kit picked. Save one with ${CommandManager.PREFIX}kit save <name>")
            }
            return null
        }
        return KitTransfer(kit).next(player, menu, containerSlots)
    }

    /** How many of the menu's slots belong to the container, or null for a menu this module leaves alone. */
    private fun containerSlots(menu: AbstractContainerMenu): Int? {
        val supported =
            when (menu) {
                is ChestMenu -> true
                is ShulkerBoxMenu -> shulkers.value
                is HopperMenu, is DispenserMenu -> others.value
                else -> false
            }
        if (!supported) return null
        // Every one of these lays the container out first and the 36 player slots after it.
        return (menu.slots.size - PLAYER_SLOTS).takeIf { it > 0 }
    }

    private fun wanted(stack: ItemStack): Boolean {
        if (stack.isEmpty) return false
        return when (filter.value) {
            1 -> stack in listed
            2 -> stack !in listed
            else -> true
        }
    }

    /** Whether a shift-click could put at least part of [stack] into [targets]. */
    private fun fits(
        stack: ItemStack,
        targets: List<Slot>,
    ): Boolean = targets.any { slot ->
        if (!slot.mayPlace(stack)) return@any false
        val there = slot.item
        there.isEmpty || (ItemStack.isSameItemSameComponents(there, stack) && there.count < slot.getMaxStackSize(there))
    }

    private companion object {
        const val PLAYER_SLOTS = 36
        const val MAIN_SLOTS = 27
        const val MODE_STEAL = "Steal"
        const val MODE_DUMP = "Dump"
        const val MODE_REFILL = "Refill"
        const val MODE_REKIT = "Rekit"
    }
}
