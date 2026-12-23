package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.world.AirPlace
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Holes
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level

/** Walls in your own head so a crystal cannot reach it. */
class SelfTrap :
    Module(
        name = "SelfTrap",
        description = "Places obsidian around your head",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val top = bool("Top", "Also cap the block above your head", true)
    val sides = bool("Sides", "Wall the four sides at head height", true)

    val mode =
        enum(
            "Mode",
            listOf("Strict", "Packet", "None"),
            0,
            "Strict: waits for the turn, one block per tick. Packet: a look packet before each block. None: no rotation at all",
        )
    val silent = bool("Silent", "Swap slots by packet only, leaving your visible hand unchanged", true)
    val delay = int("Delay", "Milliseconds between placements", 100, 0, 1000)
    val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 170f, 20f, 180f)

    val disableWhenDone = bool("Disable When Done", "Turn off once the box is closed", false)
    val onlyOnGround = bool("Only On Ground", "Do nothing while airborne, unless AirPlace is on", true)
    private val smart = bool("Smart", "Only build while an enemy is within Enemy Range", false)
    private val enemyRange = float("Enemy Range", "How close an enemy has to be for Smart", 3f, 1f, 6f).visibleWhen { smart.value }
    private val onlyHole = bool("Only Hole", "Only build while you stand in a hole", false)
    private val onlyStanding = bool("Only Standing", "Do nothing while you crawl or swim, low enough that the box would not fit you", false)

    private val autoDisable = disableTriggers()

    private val timer = Timer()
    private val missing = ArrayList<BlockPos>(5)

    override fun onEnable() {
        timer.reset()
        autoDisable.arm()

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent
            if (autoDisable.check(player) != null) {
                disable()
                return@onEvent
            }

            if (onlyOnGround.value && !player.onGround() && ModuleManager.get<AirPlace>()?.available() != true) {
                release()
                return@onEvent
            }

            if (!wanted(player, world)) {
                release()
                return@onEvent
            }

            collectMissing(world, player)

            if (missing.isEmpty()) {
                release()
                if (disableWhenDone.value) disable()
                return@onEvent
            }

            val slot = InventoryManager.findHotbarSlot(Items.OBSIDIAN)
            if (slot < 0) {
                release()
                return@onEvent
            }

            if (!timer.passed(delay.value.toLong())) return@onEvent

            place(world, player, slot)
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        CombatCoordinator.release(this)
        RotationManager.withdraw(this)
        ActionScheduler.cancel(this)
        // The obsidian a mid-air click was waiting on in the server's hand goes back with it.
        InventoryManager.releaseServerSlot(this)
        missing.clear()
    }

    /** Smart, Only Hole and Only Standing: whether now is a time to build at all. */
    private fun wanted(
        player: LocalPlayer,
        world: Level,
    ): Boolean {
        if (onlyStanding.value && player.bbHeight < STANDING_HEIGHT) return false
        if (onlyHole.value) {
            val feet = player.blockPosition()
            if (!Holes.isHole(world, feet) && Holes.doublePartner(world, feet) == null) return false
        }
        if (!smart.value) return true
        return TargetManager.query(TargetManager.Filter(range = enemyRange.value, players = true, fakePlayers = true)) != null
    }

    /** The head row is measured from the block the feet occupy, not from the eye position. */
    private fun collectMissing(
        world: Level,
        player: LocalPlayer,
    ) {
        missing.clear()

        val head = player.blockPosition().above()

        if (sides.value) {
            add(world, head.north())
            add(world, head.south())
            add(world, head.east())
            add(world, head.west())
        }

        if (top.value) add(world, head.above())
    }

    private fun add(
        world: Level,
        pos: BlockPos,
    ) {
        if (!BlockPlacer.canOccupy(world, pos)) return
        missing.add(pos)
    }

    private fun place(
        world: Level,
        player: LocalPlayer,
        slot: Int,
    ) {
        // Our blocks keep crystals out of them, and a block that keeps us alive takes the tick.
        CombatCoordinator.reserve(this, missing)
        val air = ModuleManager.get<AirPlace>() ?: return
        // Only a block we can actually put down claims the tick; an unplaceable one would starve the aura.
        if (missing.any { player.isWithinBlockInteractionRange(it, 0.0) && air.clickFor(world, player, it) != null }) {
            CombatCoordinator.defend(this)
        }
        for (pos in missing) {
            if (!player.isWithinBlockInteractionRange(pos, 0.0)) continue

            val target = air.clickFor(world, player, pos) ?: continue

            if (mode.current != "Strict") {
                val look = mode.current == "Packet"
                // Silent: the obsidian goes in hand on the server only, so the hotbar on screen never moves.
                val swap = if (silent.value) InventoryManager::withServerSlot else InventoryManager::withSlot
                val _ = swap(slot) {
                    BlockPlacer.submit(
                        owner = this,
                        target = target,
                        hand = InteractionHand.MAIN_HAND,
                        mode = if (look) PlaceMode.PACKET else PlaceMode.NONE,
                        priority = ROTATION_PRIORITY,
                        silentSlot = slot,
                        serverSlot = silent.value,
                        onPlaced = { air.sent(world, player, target) },
                    )
                    if (look) BlockPlacer.restoreLook()
                }

                // Packet and None place synchronously, so the delay can be charged here.
                timer.reset()
                return
            }

            if (ActionScheduler.hasPending(this)) return

            BlockPlacer.submit(
                owner = this,
                target = target,
                hand = InteractionHand.MAIN_HAND,
                mode = PlaceMode.STRICT,
                priority = ROTATION_PRIORITY,
                speed = rotationSpeed.value,
                silentSlot = slot,
                serverSlot = silent.value,
                onPlaced = {
                    timer.reset()
                    air.sent(world, player, target)
                },
            )
            return
        }
    }

    private companion object {
        const val ROTATION_PRIORITY = CombatPriority.SELF_TRAP

        /** Shorter than this, you are crawling or swimming. */
        const val STANDING_HEIGHT = 1f
    }
}
