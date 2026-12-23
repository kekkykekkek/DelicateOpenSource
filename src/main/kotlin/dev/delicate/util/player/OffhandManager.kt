package dev.delicate.util.player

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.combat.DamageManager
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.HashedStack
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec3

/** Sole owner of the offhand slot, arbitrating between the modules that want it. */
object OffhandManager : Resettable {
    private val mc
        get() = Minecraft.getInstance()

    object Priority {
        /** Keeping you alive outranks everything. */
        const val SURVIVAL = 100

        const val EAT = 70

        const val CRYSTAL = 50

        /** What the Offhand module was told to rest on: outranks a generic resting totem. */
        const val PREFERENCE = 20

        /** What the slot rests on when nothing urgent is happening. */
        const val IDLE = 10
    }

    private const val SWAP_DELAY_MS = 75L

    /** Upper bound on waiting for the server to confirm a predicted swap. */
    private const val CONFIRM_TIMEOUT_MS = 600L

    /** Bounds on how long an offhand-key swap may go without the server saying what the offhand holds. */
    private const val ANSWER_MIN_MS = 300L
    private const val ANSWER_MAX_MS = 1000L

    /** The slot number of a click outside the inventory, which moves nothing with an empty cursor. */
    private const val OUTSIDE_SLOT: Short = -999

    private const val EXPIRY_TICKS = 2L

    /** How long after a pop restaging the spare may pause your input for a tick: the fight is still on. */
    private const val SPARE_URGENT_MS = 5000L

    /** A survival win keeps the slot this long after it lapses, so a flickering threat can't flip the totem out. */
    private const val SURVIVAL_HOLD_TICKS = 20L

    private const val OFFHAND_SLOT = 40

    /** Hotbar slot 0 in the player's inventory menu. */
    private const val HOTBAR_MENU_OFFSET = 36

    /** Hotbar and main inventory, as inventory indices. */
    private const val MAIN_INVENTORY_SIZE = 36

    private const val HOTBAR_SIZE = 9

    private class Request(
        var owner: Any,
        var items: Array<out Item>,
        var priority: Int,
        var tick: Long,
    )

    private val requests = LinkedHashMap<Any, Request>()

    private var tickCounter = 0L
    private var lastSwap = 0L
    private var activeOwner: Any? = null

    /** Whether swaps go on while a chest or other container is open, through that container's own slots. */
    var containerSwaps = false

    private val survivalHold = Request(Unit, emptyArray(), Priority.SURVIVAL, -SURVIVAL_HOLD_TICKS - 1)

    /** Item predicted into the offhand, pending server confirmation. */
    private var awaiting: Item? = null

    /** When the last offhand-key swap went out with no word since from the server on the offhand, or 0. */
    private var unansweredSince = 0L

    /** The hotbar slot that swap took from. */
    private var unansweredSlot = -1

    /** Whether the server has said what the offhand holds since our last pop. */
    private var offhandHeardSincePop = true

    /** Whether the slot holds what the winning request wants, as of the last resolve. */
    private var settled = false

    /** Whether the refill after our last pop had to wait for a still tick, for want of a totem in the hotbar. */
    var popRefillWaited = false
        private set

    /** Ask for [items] in the offhand. */
    fun request(
        owner: Any,
        priority: Int,
        vararg items: Item,
    ) {
        if (items.isEmpty()) return

        val existing = requests[owner]
        if (existing == null) {
            requests[owner] = Request(owner, items, priority, tickCounter)
            return
        }

        existing.items = items
        existing.priority = priority
        existing.tick = tickCounter
    }

    fun release(owner: Any) {
        requests.remove(owner)
        if (activeOwner === owner) activeOwner = null
    }

    fun owns(owner: Any): Boolean = activeOwner === owner

    fun holderName(): String {
        val owner = activeOwner ?: return "None"
        return (owner as? dev.delicate.module.Module)?.name ?: owner.javaClass.simpleName
    }

    /** The only place the offhand is written. Runs at tick start (Grim `Post`). */
    fun resolve() {
        val player = mc.player ?: return
        val interaction = mc.gameMode ?: return

        tickCounter++

        val iterator = requests.entries.iterator()
        while (iterator.hasNext()) {
            if (tickCounter - iterator.next().value.tick > EXPIRY_TICKS) iterator.remove()
        }

        checkUnanswered(player)
        swapForWinner(player, interaction)
    }

    /** Wall time our last totem popped, or 0. */
    var lastPopMs = 0L
        private set

    private val popOwner = Any()

    /** Our totem just popped. */
    fun onPopped(instant: Boolean) {
        val player = mc.player ?: return
        val interaction = mc.gameMode ?: return
        lastPopMs = System.currentTimeMillis()
        popRefillWaited = false

        // The server spends the main hand's totem first, as vanilla checks the hands in that order.
        if (!player.mainHandItem.`is`(Items.TOTEM_OF_UNDYING) && player.offhandItem.`is`(Items.TOTEM_OF_UNDYING)) {
            player.offhandItem.shrink(1)
        }

        request(popOwner, Priority.SURVIVAL, Items.TOTEM_OF_UNDYING)
        awaiting = null
        lastSwap = 0L
        offhandHeardSincePop = false
        if (instant) swapForWinner(player, interaction)
    }

    /**
     * Right after a still tick's movement packet, sends a swap click that was waiting for one, a tick sooner than the
     * next tick's start.
     */
    fun afterQuietTick() {
        val player = mc.player ?: return
        val interaction = mc.gameMode ?: return
        if (settled || !InventoryManager.quietJustSent(player)) return
        swapForWinner(player, interaction)
    }

    /** Settles the slot now, between ticks, for a danger that cannot wait for the next one. */
    fun swapNow() {
        val player = mc.player ?: return
        val interaction = mc.gameMode ?: return
        lastSwap = 0L
        swapForWinner(player, interaction)
    }

    /** Whether a crystal going off at [pos] would take the rest of [player]'s health, less [margin]. */
    fun lethalAt(
        player: LocalPlayer,
        pos: Vec3,
        margin: Float,
    ): Boolean = DamageManager.crystalDamageAt(pos, player, player.boundingBox) + margin >= player.health + player.absorptionAmount

    private fun swapForWinner(
        player: LocalPlayer,
        interaction: MultiPlayerGameMode,
    ) {
        var winner: Request? = null
        for (request in requests.values) {
            val best = winner
            if (best == null || request.priority > best.priority) winner = request
        }
        if (winner != null && winner.priority >= Priority.SURVIVAL) {
            survivalHold.owner = winner.owner
            survivalHold.items = winner.items
            survivalHold.tick = tickCounter
        } else if (tickCounter - survivalHold.tick <= SURVIVAL_HOLD_TICKS && holdable(player)) {
            winner = survivalHold
        }

        activeOwner = winner?.owner
        settled = false
        val wanted = winner?.items
        if (wanted == null) {
            settled = true
            return
        }

        if (isAwaitingConfirmation(player)) return

        // Already holding something acceptable.
        for (item in wanted) {
            if (player.offhandItem.item == item) {
                settled = true
                return
            }
        }

        val priority = winner.priority

        // A click while a container is open would act on the wrong menu. The offhand key works whatever is open.
        val screen = mc.gui.screen()
        val containerOpen = screen != null && screen !is InventoryScreen
        if (containerOpen && !containerSwaps && priority < Priority.SURVIVAL) return

        if (player.isUsingItem && player.usedItemHand == InteractionHand.OFF_HAND && priority < Priority.SURVIVAL) return
        if (System.currentTimeMillis() - lastSwap < SWAP_DELAY_MS) return

        if (!containerOpen && InventoryManager.usingMainHand(player)) {
            clickDuringBite(player, interaction, wanted, priority)
            return
        }

        // Until the client has loaded the world the server silently drops the offhand key, but never a click.
        val loaded = player.connection.hasClientLoaded()
        val hotbar = if (loaded) InventoryManager.findHotbarSlot(*wanted) else -1
        if (hotbar != -1) {
            if (PacketLedger.canSend(PacketLedger.Category.ACTION)) swapFromHotbar(player, hotbar)
            return
        }
        // A loading screen is no container: the inventory is still the menu open, so the click below is the right one.
        if (containerOpen && (loaded || player.containerMenu !== player.inventoryMenu)) {
            if (containerSwaps) clickInContainer(player, interaction, wanted, priority)
            return
        }

        val slot = findInventorySlot(*wanted) ?: return
        if (!PacketLedger.canSend(PacketLedger.Category.INVENTORY)) return

        if (!quietForClick(player, priority)) {
            InventoryManager.requestQuiet(player)
            if (lastPopMs > 0L && wanted.contains(Items.TOTEM_OF_UNDYING)) popRefillWaited = true
            return
        }

        interaction.handleContainerInput(
            player.inventoryMenu.containerId,
            slot,
            OFFHAND_SLOT,
            ContainerInput.SWAP,
            player,
        )

        lastSwap = System.currentTimeMillis()
    }

    /** The offhand swap clicked on the open container's own copy of the inventory slot holding [wanted]. */
    private fun clickInContainer(
        player: LocalPlayer,
        interaction: MultiPlayerGameMode,
        wanted: Array<out Item>,
        priority: Int,
    ) {
        val menu = player.containerMenu
        val inventory = player.inventory
        val index = (0 until MAIN_INVENTORY_SIZE).firstOrNull { wanted.contains(inventory.getItem(it).item) } ?: return
        val menuSlot = menu.slots.firstOrNull { it.container === inventory && it.containerSlot == index } ?: return
        if (!PacketLedger.canSend(PacketLedger.Category.INVENTORY)) return
        if (!quietForClick(player, priority)) {
            if (priority >= Priority.SURVIVAL) InventoryManager.requestQuiet(player)
            return
        }
        interaction.handleContainerInput(menu.containerId, menuSlot.index, OFFHAND_SLOT, ContainerInput.SWAP, player)
        lastSwap = System.currentTimeMillis()
    }

    /**
     * A window-click swap that leaves the main hand, and the use in it, alone. Takes from the main inventory first, so
     * a hotbar totem stays ready for the offhand key.
     */
    private fun clickDuringBite(
        player: LocalPlayer,
        interaction: MultiPlayerGameMode,
        wanted: Array<out Item>,
        priority: Int,
    ) {
        val inventory = player.inventory
        val slot =
            (HOTBAR_SIZE until MAIN_INVENTORY_SIZE).firstOrNull { wanted.contains(inventory.getItem(it).item) }
                ?: findInventorySlot(*wanted, except = inventory.selectedSlot + HOTBAR_MENU_OFFSET)
                ?: return
        if (!PacketLedger.canSend(PacketLedger.Category.INVENTORY)) return
        if (!quietForClick(player, priority)) {
            if (priority >= Priority.SURVIVAL) InventoryManager.requestQuiet(player)
            val noHotbarTotem = InventoryManager.findHotbarSlot(Items.TOTEM_OF_UNDYING) == -1
            if (lastPopMs > 0L && wanted.contains(Items.TOTEM_OF_UNDYING) && noHotbarTotem) popRefillWaited = true
            return
        }

        interaction.handleContainerInput(player.inventoryMenu.containerId, slot, OFFHAND_SLOT, ContainerInput.SWAP, player)
        lastSwap = System.currentTimeMillis()
    }

    /**
     * Whether a click may go out now. A survival swap doesn't wait for you to stand still: the server is told you
     * stopped, the click follows at once, and your keys come back next tick.
     */
    private fun quietForClick(
        player: LocalPlayer,
        priority: Int,
    ): Boolean = InventoryManager.isInventoryQuiet(player) || (priority >= Priority.SURVIVAL && InventoryManager.quietNow(player))

    /** Sends the offhand-key swap from [slot] and predicts it locally so we don't swap twice; the hotbar shown never moves. */
    private fun swapFromHotbar(
        player: LocalPlayer,
        slot: Int,
    ) {
        val connection = player.connection

        val sent =
            InventoryManager.withServerSlot(slot) {
                connection.send(ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ZERO, Direction.DOWN))

                val inventory = player.inventory
                val incoming: ItemStack = inventory.getItem(slot)
                val outgoing: ItemStack = player.getItemInHand(InteractionHand.OFF_HAND)

                inventory.setItem(slot, outgoing)
                player.setItemInHand(InteractionHand.OFF_HAND, incoming)
                player.stopUsingItem()

                awaiting = incoming.item

                // Right after a pop the server resends the offhand anyway, which reveals a dropped swap; otherwise its
                // answer to this swap is watched for.
                val now = System.currentTimeMillis()
                val popAnswerComing = !offhandHeardSincePop && now - lastPopMs < answerWindowMs()
                unansweredSince = if (popAnswerComing) 0L else now
                unansweredSlot = slot
            }

        // Refused (the slot is locked this tick): no swap went out, so the next try needn't wait out the swap delay.
        if (sent) lastSwap = System.currentTimeMillis()
    }

    private fun isAwaitingConfirmation(player: LocalPlayer): Boolean {
        val expected = awaiting ?: return false

        val elapsed = System.currentTimeMillis() - lastSwap
        if (elapsed >= CONFIRM_TIMEOUT_MS) {
            awaiting = null
            return false
        }

        // Leave the slot alone until the prediction is confirmed or overwritten.
        return player.offhandItem.item == expected && elapsed < confirmWindowMs()
    }

    /** The server said what the offhand holds (that slot, or the whole inventory): any swap of ours is answered. */
    fun onServerOffhand() {
        unansweredSince = 0L
        offhandHeardSincePop = true
    }

    /**
     * An offhand-key swap the server never answered was probably dropped, so the totem shown isn't there. Tells the
     * server what the two slots show, in a click that moves nothing, and it sends back any that are wrong. Not a full
     * resync, which would undo later swaps on screen.
     */
    private fun checkUnanswered(player: LocalPlayer) {
        val since = unansweredSince
        if (since == 0L || System.currentTimeMillis() - since < answerWindowMs()) return
        val menu = player.inventoryMenu
        // Only on the inventory itself, with nothing on the cursor and no inventory screen in use; tried again next tick.
        if (player.containerMenu !== menu || !menu.carried.isEmpty || mc.gui.screen() is AbstractContainerScreen<*>) return
        if (!PacketLedger.canSend(PacketLedger.Category.INVENTORY)) return
        if (!quietForClick(player, Priority.SURVIVAL)) {
            InventoryManager.requestQuiet(player)
            return
        }

        val hash = player.connection.decoratedHashOpsGenenerator()
        val shown = Int2ObjectOpenHashMap<HashedStack>()
        val from = unansweredSlot + HOTBAR_MENU_OFFSET
        for (index in intArrayOf(InventoryMenu.SHIELD_SLOT, from)) shown.put(index, HashedStack.create(menu.getSlot(index).item, hash))
        player.connection.send(ServerboundContainerClickPacket(menu.containerId, menu.stateId, OUTSIDE_SLOT, 0, ContainerInput.PICKUP, shown, HashedStack.EMPTY))
        unansweredSince = 0L
    }

    /** How long an offhand-key swap may go with no word from the server on the offhand: two round trips and some ticks. */
    private fun answerWindowMs(): Long {
        val player = mc.player ?: return ANSWER_MAX_MS
        val latency = mc.connection?.getPlayerInfo(player.uuid)?.latency ?: return ANSWER_MAX_MS
        return (latency * 2L + 200L).coerceIn(ANSWER_MIN_MS, ANSWER_MAX_MS)
    }

    /** About one round trip at current ping. */
    private fun confirmWindowMs(): Long {
        val player = mc.player ?: return CONFIRM_TIMEOUT_MS
        val latency = mc.connection?.getPlayerInfo(player.uuid)?.latency ?: return CONFIRM_TIMEOUT_MS
        return (latency * 2L + 100L).coerceIn(150L, CONFIRM_TIMEOUT_MS)
    }

    /**
     * Spare: keeps one totem in an empty hotbar slot, so the swap after a pop is the offhand key, which works while
     * moving, rather than an inventory click. Uses only an empty slot other than the held one. Paced by
     * [restockPolicy].
     */
    fun keepSpare(player: LocalPlayer) {
        if (!settled || isAwaitingConfirmation(player)) return
        if (player.containerMenu !== player.inventoryMenu) return
        val inventory = player.inventory
        if (InventoryManager.findHotbarSlot(Items.TOTEM_OF_UNDYING) != -1) return
        val slot = spareSlot(inventory.selectedSlot, InventoryManager.sentSlot()) { inventory.getItem(it).isEmpty }
        if (slot == -1) return
        val donor = (HOTBAR_SIZE until MAIN_INVENTORY_SIZE).firstOrNull { inventory.getItem(it).`is`(Items.TOTEM_OF_UNDYING) } ?: return
        val now = System.currentTimeMillis()
        if (now - lastSwap < SWAP_DELAY_MS) return
        if (!InventoryManager.readyToClick(player, restockPolicy(now))) return
        val interaction = mc.gameMode ?: return
        interaction.handleContainerInput(player.inventoryMenu.containerId, donor, slot, ContainerInput.SWAP, player)
        lastSwap = now
    }

    /**
     * How a hotbar totem restock clicks: within [SPARE_URGENT_MS] of a pop it pauses your input for a tick; otherwise
     * it waits until you stand still.
     */
    fun restockPolicy(now: Long = System.currentTimeMillis()): InventoryManager.ClickPolicy {
        val urgent = lastPopMs > 0L && now - lastPopMs < SPARE_URGENT_MS
        return if (urgent) InventoryManager.ClickPolicy.PAUSE else InventoryManager.ClickPolicy.WAIT
    }

    /** The hotbar slot a spare totem goes in: the last empty one that is neither [selected] nor [sent], or -1. */
    fun spareSlot(
        selected: Int,
        sent: Int,
        isEmpty: (Int) -> Boolean,
    ): Int = (HOTBAR_SIZE - 1 downTo 0).firstOrNull { it != selected && it != sent && isEmpty(it) } ?: -1

    /** Screen-handler slot holding any of [items], hotbar first, skipping the menu slot [except]. */
    fun findInventorySlot(
        vararg items: Item,
        except: Int = -1,
    ): Int? {
        val inventory = mc.player?.inventory ?: return null

        for (i in 0..8) {
            if (i + HOTBAR_MENU_OFFSET != except && items.contains(inventory.getItem(i).item)) return i + HOTBAR_MENU_OFFSET
        }

        for (i in 9 until 36) {
            if (items.contains(inventory.getItem(i).item)) return i
        }

        return null
    }

    fun has(vararg items: Item): Boolean = findInventorySlot(*items) != null

    private fun holdable(player: LocalPlayer): Boolean = survivalHold.items.any { player.offhandItem.`is`(it) } || has(*survivalHold.items)

    override fun onReset(reason: ResetReason) {
        requests.clear()
        activeOwner = null
        survivalHold.tick = -SURVIVAL_HOLD_TICKS - 1
        lastSwap = 0L
        awaiting = null
        unansweredSince = 0L
        unansweredSlot = -1
        offhandHeardSincePop = true
        lastPopMs = 0L
        popRefillWaited = false
        settled = false
    }
}
