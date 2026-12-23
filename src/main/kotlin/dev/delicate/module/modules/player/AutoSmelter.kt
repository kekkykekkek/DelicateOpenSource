package dev.delicate.module.modules.player

import dev.delicate.command.CommandManager
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.Timer
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.inventory.AbstractFurnaceMenu
import net.minecraft.world.inventory.ContainerInput

/** Keeps an open furnace, smoker or blast furnace fed and emptied. */
class AutoSmelter :
    Module(
        name = "AutoSmelter",
        description = "Feeds an open furnace, smoker or blast furnace with listed fuel and items, and takes out what is done",
        category = Category.PLAYER,
    ) {
    private val fuel =
        items("Fuel Items", "What it burns", setOf("minecraft:coal", "minecraft:charcoal", "minecraft:coal_block"))
    private val smeltable =
        items(
            "Smeltable Items",
            "What it smelts",
            setOf("minecraft:raw_iron", "minecraft:raw_gold", "minecraft:raw_copper", "minecraft:ancient_debris"),
        )
    private val delay = int("Delay", "Milliseconds between clicks", 100, 0, 1000)
    private val disableWhenOut = bool("Disable When Out", "Switch off once nothing is left to smelt", false)
    private val autoClose = bool("Auto Close", "Close the furnace once nothing is left to smelt", false)

    private val timer = Timer()

    override fun onEnable() {
        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val menu = player.containerMenu as? AbstractFurnaceMenu ?: return@onEvent
            if (!timer.passed(delay.value.toLong())) return@onEvent
            if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.WAIT)) return@onEvent
            step(player, menu)
        }
    }

    /** One click: take the result, then top up fuel, then the input; the furnace's own shift-click routing places each. */
    private fun step(
        player: LocalPlayer,
        menu: AbstractFurnaceMenu,
    ) {
        if (menu.getSlot(RESULT).hasItem()) return click(player, menu, RESULT)

        val fuelSlot = menu.getSlot(FUEL)
        if (!fuelSlot.hasItem() || fuelSlot.item.count < fuelSlot.item.maxStackSize) {
            val source = playerSlot(menu) { fuel.has(it.item) && (!fuelSlot.hasItem() || it.item == fuelSlot.item.item) }
            if (source >= 0 && !menu.getSlot(source).let { smeltable.has(it.item.item) }) return click(player, menu, source)
        }

        val inputSlot = menu.getSlot(INPUT)
        if (!inputSlot.hasItem() || inputSlot.item.count < inputSlot.item.maxStackSize) {
            val source = playerSlot(menu) { smeltable.has(it.item) && (!inputSlot.hasItem() || it.item == inputSlot.item.item) }
            if (source >= 0) return click(player, menu, source)
        }

        if (inputSlot.hasItem() || playerSlot(menu) { smeltable.has(it.item) } >= 0) return
        // Done: nothing in the input, none left to give it.
        if (disableWhenOut.value) {
            CommandManager.chat("§dAutoSmelter §7nothing left to smelt")
            disable()
        }
        if (autoClose.value) player.closeContainer()
    }

    private fun playerSlot(
        menu: AbstractFurnaceMenu,
        accept: (net.minecraft.world.item.ItemStack) -> Boolean,
    ): Int = (PLAYER_START until menu.slots.size).firstOrNull { menu.getSlot(it).hasItem() && accept(menu.getSlot(it).item) } ?: -1

    private fun click(
        player: LocalPlayer,
        menu: AbstractFurnaceMenu,
        slot: Int,
    ) {
        mc.gameMode?.handleContainerInput(menu.containerId, slot, 0, ContainerInput.QUICK_MOVE, player)
        timer.reset()
    }

    private companion object {
        const val INPUT = 0
        const val FUEL = 1
        const val RESULT = 2
        const val PLAYER_START = 3
    }
}
