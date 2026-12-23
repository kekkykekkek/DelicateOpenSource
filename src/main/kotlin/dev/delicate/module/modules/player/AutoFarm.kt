package dev.delicate.module.modules.player

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.Timer
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.AttachedStemBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.CropBlock
import net.minecraft.world.level.block.NetherWartBlock
import net.minecraft.world.level.block.StemBlock
import net.minecraft.world.level.block.SweetBerryBushBlock
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class AutoFarm :
    Module(
        name = "AutoFarm",
        description = "Harvests and replants crops, picks berries and grows young crops with bone meal",
        category = Category.PLAYER,
    ) {
    val range = float("Range", "How far around you crops are looked for", 5f, 2f, 8f)
    val delay = int("Delay", "Milliseconds between actions, with a little random spread", 200, 50, 1000)
    val scanDelay = int("Scan Delay", "Milliseconds between looks around for work", 600, 200, 2000)
    private val walk = bool("Walk", "Walk over to work out of reach", true)

    private val wheat = bool("Wheat", "Harvest wheat", true)
    private val carrots = bool("Carrots", "Harvest carrots", true)
    private val potatoes = bool("Potatoes", "Harvest potatoes", true)
    private val beetroot = bool("Beetroot", "Harvest beetroot", true)
    private val netherWart = bool("Nether Wart", "Harvest nether wart", true)
    private val sugarCane = bool("Sugar Cane", "Cut sugar cane above the bottom block, so it grows back", true)
    private val melons = bool("Melons", "Break melons grown from a stem", true)
    private val pumpkins = bool("Pumpkins", "Break pumpkins grown from a stem", true)
    private val berries = bool("Berries", "Pick ripe sweet berries without breaking the bush", true)

    private val replant = bool("Replant", "Plant the same seed back where a crop was harvested", true)
    private val plantEmpty =
        bool("Plant Empty", "Also plant bare farmland and soul sand, with the seed of a crop beside it when you carry one", true)
    private val bonemeal = bool("Bonemeal", "Grow young crops and bushes with bone meal from the hotbar", false)
    private val bonemealLimit =
        int("Bonemeal Reserve", "Bone meal to keep back in the hotbar; it stops below this", 0, 0, 64).visibleWhen { bonemeal.value }

    private val actionTimer = Timer()
    private val scanTimer = Timer()

    private enum class Job { BREAK, PICK, FERTILIZE, PLANT }

    private class Work(
        val pos: BlockPos,
        val job: Job,
        /** The seed to plant back after a break, or null when nothing grows back from a seed. */
        val seed: Item?,
    )

    private var targets = mutableListOf<Work>()
    private var current: Work? = null

    private enum class State {
        ACT,
        WAIT_FOR_AIR,
        WAIT_EXTRA,
        REPLANT,
    }

    private var state = State.ACT
    private var retries = 0

    /** Ticks spent in [State.WAIT_FOR_AIR]; the break can be denied and never show. */
    private var waitTicks = 0

    /** Set by the tick handler when the current crop is out of reach. */
    private var walking = false

    override fun onEnable() {
        walking = false

        onEvent<MovementInputEvent> { event ->
            if (!walking) return@onEvent
            val player = mc.player ?: return@onEvent
            val target = current ?: return@onEvent

            steer(event, player, target.pos)
        }

        onEvent<TickEvent> {
            val player = mc.player ?: return@onEvent
            val world = mc.level ?: return@onEvent

            if (scanTimer.passed(scanDelay.value.toLong())) {
                targets = findWork(player, world)
                scanTimer.reset()
            }

            val work = current?.takeIf { state != State.ACT || targets.any { t -> t.pos == it.pos } } ?: nextWork(player)
            if (work == null) {
                walking = false
                RotationManager.withdraw(this)
                return@onEvent
            }

            val target = work.pos
            val distSq = player.distanceToSqr(target.x + 0.5, target.y + 0.5, target.z + 0.5)
            if (distSq > REACH.pow(2)) {
                // Steered in the input event; the head is left alone while walking.
                RotationManager.withdraw(this)
                walking = walk.value
                if (!walk.value) {
                    targets.remove(work)
                    resetTarget()
                }
                return@onEvent
            }
            walking = false

            // A break in progress continues every tick, as a melon or pumpkin takes several. The replant follows a tick
            // after the break rather than a whole Delay.
            if (state != State.ACT) {
                aim(player, target)
                act(player, world, work)
                return@onEvent
            }

            if (!actionTimer.passed(nextDelay())) return@onEvent

            aim(player, target)
            if (!RotationManager.isSettled(this)) return@onEvent

            act(player, world, work)
        }
    }

    private fun nextWork(player: LocalPlayer): Work? {
        val next = targets.minByOrNull { player.distanceToSqr(it.pos.x + 0.5, it.pos.y + 0.5, it.pos.z + 0.5) } ?: return null
        current = next
        state = State.ACT
        retries = 0
        return next
    }

    private fun act(
        player: LocalPlayer,
        world: Level,
        work: Work,
    ) {
        val target = work.pos
        when (state) {
            State.ACT -> {
                if (!stillWanted(world, work)) {
                    targets.remove(work)
                    resetTarget()
                    return
                }
                when (work.job) {
                    Job.BREAK -> {
                        BlockBreaker.progress(target, BlockBreaker.bestFace(world, player, target))
                        state = State.WAIT_FOR_AIR
                        waitTicks = 0
                    }

                    // Bone meal in hand would grow an unripe bush instead of picking it; a ripe one is picked either way.
                    Job.PICK -> {
                        useOn(player, target, Direction.UP, slot = -1)
                        finish(work)
                    }

                    Job.FERTILIZE -> {
                        val slot = bonemealSlot(player)
                        if (slot >= 0) useOn(player, target, Direction.UP, slot)
                        finish(work)
                    }

                    Job.PLANT -> {
                        val slot = work.seed?.let { InventoryManager.findHotbarSlot(it) } ?: -1
                        if (slot >= 0 && soilFor(world, target)) useOn(player, target.below(), Direction.UP, slot)
                        finish(work)
                    }
                }
                actionTimer.reset()
            }

            State.WAIT_FOR_AIR -> {
                if (world.getBlockState(target).isAir) {
                    state = State.WAIT_EXTRA
                } else if (++waitTicks > WAIT_FOR_AIR_TICKS) {
                    // The break never landed; move on and let the next scan offer it again.
                    finish(work)
                } else {
                    BlockBreaker.progress(target, BlockBreaker.bestFace(world, player, target))
                }
            }

            State.WAIT_EXTRA -> state = if (replant.value && work.seed != null) State.REPLANT else State.ACT.also { finish(work) }

            State.REPLANT -> {
                val seed = work.seed ?: return finish(work)
                val slot = InventoryManager.findHotbarSlot(seed)
                if (slot < 0 || !soilFor(world, target)) return finish(work)

                useOn(player, target.below(), Direction.UP, slot)
                if (world.getBlockState(target).block !== Blocks.AIR || ++retries > MAX_RETRIES) finish(work)
                actionTimer.reset()
            }
        }
    }

    /** Uses the item in [slot] (or whatever is held, for -1) on [pos]'s [face], with the look already on it. */
    private fun useOn(
        player: LocalPlayer,
        pos: BlockPos,
        face: Direction,
        slot: Int,
    ) {
        val gameMode = mc.gameMode ?: return
        val hit = BlockHitResult(Vec3.atCenterOf(pos).relative(face, 0.5), face, pos, false)
        val use = {
            // Silent aim: the click must carry the server look.
            RotationManager.withServerRotation { gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit) }
            Interactions.swingUse(player, InteractionHand.MAIN_HAND)
        }
        if (slot < 0) use() else InventoryManager.swapUnlessHeld(slot) { use() }
    }

    private fun finish(work: Work) {
        targets.remove(work)
        resetTarget()
    }

    private fun aim(
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        val eyes = Vec3(player.x, player.eyeY, player.z)
        val (yaw, pitch) = RotationUtil.rotationsTo(eyes, Vec3.atCenterOf(pos))
        RotationManager.submit(this, yaw, pitch)
    }

    /** Walks toward [pos] without turning the head. */
    private fun steer(
        event: MovementInputEvent,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        val dx = pos.x + 0.5 - player.x
        val dz = pos.z + 0.5 - player.z
        val distance = sqrt(dx * dx + dz * dz)
        if (distance < 1.0e-4) return

        // Inverse of the rotation Entity.getInputVector applies.
        val yaw = Math.toRadians(RotationManager.cameraYaw(player).toDouble())
        val s = sin(yaw)
        val c = cos(yaw)

        event.sideways = ((dx * c + dz * s) / distance * WALK_INPUT).toFloat()
        event.forward = ((dz * c - dx * s) / distance * WALK_INPUT).toFloat()
    }

    private fun nextDelay(): Long = delay.value.toLong() + Random.nextLong(-50, 100)

    override fun onDisable() {
        walking = false
        resetTarget()
    }

    private fun resetTarget() {
        current = null
        state = State.ACT
        retries = 0
        waitTicks = 0
    }

    private fun findWork(
        player: LocalPlayer,
        world: Level,
    ): MutableList<Work> {
        val list = mutableListOf<Work>()
        val r = range.value.toInt()
        val origin = player.blockPosition()
        val fertilize = bonemeal.value && bonemealSlot(player) >= 0

        for (pos in BlockPos.betweenClosed(origin.offset(-r, -1, -r), origin.offset(r, 2, r))) {
            workAt(world, pos, fertilize)?.let { list.add(it) }
        }
        return list
    }

    /** What there is to do at [pos], if anything. */
    private fun workAt(
        world: Level,
        pos: BlockPos,
        fertilize: Boolean,
    ): Work? {
        val state = world.getBlockState(pos)
        val block = state.block
        val seed = seedOf(block)
        return when {
            block is CropBlock && seed != null -> {
                when {
                    block.isMaxAge(state) -> Work(pos.immutable(), Job.BREAK, seed)
                    fertilize -> Work(pos.immutable(), Job.FERTILIZE, null)
                    else -> null
                }
            }

            block === Blocks.NETHER_WART && netherWart.value && state.getValue(NetherWartBlock.AGE) == NetherWartBlock.MAX_AGE ->
                Work(pos.immutable(), Job.BREAK, Items.NETHER_WART)

            block === Blocks.SWEET_BERRY_BUSH && berries.value -> {
                val age = state.getValue(SweetBerryBushBlock.AGE)
                when {
                    age >= RIPE_BERRY_AGE -> Work(pos.immutable(), Job.PICK, null)
                    fertilize -> Work(pos.immutable(), Job.FERTILIZE, null)
                    else -> null
                }
            }

            // The second block of a stalk, so the bottom one stays to grow back.
            block === Blocks.SUGAR_CANE && sugarCane.value && world.getBlockState(pos.below()).`is`(Blocks.SUGAR_CANE) &&
                !world.getBlockState(pos.below(2)).`is`(Blocks.SUGAR_CANE) -> Work(pos.immutable(), Job.BREAK, null)

            (block === Blocks.MELON && melons.value) || (block === Blocks.PUMPKIN && pumpkins.value) ->
                if (grownFromStem(world, pos)) Work(pos.immutable(), Job.BREAK, null) else null

            state.isAir && plantEmpty.value -> plantWork(world, pos)

            else -> null
        }
    }

    /** The seed a farmland crop grows from, for crops that are switched on. */
    private fun seedOf(block: Block): Item? = when {
        block === Blocks.WHEAT && wheat.value -> Items.WHEAT_SEEDS
        block === Blocks.CARROTS && carrots.value -> Items.CARROT
        block === Blocks.POTATOES && potatoes.value -> Items.POTATO
        block === Blocks.BEETROOTS && beetroot.value -> Items.BEETROOT_SEEDS
        else -> null
    }

    /** Planting for a bare spot: wart on soul sand, and on farmland a neighbour's seed, else the first crop you carry seed for. */
    private fun plantWork(
        world: Level,
        pos: BlockPos,
    ): Work? {
        val soil = world.getBlockState(pos.below())
        val seed =
            when {
                soil.`is`(Blocks.SOUL_SAND) -> if (netherWart.value) Items.NETHER_WART else null

                // A melon or pumpkin grows onto the spot beside its stem, so that one stays bare.
                soil.`is`(Blocks.FARMLAND) && !besideStem(world, pos) ->
                    Direction.Plane.HORIZONTAL.firstNotNullOfOrNull { carried(seedOf(world.getBlockState(pos.relative(it)).block)) }
                        ?: FARMLAND_CROPS.firstNotNullOfOrNull { carried(seedOf(it)) }

                else -> null
            } ?: return null
        if (InventoryManager.findHotbarSlot(seed) < 0) return null
        return Work(pos.immutable(), Job.PLANT, seed)
    }

    private fun carried(seed: Item?): Item? = seed?.takeIf { InventoryManager.findHotbarSlot(it) >= 0 }

    private fun besideStem(
        world: Level,
        pos: BlockPos,
    ): Boolean = Direction.Plane.HORIZONTAL.any {
        val block = world.getBlockState(pos.relative(it)).block
        block is StemBlock || block is AttachedStemBlock
    }

    /** A melon or pumpkin with a stem pointing at it: a farm's, not one placed for decoration. */
    private fun grownFromStem(
        world: Level,
        pos: BlockPos,
    ): Boolean {
        for (direction in Direction.Plane.HORIZONTAL) {
            val stem = world.getBlockState(pos.relative(direction))
            if (stem.block is AttachedStemBlock && stem.getValue(AttachedStemBlock.FACING) == direction.opposite) return true
        }
        return false
    }

    /** The scanned work at [work]'s spot still needs doing. */
    private fun stillWanted(
        world: Level,
        work: Work,
    ): Boolean = workAt(world, work.pos, fertilize = work.job == Job.FERTILIZE)?.job == work.job

    private fun soilFor(
        world: Level,
        pos: BlockPos,
    ): Boolean {
        val soil = world.getBlockState(pos.below())
        return world.getBlockState(pos).isAir && (soil.`is`(Blocks.FARMLAND) || soil.`is`(Blocks.SOUL_SAND))
    }

    /** A hotbar slot with bone meal above the reserve, or -1. */
    private fun bonemealSlot(player: LocalPlayer): Int {
        val slot = InventoryManager.findHotbarSlot(Items.BONE_MEAL)
        if (slot < 0) return -1
        return if (player.inventory.getItem(slot).count > bonemealLimit.value) slot else -1
    }

    private companion object {
        /** Fraction of full forward input; a slow walk up to the crop. */
        const val WALK_INPUT = 0.4f

        /** Distance from the eye at which work is done without walking closer. */
        const val REACH = 4.5

        /** Replant attempts before a crop is given up on. */
        const val MAX_RETRIES = 5

        /** Ticks to keep breaking before re-targeting; a melon by hand takes 30. */
        const val WAIT_FOR_AIR_TICKS = 60

        /** A sweet berry bush gives berries from this age. */
        const val RIPE_BERRY_AGE = 2

        val FARMLAND_CROPS = listOf(Blocks.WHEAT, Blocks.CARROTS, Blocks.POTATOES, Blocks.BEETROOTS)
    }
}
