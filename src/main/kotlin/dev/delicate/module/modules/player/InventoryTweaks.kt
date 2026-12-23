package dev.delicate.module.modules.player

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.event.events.TickEvent
import dev.delicate.mixin.accessor.AbstractContainerScreenAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.Timer
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.input.Keys
import dev.delicate.util.player.ButtonLayout
import dev.delicate.util.player.ButtonRules
import dev.delicate.util.player.ButtonSlot
import dev.delicate.util.player.ContainerAction
import dev.delicate.util.player.ContainerButtons
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.SlotArea
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.Screens
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.chat.Component
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import java.util.WeakHashMap

/** Inventory conveniences: shift-drag moving, items you cannot drop, items dropped for you, and buttons that empty or fill containers. */
class InventoryTweaks :
    Module(
        name = "InventoryTweaks",
        description = "Shift-drag to move items, protect items from dropping, auto-drop junk, and Steal, Dump and Drop buttons on chests",
        category = Category.PLAYER,
    ) {
    private val shiftDrag =
        bool("Shift Drag", "Hold shift and the mouse button and sweep over slots to move each one across", true)

    private val antiDrop = bool("Anti Drop", "Never drop the listed items, by key or by throwing them out of a screen", false)
    private val antiDropItems =
        items("Protected Items", "Items Anti Drop keeps. The Drop and Drop Inv buttons never throw them, even with Anti Drop off")
            .visibleWhen { antiDrop.value || buttons.value }

    private val autoDrop = bool("Auto Drop", "Throw the listed items out of your inventory as soon as you pick them up", false)
    private val autoDropItems = items("Junk Items", "Items Auto Drop throws away").visibleWhen { autoDrop.value }
    private val keepHotbar = bool("Keep Hotbar", "Auto Drop leaves your hotbar alone", true).visibleWhen { autoDrop.value }

    private val buttons = bool("Steal Buttons", "Show Steal, Dump, Drop and Drop Inv buttons beside chests, shulkers and other containers", true)
    private val stealWhitelist =
        bool("Steal Whitelist", "Steal takes only the items on the Steal Items list, rather than everything that fits", false)
            .visibleWhen { buttons.value }
    private val stealItems = items("Steal Items", "Items Steal takes while Steal Whitelist is on").visibleWhen { buttons.value && stealWhitelist.value }
    private val dumpWhitelist =
        bool("Dump Whitelist", "Dump moves only the items on the Dump Items list, rather than everything that fits", false)
            .visibleWhen { buttons.value }
    private val dumpItems = items("Dump Items", "Items Dump moves while Dump Whitelist is on").visibleWhen { buttons.value && dumpWhitelist.value }
    private val dropWhitelist =
        bool("Drop Whitelist", "Drop and Drop Inv throw only the items on the Drop Items list, rather than everything they can", false)
            .visibleWhen { buttons.value }
    private val dropItems =
        items("Drop Items", "Items Drop and Drop Inv throw while Drop Whitelist is on").visibleWhen { buttons.value && dropWhitelist.value }
    private val dropHotbar =
        bool("Drop Hotbar", "Drop Inv also throws out your hotbar. Your armour, offhand and Protected Items always stay", false)
            .visibleWhen { buttons.value }
    private val delay =
        int(
            "Delay",
            "Milliseconds between items the buttons and Auto Drop move or throw. 0 is instant, everything at once, though some " +
                "servers limit fast clicking",
            50,
            0,
            500,
        )

    /** The button being worked through, on [actionScreen], and the menu slots it has still to click. */
    private var action: ContainerAction? = null
    private var actionScreen: Screen? = null
    private val queue = ArrayDeque<Int>()
    private val timer = Timer()

    /** Slots already moved in the current shift-drag sweep. */
    private val swept = HashSet<Int>()

    /**
     * The screen whose left button went down with nothing on the cursor and has not come up. Tracked in mixins because
     * vanilla's pressed flag skips every click a screen takes. Shift may come down before or during the drag.
     */
    private var draggingIn: Screen? = null

    /** Each screen's buttons, placed again every frame: opening a recipe book moves the panel without a new init. */
    private val placed = WeakHashMap<Screen, List<Button>>()

    override fun onRegister() {
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ -> if (enabled) attach(screen) }
    }

    override fun onEnable() {
        stopButton()
        swept.clear()
        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            tickButton(player)
            if (autoDrop.value) tickAutoDrop(player)
        }
    }

    override fun onDisable() {
        stopButton()
        swept.clear()
        draggingIn = null
    }

    /** Whether [stack] may not be dropped: for the drop key and the throw clicks. */
    fun blocksDrop(stack: ItemStack): Boolean = enabled && antiDrop.value && !stack.isEmpty && antiDropItems.has(stack.item)

    private fun attach(screen: Screen) {
        if (screen !is AbstractContainerScreen<*> || screen is CreativeModeInventoryScreen) return

        if (buttons.value && screen !is InventoryScreen) {
            val row =
                ContainerAction.entries.map { kind ->
                    Button
                        .builder(Component.literal(kind.label)) { start(screen, kind) }
                        .tooltip(Tooltip.create(Component.literal(tooltip(kind))))
                        .bounds(0, 0, ButtonLayout.WIDTH, ButtonLayout.HEIGHT)
                        .build()
                }
            row.forEach { Screens.getWidgets(screen).add(it) }
            placed[screen] = row
            place(screen, row)
        } else {
            placed.remove(screen)
        }

        // Fabric gives a screen fresh events on every init, a resize included, so the listeners go on again each time.
        ScreenEvents.beforeExtract(screen).register { current, _, _, _, _ -> placed[current]?.let { place(current, it) } }
        ScreenEvents.afterExtract(screen).register { current, _, mouseX, mouseY, _ -> if (enabled) sweep(current, mouseX.toDouble(), mouseY.toDouble()) }
    }

    /** Puts [row] beside [screen]'s panel where the panel is now, or hides it while there is room nowhere. */
    private fun place(
        screen: Screen,
        row: List<Button>,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val panel = screen as AbstractContainerScreenAccessor
        val boxes =
            ButtonLayout.place(screen.width, screen.height, panel.getLeftPos(), panel.getTopPos(), panel.getImageWidth(), panel.getImageHeight(), row.size)
        row.forEachIndexed { i, button ->
            val box = boxes?.get(i)
            button.visible = box != null
            if (box != null) button.setPosition(box.x, box.y)
        }
    }

    /** What [kind] does with the settings as they stand, for its button's tooltip. */
    private fun tooltip(kind: ContainerAction): String = when (kind) {
        ContainerAction.STEAL ->
            if (stealWhitelist.value) "Take the items on your Steal Items list out of the container" else "Take everything that fits out of the container"

        ContainerAction.DUMP ->
            if (dumpWhitelist.value) "Put the items on your Dump Items list into the container" else "Put everything that fits into the container"

        ContainerAction.DROP ->
            (if (dropWhitelist.value) "Throw the container's items on your Drop Items list on the ground" else "Throw everything in the container on the ground") +
                ". Protected Items stay"

        ContainerAction.DROP_INV ->
            (if (dropWhitelist.value) "Throw your items on the Drop Items list on the ground" else "Throw your items on the ground") +
                ". Your ${if (dropHotbar.value) "" else "hotbar, "}armour, offhand and Protected Items stay"
    }

    private fun start(
        screen: AbstractContainerScreen<*>,
        kind: ContainerAction,
    ) {
        // Buttons left on a screen opened before the module was switched off do nothing.
        if (!enabled) return
        val player = mc.player ?: return
        val rules = rules(kind)
        queue.clear()
        queue.addAll(ContainerButtons.pick(kind, screen.menu.slots.map { view(it, player) }, rules))
        action = kind
        actionScreen = screen
        // Right away rather than on the next tick: with no Delay everything goes on the click itself.
        tickButton(player)
    }

    /** [button] went down over [slot] in [screen], a container screen that took the click; called by MixinAbstractContainerScreen. */
    fun onPressed(
        screen: Screen,
        button: Int,
        slot: Slot?,
    ) {
        if (button != InputConstants.MOUSE_BUTTON_LEFT) return
        endDrag()
        if (!enabled || !shiftDrag.value) return
        if (screen !is AbstractContainerScreen<*> || !screen.menu.carried.isEmpty) return
        draggingIn = screen
        // With shift down vanilla shift-clicks the pressed slot itself; without, it picks the stack up. Either way the
        // sweep starts from the next slot.
        slot?.let { swept.add(it.index) }
    }

    /** [button] came up, wherever the release went; called by MixinMouseHandler. */
    fun onReleased(button: Int) {
        if (button == InputConstants.MOUSE_BUTTON_LEFT) endDrag()
    }

    private fun endDrag() {
        swept.clear()
        draggingIn = null
    }

    private fun shiftHeld(): Boolean = Keys.isDown(InputConstants.KEY_LSHIFT) || Keys.isDown(InputConstants.KEY_RSHIFT)

    /** A shift-drag under way on [screen]: every slot the cursor passes over is shift-clicked once. */
    private fun sweep(
        screen: Screen,
        mouseX: Double,
        mouseY: Double,
    ) {
        if (!shiftDrag.value || draggingIn !== screen) return
        // A release can go unseen while the window is in the background, so a drag ends with the window's focus.
        if (!mc.isWindowActive) {
            endDrag()
            return
        }
        if (!shiftHeld()) return
        if (screen !is AbstractContainerScreen<*> || !screen.menu.carried.isEmpty) return
        val player = mc.player ?: return

        @Suppress("CAST_NEVER_SUCCEEDS")
        val slot = (screen as AbstractContainerScreenAccessor).invokeGetHoveredSlot(mouseX, mouseY) ?: return
        if (!slot.hasItem() || slot.index in swept) return
        // A move the limiter holds back is tried again next frame rather than skipped.
        if (!PacketLedger.canSend(PacketLedger.Category.INVENTORY)) return
        swept.add(slot.index)
        mc.gameMode?.handleContainerInput(screen.menu.containerId, slot.index, 0, ContainerInput.QUICK_MOVE, player)
    }

    /**
     * The pressed button's slots, each clicked once: a shift-click for Steal and Dump, a whole-stack throw for Drop and
     * Drop Inv. One per Delay, or all at once with none.
     */
    private fun tickButton(player: LocalPlayer) {
        val kind = action ?: return
        val screen = mc.gui.screen()
        if (screen == null || screen !== actionScreen || screen !is AbstractContainerScreen<*>) {
            stopButton()
            return
        }
        val menu = screen.menu
        // A stack on the cursor turns these clicks into something else: wait until it is put down.
        if (!menu.carried.isEmpty) return
        val instant = delay.value == 0
        if (!instant && !timer.passed(delay.value.toLong())) return
        val rules = rules(kind)
        while (queue.isNotEmpty()) {
            // The limiter holds the rest back for a later tick.
            if (!PacketLedger.canSend(PacketLedger.Category.INVENTORY)) return
            val slot = menu.slots.getOrNull(queue.removeFirst()) ?: continue
            // Checked again at the click, since the slot may have changed since the press.
            if (!ContainerButtons.wants(kind, view(slot, player), rules) || !canMove(kind, slot, menu, player)) continue
            if (kind.throws) {
                mc.gameMode?.handleContainerInput(menu.containerId, slot.index, WHOLE_STACK, ContainerInput.THROW, player)
            } else {
                mc.gameMode?.handleContainerInput(menu.containerId, slot.index, 0, ContainerInput.QUICK_MOVE, player)
            }
            timer.reset()
            if (!instant) break
        }
        if (queue.isEmpty()) stopButton()
    }

    private fun stopButton() {
        action = null
        actionScreen = null
        queue.clear()
    }

    /** [slot] as [ContainerButtons] sees it. */
    private fun view(
        slot: Slot,
        player: LocalPlayer,
    ): ButtonSlot<Item> {
        val stack = slot.item
        val ours = slot.container === player.inventory
        return ButtonSlot(
            index = slot.index,
            area = if (ours) SlotArea.ofInventory(slot.containerSlot) else SlotArea.CONTAINER,
            item = if (stack.isEmpty) null else stack.item,
            output = !ours && !stack.isEmpty && !slot.mayPlace(stack),
        )
    }

    private fun rules(kind: ContainerAction): ButtonRules<Item> {
        val (whitelist, list) =
            when (kind) {
                ContainerAction.STEAL -> stealWhitelist to stealItems
                ContainerAction.DUMP -> dumpWhitelist to dumpItems
                ContainerAction.DROP, ContainerAction.DROP_INV -> dropWhitelist to dropItems
            }
        return ButtonRules(whitelist.value, { list.has(it) }, { antiDropItems.has(it) }, dropHotbar.value)
    }

    /** A throw always goes; a shift-click only once part of the stack has room on the other side, so a full side ends it. */
    private fun canMove(
        kind: ContainerAction,
        slot: Slot,
        menu: AbstractContainerMenu,
        player: LocalPlayer,
    ): Boolean {
        if (kind.throws) return true
        val stack = slot.item
        val intoInventory = kind == ContainerAction.STEAL
        return menu.slots.any { target ->
            (target.container === player.inventory) == intoInventory &&
                target.mayPlace(stack) &&
                target.item.let { it.isEmpty || (ItemStack.isSameItemSameComponents(it, stack) && it.count < target.getMaxStackSize(it)) }
        }
    }

    /** Throws the listed stacks out of your own inventory, one per Delay or all at once with none; never with a container open. */
    private fun tickAutoDrop(player: LocalPlayer) {
        if (player.containerMenu !== player.inventoryMenu) return
        val instant = delay.value == 0
        if (!instant && !timer.passed(delay.value.toLong())) return
        val menu = player.inventoryMenu
        val last = if (keepHotbar.value) MAIN_END else HOTBAR_END
        for (slot in MAIN_START until last) {
            if (menu.getSlot(slot).item.let { it.isEmpty || !autoDropItems.has(it.item) }) continue
            if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.WAIT)) return
            mc.gameMode?.handleContainerInput(menu.containerId, slot, WHOLE_STACK, ContainerInput.THROW, player)
            timer.reset()
            if (!instant) return
        }
    }

    private companion object {
        /** Inventory menu slots: 9..35 main, 36..44 hotbar. */
        const val MAIN_START = 9
        const val MAIN_END = 36
        const val HOTBAR_END = 45

        /** A THROW click with button 1 throws the whole stack. */
        const val WHOLE_STACK = 1
    }
}
