package dev.delicate.module.modules.combat

import dev.delicate.event.events.TickEvent
import dev.delicate.event.events.TotemPopEvent
import dev.delicate.mixin.accessor.AbstractContainerScreenAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.player.Offhand
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.Items

/**
 * Moves totems only with the inventory open. Auto fills the offhand shortly after you open it, and Auto Open can open
 * and close it for you; Hover moves the totem you point at. Auto Switch selects a hotbar totem after a pop, which needs
 * no inventory. Stands aside while Offhand is on.
 */
class InventoryTotem :
    Module(
        name = "InventoryTotem",
        description = "Moves a totem to your offhand with the inventory open, opening it itself: Auto (AutoInventoryTotem) or Hover (HoverTotem)",
        category = Category.GHOST,
    ) {
    private val mode =
        enum(
            "Mode",
            MODES,
            MODE_AUTO,
            "Auto moves one by itself a moment after you open the inventory; Hover moves the one under your mouse",
        )
    private val autoOpen =
        bool(
            "Auto Open",
            "When the offhand has no totem and one is in your inventory, open the inventory, move it, and shut it again. " +
                "An inventory you opened yourself is left open",
            true,
        ).visibleWhen { mode.value == MODE_AUTO }
    private val delay =
        range(
            "Delay",
            "Milliseconds before each move, counted from the inventory opening: a random time between the two handles, so no " +
                "two moves are timed alike. Both at 0 moves at once",
            0,
            0,
            0,
            1000,
        ).alias("Offhand Delay")
    private val hotbarSlot =
        int("Hotbar Slot", "Also keep a totem in this hotbar slot, the main-hand totem, for a quick swap after a pop. 0 is off", 0, 0, 9)
    private val autoSwitch =
        bool(
            "Auto Switch",
            "When your totem pops, select the hotbar slot holding a totem (the Hotbar Slot first) so your main hand holds one, " +
                "and keep it there over other modules' weapon swaps (KillAura's Auto Weapon) until you pick another slot yourself. " +
                "Never mid-bite",
            true,
        )
    private val clickPolicy =
        enum(
            "While Moving",
            InventoryManager.ClickPolicy.labels,
            0,
            "Grim flags an inventory click while you move. Pause lets go of your keys for one tick and clicks; Wait holds the " +
                "click until you stop yourself; Off clicks anyway",
        )

    /** When the move now waiting may go out; 0 while nothing is waiting. */
    private var dueAt = 0L

    /** Whether the inventory showing is one Auto Open opened, so only that one is shut again. */
    private var opened = false

    /** Ticks left to try Auto Switch after a pop; 0 when it is done or nothing popped. */
    private var switchTries = 0

    /** The pop took the totem in the main hand, so the slot still showing it is about to empty. */
    private var awaitEmptied = false

    private class Move(
        /** Menu slot the totem is taken from. */
        val from: Int,
        /** Swap button: a hotbar index, or [OFFHAND_BUTTON]. */
        val button: Int,
    )

    override fun onEnable() {
        dueAt = 0L
        opened = false
        switchTries = 0
        awaitEmptied = false

        onEvent<TotemPopEvent> { event ->
            val player = mc.player ?: return@onEvent
            if (event.player !== player || !autoSwitch.value || offhandOn()) return@onEvent
            // The server uses a main-hand totem before an offhand one, so a totem in hand now is the one that popped.
            awaitEmptied = player.mainHandItem.`is`(Items.TOTEM_OF_UNDYING)
            switchTries = SWITCH_TRIES
            trySwitch(player)
        }
        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            tick(player)
        }
    }

    // The hand stays on the totem it holds: going back to the sword would be the swap Auto Switch was there to undo.
    override fun onDisable() = InventoryManager.releaseSlot(this, restore = false)

    private fun offhandOn() = ModuleManager.get<Offhand>()?.enabled == true

    private fun tick(player: LocalPlayer) {
        if (offhandOn() || !autoSwitch.value) InventoryManager.releaseSlot(this, restore = false)
        if (offhandOn()) {
            dueAt = 0L
            switchTries = 0
            return
        }
        trySwitch(player)
        if (mc.gui.screen() == null) {
            dueAt = 0L
            opened = false
            // Opened this tick: the move can go out in the same one.
            if (!open(player)) return
        }
        val screen = mc.gui.screen() as? InventoryScreen
        if (screen == null) opened = false
        // Nothing moves with the inventory shut, or mid-drag.
        if (screen == null || !player.inventoryMenu.carried.isEmpty) {
            dueAt = 0L
            return
        }

        val move = nextMove(player, screen)
        if (move == null) {
            dueAt = 0L
            close(screen)
            return
        }

        val now = System.currentTimeMillis()
        if (dueAt == 0L) dueAt = now + delay.pick()
        if (now < dueAt) return
        // Grim flags an inventory click while you move.
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(clickPolicy.current))) return

        val interaction = mc.gameMode ?: return
        interaction.handleContainerInput(player.inventoryMenu.containerId, move.from, move.button, ContainerInput.SWAP, player)
        dueAt = 0L
        // That was the last one: an inventory Auto Open opened shuts in the same tick.
        if (nextMove(player, screen) == null) close(screen)
    }

    /**
     * Auto Open: opens the inventory when a slot needs a totem and one is available. Never mid-eat, as closing it would
     * cut the bite short. The move's delay counts from here. Returns whether it opened.
     */
    private fun open(player: LocalPlayer): Boolean {
        if (!autoOpen.value || mode.value != MODE_AUTO || player.isUsingItem || nextMove(player, null) == null) return false
        mc.gui.setScreen(InventoryScreen(player))
        opened = true
        return mc.gui.screen() is InventoryScreen
    }

    /** Shuts an inventory Auto Open opened, once nothing is left to move, the way Escape does. */
    private fun close(screen: InventoryScreen) {
        if (!opened) return
        opened = false
        screen.onClose()
    }

    /**
     * The next totem to move and where to, or null when nothing needs one. With no [screen] Hover has no mouse to go
     * by.
     */
    private fun nextMove(
        player: LocalPlayer,
        screen: InventoryScreen?,
    ): Move? {
        val inventory = player.inventory
        val keep = hotbarSlot.value - 1

        val button =
            when {
                !player.offhandItem.`is`(Items.TOTEM_OF_UNDYING) -> OFFHAND_BUTTON
                keep >= 0 && !inventory.getItem(keep).`is`(Items.TOTEM_OF_UNDYING) -> keep
                else -> return null
            }

        val from =
            if (mode.value == MODE_HOVER) {
                hoveredTotem(player, screen ?: return null) ?: return null
            } else {
                storedTotem(player, keep) ?: return null
            }
        // Swapping a hotbar slot with itself does nothing.
        if (button == keep && from == HOTBAR_MENU_START + keep) return null
        return Move(from, button)
    }

    /** Menu slot of the totem under the mouse, if it is one of your own inventory's. */
    private fun hoveredTotem(
        player: LocalPlayer,
        screen: InventoryScreen,
    ): Int? {
        val slot = (screen as Any as AbstractContainerScreenAccessor).getHoveredSlotField() ?: return null
        if (slot.container !== player.inventory || !slot.item.`is`(Items.TOTEM_OF_UNDYING)) return null
        if (slot.index == OFFHAND_MENU_SLOT) return null
        return slot.index
    }

    /** Menu slot of a totem to take: the main inventory first, then the hotbar, never the slot kept for one. */
    private fun storedTotem(
        player: LocalPlayer,
        keep: Int,
    ): Int? {
        val inventory = player.inventory
        for (index in MAIN_START until MAIN_END) {
            if (inventory.getItem(index).`is`(Items.TOTEM_OF_UNDYING)) return index
        }
        for (index in 0..8) {
            if (index == keep) continue
            if (inventory.getItem(index).`is`(Items.TOTEM_OF_UNDYING)) return HOTBAR_MENU_START + index
        }
        return null
    }

    /**
     * Auto Switch: gets a totem into the main hand after a pop, retrying for [SWITCH_TRIES] ticks. A hand still showing
     * a totem is done with, unless the pop took that very one: its slot only empties a moment later.
     */
    private fun trySwitch(player: LocalPlayer) {
        if (switchTries <= 0) return
        val inventory = player.inventory
        if (inventory.getItem(inventory.selectedSlot).`is`(Items.TOTEM_OF_UNDYING)) {
            switchTries = if (awaitEmptied) switchTries - 1 else 0
            return
        }
        awaitEmptied = false
        switchTries = if (switchToTotem(player)) 0 else switchTries - 1
    }

    /**
     * Selects a hotbar totem, the kept Hotbar Slot's first, and holds it with a request so other modules don't swap
     * back. Yields to your own scroll or number key. Never mid-bite. Returns whether it switched.
     */
    private fun switchToTotem(player: LocalPlayer): Boolean {
        val inventory = player.inventory
        if (InventoryManager.usingMainHand(player)) return false
        val keep = hotbarSlot.value - 1
        val slot =
            if (keep >= 0 && inventory.getItem(keep).`is`(Items.TOTEM_OF_UNDYING)) {
                keep
            } else {
                // None yet: the refill may be about to put one in the Hotbar Slot.
                (0..8).firstOrNull { inventory.getItem(it).`is`(Items.TOTEM_OF_UNDYING) } ?: return false
            }
        InventoryManager.requestSlot(this, slot, SWITCH_PRIORITY, yieldToPlayer = true)
        return InventoryManager.select(slot)
    }

    private companion object {
        val MODES = listOf("Auto", "Hover")
        const val MODE_AUTO = 0
        const val MODE_HOVER = 1

        /** How long Auto Switch keeps trying after a pop: long enough for a refill of the Hotbar Slot to land. */
        const val SWITCH_TRIES = 10

        /** Over every weapon and tool swap and AutoHitCrystal's held key (80), just under AutoTotem's totem in danger (90). */
        const val SWITCH_PRIORITY = InventoryManager.OVERRIDE_PRIORITY - 1

        /** The swap button that means the offhand, as the offhand key sends it. */
        const val OFFHAND_BUTTON = 40

        /** The player's inventory menu: main inventory at 9–35 (the same indices as the inventory), hotbar at 36–44. */
        const val MAIN_START = 9
        const val MAIN_END = 36
        const val HOTBAR_MENU_START = 36
        const val OFFHAND_MENU_SLOT = 45
    }
}
