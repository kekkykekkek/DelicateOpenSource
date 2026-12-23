package dev.delicate.util.player

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.mixin.accessor.InteractionManagerAccessor
import dev.delicate.mixin.accessor.LocalPlayerAccessor
import dev.delicate.util.ServerStats
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.PacketLedger
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.state.BlockState

/** Owns the hotbar selection for modules. */
object InventoryManager : Resettable {
    private val mc
        get() = Minecraft.getInstance()

    private class SlotRequest(
        val owner: Any,
        var slot: Int,
        var priority: Int,
        var yieldToPlayer: Boolean,
    )

    private val requests = LinkedHashMap<Any, SlotRequest>()

    private var savedSlot = -1
    private var activeOwner: Any? = null

    /** The slot the requests last put in hand; -1 while none did. A hand found elsewhere was moved since: see [requestSlot]. */
    private var appliedSlot = -1

    /** Pending swap-back: slot to return to, slot we left, and the tick we left it. */
    private var swapBackTo = -1
    private var swappedTo = -1
    private var swapTick = Int.MIN_VALUE

    /** Held slot: renewed every tick by its owner; -1 when nothing holds one. */
    private var heldSlot = -1
    private var heldTick = Int.MIN_VALUE
    private var heldOwner: Any? = null

    /** Slot held on the server only, and the last tick it is held for, renewed by its owner; the hotbar the player sees stays put. */
    private var serverSlot = -1
    private var serverUntil = Int.MIN_VALUE
    private var serverOwner: Any? = null

    /** The server-only slot is one [settled] holds for a click still waiting on it, rather than one its owner renews every tick. */
    private var settleHold = false

    /** Inside [withServerSlot]: vanilla's own slot sync must not undo the server-only slot mid-action. */
    var serverAction = false
        private set

    /** Swaps by modules without a Silent switch of their own go to the server only (Swaps module). */
    var silentSwaps = true

    /** Owner used for the hold the manager places itself while the player eats from the main hand. */
    private val eating = Any()

    /** Owner of the hold [withServerSlotForNcpPlace] keeps on a place's slot. */
    private val ncpPlace = Any()

    /** Requests at or above this priority may still move the slot while it is held. */
    const val OVERRIDE_PRIORITY = 90

    /** Milliseconds a slot spends in the server's hand before a click the server may refuse goes out from it: three server ticks. */
    private const val SETTLE_MS = 150f

    /** Health, absorption included, from which a main-hand totem stays put through digs. */
    private const val TOTEM_GUARD_HEALTH = 4f

    /** A server running slower takes longer to take a new slot: the wait stretches with it, down to this many ticks a second. */
    private const val SETTLE_MIN_TPS = 2f
    private const val SERVER_TPS = 20f

    /** Ticks [settled] holds a slot on the server for without being asked again: tries a few ticks apart still settle. */
    private const val SETTLE_HOLD = 10

    /** The same for a click tried again every tick, which lets go of the slot soon after it stops asking. */
    private const val SETTLE_HOLD_RETRIED = 2

    /**
     * Ticks after a place that [withServerSlotForNcpPlace] keeps its slot on the server. NoCheatPlus reads the held
     * slot on the second server tick after the place, 50 to 100 ms later; four client ticks leave room for a slow
     * server.
     */
    private const val NCP_HOLD_TICKS = 4

    /** Keeps [slot] selected this tick and the next, against every other module's swaps. */
    fun holdSlot(
        owner: Any,
        slot: Int,
        priority: Int = OVERRIDE_PRIORITY - 1,
    ) {
        val player = mc.player ?: return
        if (slot !in 0..8) return
        requestSlot(owner, slot, priority)
        heldSlot = slot
        heldOwner = owner
        heldTick = player.tickCount
    }

    /**
     * Ends each tick with [slot] held on the server while the player's own hotbar stays where it is, so a tool can
     * count for the server's dig. Interactions sync the real slot first as usual.
     */
    fun holdServerSlot(
        owner: Any,
        slot: Int,
    ) = holdServerSlot(owner, slot, 1, settle = false)

    /** [holdServerSlot] for this tick and the next [ticks], renewed or not; [settle] when [settled] holds it for a waiting click. */
    private fun holdServerSlot(
        owner: Any,
        slot: Int,
        ticks: Int,
        settle: Boolean,
    ) {
        val player = mc.player ?: return
        if (slot !in 0..8) return
        serverSlot = slot
        serverOwner = owner
        serverUntil = player.tickCount + ticks
        settleHold = settle
    }

    fun releaseServerSlot(owner: Any) {
        if (serverOwner !== owner) return
        serverSlot = -1
        serverOwner = null
        settleHold = false
    }

    /** Lets go of the slot [settled] holds for [owner]'s click, once that click is given up. A hold [owner] renews itself stays. */
    fun releaseSettle(owner: Any) {
        if (settleHold) releaseServerSlot(owner)
    }

    /**
     * The server-only slot, or -1 when none is held, the player's bite needs the real one, or a request at
     * [OVERRIDE_PRIORITY] or above wants another.
     */
    fun serverHeldSlot(): Int {
        val player = mc.player ?: return -1
        if (serverSlot !in 0..8 || player.tickCount > serverUntil || usingMainHand(player) || overridden()) return -1
        return serverSlot
    }

    private fun overridden(): Boolean = requests.values.any { it.priority >= OVERRIDE_PRIORITY && it.slot != serverSlot }

    /**
     * Whether a module other than [owner] wants a slot now: a request at any priority, a hold, a bite, or a server-only
     * slot.
     */
    fun wantedByOthers(owner: Any): Boolean {
        if (requests.keys.any { it !== owner }) return true
        if (heldSlot() >= 0 && heldOwner !== owner) return true
        return serverHeldSlot() >= 0 && serverOwner !== owner
    }

    /**
     * Whether a click the server may refuse can go out from [slot] now: once the server has held it for a few ticks.
     * Until then [slot] is held on the server only and the click waits; [retried] when it is tried again every tick, so
     * the hold can lapse sooner.
     *
     * Grim answers a refused click by resending the hand slot, and the server takes a new slot only at the start of its
     * next tick, so a slot change sent with the click would put the old item in the new slot on screen ([HotbarResync]
     * is the fallback). Another module's server-only slot stands, and the click waits for that hold to end.
     */
    fun settled(
        owner: Any,
        slot: Int,
        retried: Boolean = false,
    ): Boolean {
        if (slot !in 0..8) return false
        val held = serverHeldSlot()
        if (held >= 0 && held != slot && serverOwner !== owner) return false

        // Nothing sent since a world change or respawn: the server still has the slot the client last had, and has had it since.
        val known = PacketLedger.lastSlot == slot || PacketLedger.lastSlot < 0
        val ready = sentSlot() == slot && known && PacketLedger.slotHeldMs() >= settleMs()
        // Held even when it is the slot on screen, which a swap for the click may only borrow. Once ready it is held for the click,
        // lapsing after it.
        val ticks =
            when {
                ready -> 1
                retried -> SETTLE_HOLD_RETRIED
                else -> SETTLE_HOLD
            }
        holdServerSlot(owner, slot, ticks, settle = !ready)
        return ready
    }

    /** [SETTLE_MS], stretched on a server running slow. */
    private fun settleMs(): Long {
        val tps = if (ServerStats.hasData) ServerStats.tps.coerceIn(SETTLE_MIN_TPS, SERVER_TPS) else SERVER_TPS
        return (SETTLE_MS * SERVER_TPS / tps).toLong()
    }

    /** The slot the server held as the last client tick ended ([heldAtTickEnd]). */
    private var tickEndSlot = -1

    /** The items in the server's hand and in our own as the last client tick ended ([followHandChange]). */
    private var tickEndServerItem: Item? = null
    private var tickEndOwnItem: Item? = null

    /**
     * The hotbar slot the server held as the last client tick ended, or -1. The server judges a hit with the item held
     * at its last tick. A swap that comes back inside one tick never shows here.
     */
    fun heldAtTickEnd(): Int = tickEndSlot

    /**
     * The server restarts the attack charge when the item in its hand changes between ticks (vanilla Player.tick,
     * `ItemStack.isSameItem`). This follows the changes our own hand did not make: a server-only slot held through a
     * tick, and its way back.
     */
    private fun followHandChange(player: LocalPlayer) {
        val server = if (tickEndSlot in 0..8) player.inventory.getItem(tickEndSlot).item else null
        val own = player.mainHandItem.item
        val lastServer = tickEndServerItem
        if (server != null && lastServer != null && server !== lastServer && own === tickEndOwnItem) player.resetOnlyAttackStrengthTicker()
        tickEndServerItem = server
        tickEndOwnItem = own
    }

    /** The slot the server holds right now. */
    fun sentSlot(): Int {
        val gameMode = mc.gameMode ?: return -1
        @Suppress("CAST_NEVER_SUCCEEDS")
        return (gameMode as InteractionManagerAccessor).getCarriedIndex()
    }

    /**
     * Under experimental checks, an action already sent this tick holds the slot where it is until the next tick (Grim
     * `PacketOrderE`).
     */
    fun slotLocked(): Boolean = !PacketLedger.maySwapSlot()

    /** Puts the server-only slot in hand now, for a packet that needs it this instant; inside [withServerSlot] its slot stands. */
    fun sendServerSlot() {
        val slot = serverHeldSlot()
        if (slot < 0 || serverAction || slotLocked()) return
        val gameMode = mc.gameMode ?: return
        val player = mc.player ?: return

        @Suppress("CAST_NEVER_SUCCEEDS")
        val accessor = gameMode as InteractionManagerAccessor
        if (accessor.getCarriedIndex() == slot) return
        accessor.setCarriedIndex(slot)
        player.connection.send(ServerboundSetCarriedItemPacket(slot))
    }

    /** Just before the movement packet: the server ends the tick on the server-only slot, or back on the real one. */
    fun preMovement() {
        if (slotLocked()) return
        if (serverHeldSlot() >= 0) sendServerSlot() else sync()
    }

    /** The held slot, or -1 when nothing holds one. */
    fun heldSlot(): Int {
        val player = mc.player ?: return -1
        return if (heldSlot in 0..8 && player.tickCount - heldTick <= 1) heldSlot else -1
    }

    /** Whether a swap to [slot] would break a hold this tick. */
    fun blocked(slot: Int): Boolean {
        val held = heldSlot()
        return held >= 0 && held != slot
    }

    /**
     * A totem in the main hand at [TOTEM_GUARD_HEALTH] health or under: swapping a tool in, even on the server only,
     * would leave that hand without it.
     */
    fun totemGuard(player: LocalPlayer): Boolean = player.mainHandItem.`is`(net.minecraft.world.item.Items.TOTEM_OF_UNDYING) &&
        player.health + player.absorptionAmount <= TOTEM_GUARD_HEALTH

    /** Whether the selected slot has to stay put for the player's own item use. */
    fun usingMainHand(player: LocalPlayer): Boolean {
        if (player.isUsingItem) return player.usedItemHand == net.minecraft.world.InteractionHand.MAIN_HAND
        return mc.options.keyUse.isDown &&
            mc.gui.screen() == null &&
            (
                player.mainHandItem.useAnimation != net.minecraft.world.item.ItemUseAnimation.NONE ||
                    player.offhandItem.useAnimation != net.minecraft.world.item.ItemUseAnimation.NONE
                )
    }

    /**
     * Keeps [slot] selected from the next tick on, over requests of a lower [priority]. With [yieldToPlayer] the
     * request is dropped once the hand is moved off that slot, so it never locks the hotbar.
     */
    fun requestSlot(
        owner: Any,
        slot: Int,
        priority: Int = 0,
        yieldToPlayer: Boolean = false,
    ) {
        if (slot !in 0..8) return

        val existing = requests[owner]
        if (existing == null) {
            // The first request: the slot to go back to is the one in hand now, before its owner swaps away on this tick.
            if (requests.isEmpty() && savedSlot !in 0..8) mc.player?.let { savedSlot = it.inventory.selectedSlot }
            requests[owner] = SlotRequest(owner, slot, priority, yieldToPlayer)
            return
        }

        existing.slot = slot
        existing.priority = priority
        existing.yieldToPlayer = yieldToPlayer
    }

    /** Whether [owner] still has a request in, one dropped for the player's own swap ([requestSlot]) included as gone. */
    fun hasRequest(owner: Any): Boolean = requests.containsKey(owner)

    /**
     * Drops [owner]'s request. With [restore] and nothing else asking, the hand goes back to the slot it had before the
     * requests began.
     */
    fun releaseSlot(
        owner: Any,
        restore: Boolean = true,
    ) {
        // Only for a request of its own: an owner with none must not cancel the way back another module's release is owed.
        if (requests.remove(owner) != null && !restore && requests.isEmpty()) savedSlot = -1
        if (heldOwner === owner) {
            heldSlot = -1
            heldOwner = null
        }
    }

    fun owns(owner: Any): Boolean = activeOwner === owner

    /** The slot the hotbar goes back to once the module requests holding it let go. */
    fun restingSlot(): Int = savedSlot.takeIf { it in 0..8 } ?: mc.player?.inventory?.selectedSlot ?: -1

    fun holderName(): String {
        val owner = activeOwner ?: return "None"
        return (owner as? dev.delicate.module.Module)?.name ?: owner.javaClass.simpleName
    }

    /** Start of tick: swap back, apply requests, sync once. A locked slot leaves all three for the next tick. */
    fun preTick() {
        val player = mc.player ?: return
        // Nothing has gone out yet this tick: what the server holds is where the last tick left it.
        tickEndSlot = sentSlot()
        followHandChange(player)
        val inventory = player.inventory
        val locked = slotLocked()

        if (!locked && swapBackTo in 0..8 && player.tickCount != swapTick) {
            // Respect the player scrolling away in the meantime.
            if (inventory.selectedSlot == swappedTo) inventory.selectedSlot = swapBackTo
            swapBackTo = -1
            swappedTo = -1
        }

        // The bite in progress, or about to start, keeps its slot.
        if (usingMainHand(player)) {
            heldSlot = inventory.selectedSlot
            heldOwner = eating
            heldTick = player.tickCount
        } else if (heldOwner === eating) {
            heldSlot = -1
            heldOwner = null
        }

        if (!locked) applyRequests()

        if (heldOwner === eating && !player.isUsingItem) {
            if (usingMainHand(player)) {
                heldSlot = inventory.selectedSlot
            } else {
                heldSlot = -1
                heldOwner = null
            }
        }
        // A server-only slot stays on the server through the tick; interactions still sync the real one first.
        if (!locked && serverHeldSlot() < 0) sync()
    }

    /** For callers outside the tick loop; the loop uses [preTick]. */
    fun resolve() {
        applyRequests()
        sync()
    }

    private fun applyRequests() {
        val player = mc.player ?: return
        val inventory = player.inventory

        // The hand was moved off the slot the requests put there: one that yields to that lets go, and the hand stays put.
        if (appliedSlot in 0..8 && inventory.selectedSlot != appliedSlot) {
            val moved = appliedSlot
            if (requests.values.removeIf { it.yieldToPlayer && it.slot == moved } && requests.isEmpty()) savedSlot = -1
        }

        var winner: SlotRequest? = null
        for (request in requests.values) {
            val best = winner
            if (best == null || request.priority > best.priority) winner = request
        }

        // A held slot stays put unless a request strong enough to break the hold wants another.
        val held = heldSlot()
        if (held >= 0 && (winner == null || (winner.slot != held && winner.priority < OVERRIDE_PRIORITY))) {
            if (heldOwner === eating) {
                if (winner != null || player.isUsingItem) return
            } else {
                winner = requests.values.firstOrNull { it.owner === heldOwner } ?: winner
                if (winner == null || winner.slot != held) return
            }
        }

        if (winner == null) {
            if (savedSlot in 0..8 && inventory.selectedSlot != savedSlot) {
                inventory.selectedSlot = savedSlot
            }
            savedSlot = -1
            activeOwner = null
            appliedSlot = -1
            return
        }

        if (savedSlot !in 0..8) savedSlot = inventory.selectedSlot
        activeOwner = winner.owner

        if (inventory.selectedSlot != winner.slot) inventory.selectedSlot = winner.slot
        appliedSlot = winner.slot
    }

    /** Runs [action] holding [slot]; returns to the previous slot after the next movement packet. */
    fun withSlot(
        slot: Int,
        action: () -> Unit,
    ): Boolean {
        val player = mc.player ?: return false
        if (slot !in 0..8) return false

        val inventory = player.inventory

        // A held slot (a tool before its STOP, a bite in progress) does not move.
        if (inventory.selectedSlot != slot && blocked(slot)) return false

        if (inventory.selectedSlot != slot) {
            if (slotLocked()) return false

            // Multiple swaps in a tick all return to the original slot.
            if (swapBackTo !in 0..8) swapBackTo = inventory.selectedSlot
            inventory.selectedSlot = slot
            swappedTo = slot
            sync()
        }

        // Stamp even without a change, so the swap-back still waits for this action's packet.
        if (swapBackTo in 0..8) swapTick = player.tickCount
        // A server-only slot may stand in for the real one: the action needs the real one.
        if (serverSlot >= 0) sync()

        action()
        return true
    }

    /**
     * Runs [action] with [slot] selected on the server only: the visible hotbar never moves. The previous slot goes
     * back at once, or on the next tick under experimental checks (Grim `PacketOrderE`).
     *
     * The client has [slot] in hand for [action] too, so a click predicts the right block.
     */
    fun withServerSlot(
        slot: Int,
        action: () -> Unit,
    ): Boolean = serverSwap(slot, action, swapBack = !AntiCheatConfig.experimental, guess = true)

    /**
     * [withServerSlot] for a place under the feet: [slot] stays on the server until NoCheatPlus's Scaffold check has
     * read it ([NCP_HOLD_TICKS]). Sent back sooner, its `ToolSwitch` refuses the next place.
     */
    fun withServerSlotForNcpPlace(
        slot: Int,
        action: () -> Unit,
    ): Boolean {
        if (!serverSwap(slot, action, swapBack = false, guess = true)) return false
        holdServerSlot(ncpPlace, slot, NCP_HOLD_TICKS, settle = false)
        return true
    }

    /** [withServerSlot] around a dig, which is no action to Grim's PacketOrderE: the slot goes back at once under experimental checks too. */
    fun withServerSlotForDig(
        slot: Int,
        action: () -> Unit,
    ): Boolean = serverSwap(slot, action, swapBack = true, guess = false)

    private fun serverSwap(
        slot: Int,
        action: () -> Unit,
        swapBack: Boolean,
        guess: Boolean,
    ): Boolean {
        val player = mc.player ?: return false
        val gameMode = mc.gameMode ?: return false
        if (slot !in 0..8) return false

        @Suppress("CAST_NEVER_SUCCEEDS")
        val accessor = gameMode as InteractionManagerAccessor
        val before = accessor.getCarriedIndex()
        if (before != slot && slotLocked()) return false
        if (before != slot) {
            accessor.setCarriedIndex(slot)
            player.connection.send(ServerboundSetCarriedItemPacket(slot))
        }
        // A swap inside another one (a burst of placements, each with its own swap) leaves the outer one's flag up.
        val outer = serverAction
        serverAction = true
        try {
            if (guess) guessingWith(player, slot, action) else action()
        } finally {
            serverAction = outer
        }
        if (swapBack && before != slot) {
            accessor.setCarriedIndex(before)
            player.connection.send(ServerboundSetCarriedItemPacket(before))
        }
        return true
    }

    /**
     * Runs [action] with [slot] selected on the client as well, so predictions use the right item. The visible hand is
     * back before anything draws it, and whatever the prediction took from the stack is put back, as the server sends
     * the new count.
     */
    private fun guessingWith(
        player: LocalPlayer,
        slot: Int,
        action: () -> Unit,
    ) {
        val inventory = player.inventory
        val shown = inventory.selectedSlot
        if (shown == slot) return action()

        val stack = inventory.getItem(slot)
        val count = stack.count
        val counted = !stack.isEmpty
        inventory.selectedSlot = slot
        try {
            action()
        } finally {
            inventory.selectedSlot = shown
            if (counted && inventory.getItem(slot) === stack) stack.count = count
        }
    }

    /** Runs [action] with [slot] in hand: on the server only while [silentSwaps] is on, else as a visible swap. */
    fun swap(
        slot: Int,
        action: () -> Unit,
    ): Boolean = if (silentSwaps) withServerSlot(slot, action) else withSlot(slot, action)

    /**
     * [swap] that waits out a hold, as [withSlot] does: refused while the player's bite or charge (or another module's
     * hold) keeps the hand on another slot, as a slot change would end it.
     */
    fun swapUnlessHeld(
        slot: Int,
        action: () -> Unit,
    ): Boolean = if (silentSwaps) withServerSlotUnlessHeld(slot, action) else withSlot(slot, action)

    /** [withServerSlot], refused as [withSlot] is while a hold keeps the hand on another slot ([swapUnlessHeld]). */
    fun withServerSlotUnlessHeld(
        slot: Int,
        action: () -> Unit,
    ): Boolean {
        val player = mc.player ?: return false
        if (player.inventory.selectedSlot != slot && blocked(slot)) return false
        return withServerSlot(slot, action)
    }

    /** Switches to [slot] and stays there, the way scrolling to it would. */
    fun select(slot: Int): Boolean {
        val player = mc.player ?: return false
        if (slot !in 0..8) return false

        val inventory = player.inventory
        if (inventory.selectedSlot == slot) return true
        if (blocked(slot) || slotLocked()) return false

        inventory.selectedSlot = slot
        sync()
        return true
    }

    private fun sync() {
        val gameMode = mc.gameMode ?: return

        @Suppress("CAST_NEVER_SUCCEEDS")
        (gameMode as InteractionManagerAccessor).syncCarriedItem()
    }

    private var quietTick = Int.MIN_VALUE
    private var quietPlayer: LocalPlayer? = null

    /** True when the server last heard no movement keys, sneak or sprint. */
    fun isInventoryQuiet(player: LocalPlayer): Boolean {
        @Suppress("CAST_NEVER_SUCCEEDS")
        if ((player as LocalPlayerAccessor).getWasSprinting()) return false

        val sent = player.lastSentInput
        return !sent.forward() && !sent.backward() && !sent.left() && !sent.right() && !sent.shift()
    }

    /**
     * Tells the server you stand still (no movement keys, sneak or sprint), so a click sent straight after reads as
     * made standing (Grim `MultiActionsC`). Vanilla sends your real input again next tick. Off under Grim's
     * experimental checks. True when the server now hears you still.
     */
    fun quietNow(player: LocalPlayer): Boolean {
        if (isInventoryQuiet(player)) return true
        if (AntiCheatConfig.experimental) return false

        @Suppress("CAST_NEVER_SUCCEEDS")
        val accessor = player as LocalPlayerAccessor
        val sent = player.lastSentInput
        if (sent.forward() || sent.backward() || sent.left() || sent.right() || sent.shift() || sent.sprint()) {
            val still = net.minecraft.world.entity.player.Input(false, false, false, false, sent.jump(), false, false)
            player.connection.send(net.minecraft.network.protocol.game.ServerboundPlayerInputPacket(still))
            accessor.setLastSentInput(still)
        }
        if (accessor.getWasSprinting()) {
            player.isSprinting = false
            player.connection.send(
                net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket(
                    player,
                    net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket.Action.STOP_SPRINTING,
                ),
            )
            accessor.setWasSprinting(false)
        }
        return isInventoryQuiet(player)
    }

    /** Releases movement, sneak and sprint for the next physics tick, so a click can go out the tick after. */
    fun requestQuiet(player: LocalPlayer) {
        quietTick = player.tickCount + 1
        quietPlayer = player
    }

    /** Whether this tick was the asked-for still tick and its movement packet went out still: a click may follow it now. */
    fun quietJustSent(player: LocalPlayer): Boolean = wantsQuiet(player) && isInventoryQuiet(player)

    /** Whether the input hook should release input this tick. */
    fun wantsQuiet(player: LocalPlayer): Boolean = player === quietPlayer && player.tickCount == quietTick

    /** How a module clicking the inventory handles a moving player. */
    enum class ClickPolicy(
        val label: String,
    ) {
        /** Release input for a tick, then click. */
        PAUSE("Pause"),

        /** Click once the player stops on their own. */
        WAIT("Wait"),

        /** Click anyway; Grim cancels it while moving. */
        IGNORE("Off"),
        ;

        companion object {
            val labels = entries.map { it.label }

            fun of(label: String): ClickPolicy = entries.firstOrNull { it.label == label } ?: PAUSE
        }
    }

    /** Whether a click may go out now. Under [ClickPolicy.PAUSE] a false result has already requested a quiet tick. */
    fun readyToClick(
        player: LocalPlayer,
        policy: ClickPolicy,
    ): Boolean {
        if (!PacketLedger.canSend(PacketLedger.Category.INVENTORY)) return false
        if (policy == ClickPolicy.IGNORE || isInventoryQuiet(player)) return true
        if (policy == ClickPolicy.PAUSE) requestQuiet(player)
        return false
    }

    fun findHotbarSlot(vararg items: Item): Int {
        val inventory = mc.player?.inventory ?: return -1
        for (i in 0..8) {
            if (items.contains(inventory.getItem(i).item)) return i
        }
        return -1
    }

    fun findHotbarSlot(predicate: (ItemStack) -> Boolean): Int {
        val inventory = mc.player?.inventory ?: return -1
        for (i in 0..8) {
            if (predicate(inventory.getItem(i))) return i
        }
        return -1
    }

    fun findBestToolSlot(state: BlockState): Int {
        val inventory = mc.player?.inventory ?: return -1

        var bestSlot = -1
        var bestSpeed = 1.0f

        for (i in 0..8) {
            val speed = inventory.getItem(i).getDestroySpeed(state)
            if (speed > bestSpeed) {
                bestSpeed = speed
                bestSlot = i
            }
        }

        return bestSlot
    }

    fun findInventorySlot(vararg items: Item): Int? {
        val inventory = mc.player?.inventory ?: return null

        for (i in 0..8) {
            if (items.contains(inventory.getItem(i).item)) return i + 36
        }
        for (i in 9 until 36) {
            if (items.contains(inventory.getItem(i).item)) return i
        }
        return null
    }

    override fun onReset(reason: ResetReason) {
        requests.clear()
        savedSlot = -1
        activeOwner = null
        appliedSlot = -1
        swapBackTo = -1
        swappedTo = -1
        swapTick = Int.MIN_VALUE
        quietTick = Int.MIN_VALUE
        quietPlayer = null
        serverSlot = -1
        serverOwner = null
        settleHold = false
        tickEndSlot = -1
        tickEndServerItem = null
        tickEndOwnItem = null
    }
}
