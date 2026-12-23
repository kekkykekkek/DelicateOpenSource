package dev.delicate.util.player

import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState

/** SpeedMine's hand: which tool a dig finishes with, and having it there a full server tick before the finish. */
class SpeedMineTools(
    private val owner: Any,
    private val cfg: SpeedMineSettings,
) {
    private val mc
        get() = Minecraft.getInstance()

    private var heldSince = -1

    /** Inventory slot (9..35) currently swapped into the hand by Inventory Tools, or -1. */
    private var swappedIn = -1

    /** The finishing tool: a hotbar slot, or with Inventory Tools an inventory slot when that one is faster. */
    class Tool(
        val stack: ItemStack,
        val slot: Int,
        val inventorySlot: Int,
    ) {
        /** The hotbar slot that holds it now; an inventory tool is in the hand once swapped in. */
        fun hotbarSlot(player: LocalPlayer): Int = if (inventorySlot >= 0) player.inventory.selectedSlot else slot
    }

    /** Silent, unless experimental checks make a server-only swap flag (Grim PacketOrderE). */
    fun quiet(): Boolean = cfg.silent.value && !AntiCheatConfig.experimental

    /** Keeps [slot] in hand: on the server only when silent, else in the hotbar ([soft] lets other modules take it). */
    fun hold(
        slot: Int,
        priority: Int,
        soft: Boolean = false,
    ) {
        if (InventoryManager.totemGuard(Minecraft.getInstance().player ?: return)) return
        when {
            quiet() -> InventoryManager.holdServerSlot(owner, slot)
            soft -> InventoryManager.requestSlot(owner, slot, priority)
            else -> InventoryManager.holdSlot(owner, slot, priority)
        }
    }

    fun release() {
        InventoryManager.releaseSlot(owner)
        InventoryManager.releaseServerSlot(owner)
    }

    /**
     * Whether the finish waits on a look another module's aim holds (only NoCheatPlus and Grim's experimental checks
     * read it). The tool stays out of the hand meanwhile, as the server judges hits with the held item, unless [keep].
     */
    fun yieldsToAim(keep: Boolean): Boolean {
        val taken = cfg.rotate.value && (AntiCheatConfig.experimental || AntiCheatConfig.ncp) && RotationManager.isOutranked(owner)
        if (taken && !keep) release()
        return taken
    }

    /** The tool has left the hand, or it is time to stop counting. */
    fun forget() {
        heldSince = -1
    }

    fun reset() {
        heldSince = -1
        swappedIn = -1
    }

    /** The finishing tool for [state] at [pos]: the block there, or the one a spot just mined is waiting to have back. */
    fun best(
        player: LocalPlayer,
        level: Level,
        pos: BlockPos,
        state: BlockState = level.getBlockState(pos),
    ): Tool {
        var best = -1
        var bestDamage = 0f
        val last = if (cfg.inventoryTools.value && !cfg.swapOff) INVENTORY_END else HOTBAR_END
        for (i in 0 until last) {
            val damage = MiningMath.progressWith(player, level, pos, state, player.inventory.getItem(i))
            if (damage > bestDamage) {
                bestDamage = damage
                best = i
            }
        }
        if (swappedIn >= 0) return Tool(player.mainHandItem, player.inventory.selectedSlot, -1)
        if (best < 0) return Tool(player.mainHandItem, -1, -1)
        return if (best < HOTBAR_END) Tool(player.inventory.getItem(best), best, -1) else Tool(player.inventory.getItem(best), -1, best)
    }

    /**
     * A hotbar slot whose item leaves [pos] standing over [ticks] of its dig, for the server to hold: the current one
     * if it does, else any when silent or [anySlot]. -1 when none does.
     *
     * With [startClock] (the server's dig clock at the START, see [SessionTicks]) the item must also keep the dig
     * parked: 26.3's server breaks a parked dig once the held item's damage times (that clock + 1) reaches 1, so after
     * a few minutes on the server even a fist breaks obsidian at once.
     */
    fun idleSlot(
        player: LocalPlayer,
        level: Level,
        pos: BlockPos,
        ticks: Int,
        anySlot: Boolean = quiet(),
        startClock: Int = -1,
    ): Int {
        val state = level.getBlockState(pos)
        val idle = { slot: Int ->
            val damage = MiningMath.progressWith(player, level, pos, state, player.inventory.getItem(slot))
            damage * ticks < SERVER_FINISH && (startClock < 0 || damage * (startClock + 1) < PARK_LIMIT)
        }
        val resting = InventoryManager.restingSlot()
        if (resting >= 0 && idle(resting)) return resting
        if (!anySlot) return -1
        return (0 until HOTBAR_END).firstOrNull(idle) ?: -1
    }

    /** Swaps inventory slot [inventorySlot] into the hand; true once it is there. */
    fun swapIn(
        player: LocalPlayer,
        inventorySlot: Int,
    ): Boolean {
        if (swappedIn >= 0) return true
        if (player.containerMenu !== player.inventoryMenu) return false
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.PAUSE)) return false
        val gameMode = mc.gameMode ?: return false
        gameMode.handleContainerInput(player.inventoryMenu.containerId, inventorySlot, player.inventory.selectedSlot, ContainerInput.SWAP, player)
        swappedIn = inventorySlot
        heldSince = -1
        return false
    }

    /** Puts an Inventory Tools swap back once its finish has gone out, [digging] being false by then. */
    fun swapBack(
        player: LocalPlayer,
        digging: Boolean,
    ): Boolean {
        val slot = swappedIn
        if (slot < 0 || digging) return false
        if (player.containerMenu !== player.inventoryMenu) return false
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.PAUSE)) return true
        val gameMode = mc.gameMode ?: return true
        gameMode.handleContainerInput(player.inventoryMenu.containerId, slot, player.inventory.selectedSlot, ContainerInput.SWAP, player)
        swappedIn = -1
        return true
    }

    /** Whether the finishing tool has been in hand for a full server tick, so the server has applied its Efficiency. */
    fun ready(
        player: LocalPlayer,
        slot: Int,
        tick: Int,
    ): Boolean {
        if (cfg.swapOff || slot < 0) return true
        track(player, slot, tick)
        return heldSince >= 0 && tick - heldSince >= 1
    }

    /** Notes the [tick] [slot] came into hand (the server's hand when silent), or that it left. */
    fun track(
        player: LocalPlayer,
        slot: Int,
        tick: Int,
    ) {
        if (cfg.swapOff || slot < 0) return
        val inHand = if (quiet()) InventoryManager.sentSlot() == slot || InventoryManager.serverHeldSlot() == slot else player.inventory.selectedSlot == slot
        if (!inHand) {
            heldSince = -1
        } else if (heldSince < 0) {
            heldSince = tick
        }
    }

    companion object {
        /** The server breaks a dig finished at this much progress at once. */
        const val SERVER_FINISH = 0.7f

        /** Under 1 (where 26.3 breaks a parked dig) by enough for a server that has run more ticks than counted. */
        private const val PARK_LIMIT = 0.8f

        private const val HOTBAR_END = 9
        private const val INVENTORY_END = 36
    }
}
