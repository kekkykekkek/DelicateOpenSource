package dev.delicate.util.player

import dev.delicate.util.ActionScheduler
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level

class MiningDriver(
    private val owner: Any,
) {
    private val mc get() = Minecraft.getInstance()

    var rotationSpeed = 180f

    var rotationPriority = 2
    var slotPriority = 6

    var autoTool = true
    var swing = true

    var noCooldown = true

    /** Hotbar tools the driver may switch to; a refused tool is never picked. */
    var toolFilter: (ItemStack) -> Boolean = { true }

    /** Choose the face once per target instead of re-deriving it every tick. */
    var stableFace = false

    /** Whether we hold claims on the shared managers (keyed by the owning module). */
    private var holding = false

    private var current: BlockPos? = null
    private var currentFace = Direction.UP
    private var facePinnedFor: BlockPos? = null

    val target: BlockPos? get() = current

    var finishedTarget = false
        private set

    /** Ticks left to wait after a block breaks before [step] picks the next. */
    private var waitTicks = 0

    fun hasTarget(
        world: Level,
        player: LocalPlayer,
    ): Boolean {
        val pos = current ?: return false
        return BlockBreaker.canBreak(world, player, pos)
    }

    fun setTarget(pos: BlockPos?) {
        current = pos
    }

    fun tick(
        world: Level,
        player: LocalPlayer,
    ) {
        finishedTarget = false

        val pos = current ?: run {
            idle()
            return
        }

        if (!BlockBreaker.canBreak(world, player, pos)) {
            current = null
            finishedTarget = true
            idle()
            return
        }

        if (!stableFace || facePinnedFor != pos) {
            currentFace = BlockBreaker.bestFace(world, player, pos)
            facePinnedFor = pos
        }

        holding = true
        equipFor(world, pos)
        if (noCooldown) BlockBreaker.clearCooldown()

        BlockBreaker.aimThen(owner, pos, currentFace, rotationPriority, rotationSpeed) {
            BlockBreaker.progress(pos, currentFace, swing || AntiCheatConfig.miningSwing)
        }
    }

    /** A tick of digging block after block: once the last is gone and [delay] ticks have passed, digs what [next] picks. */
    fun step(
        world: Level,
        player: LocalPlayer,
        delay: Int,
        next: () -> BlockPos?,
    ) {
        if (!hasTarget(world, player)) {
            if (waitTicks > 0) {
                waitTicks--
                idle()
                return
            }
            setTarget(next())
        }
        tick(world, player)
        if (finishedTarget) waitTicks = delay
    }

    fun idle() {
        InventoryManager.releaseSlot(owner)
    }

    /** Safe to call every tick; only releases if mining, so the owner's placements survive. */
    fun stop() {
        current = null
        finishedTarget = false
        waitTicks = 0
        facePinnedFor = null

        if (!holding) return
        holding = false

        BlockBreaker.cancelBreaking()
        ActionScheduler.cancel(owner)
        RotationManager.withdraw(owner)
        InventoryManager.releaseSlot(owner)
    }

    fun reset() {
        current = null
        finishedTarget = false
        waitTicks = 0
        facePinnedFor = null
        holding = false
    }

    private fun equipFor(
        world: Level,
        pos: BlockPos,
    ) {
        if (!autoTool) return

        val state = world.getBlockState(pos)
        var slot = -1
        var bestSpeed = 1f
        val inventory = mc.player?.inventory
        if (inventory != null) {
            for (i in 0..8) {
                val stack = inventory.getItem(i)
                if (!toolFilter(stack)) continue
                val speed = stack.getDestroySpeed(state)
                if (speed > bestSpeed) {
                    bestSpeed = speed
                    slot = i
                }
            }
        }
        if (slot == -1) {
            InventoryManager.releaseSlot(owner)
        } else {
            InventoryManager.requestSlot(owner, slot, slotPriority)
        }
    }
}
