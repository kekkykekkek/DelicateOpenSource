package dev.delicate.module.modules.player

import dev.delicate.event.ResetReason
import dev.delicate.event.events.AnimalLoveEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.interact
import dev.delicate.util.Timer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.animal.Animal
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/**
 * Feeds pairs of animals so they breed. The client never learns which animals are in love or on cooldown, so this keeps
 * its own record from the hearts: one that shows none after a feed is left alone a while. Feeds only when a partner
 * exists, within reach and in sight.
 */
class AutoBreed :
    Module(
        name = "AutoBreed",
        description = "Legit automatic breeding for survival servers",
        category = Category.PLAYER,
    ) {
    val range =
        float(
            "Range",
            "How far an animal may be, from your eyes to its body. 3 is a player's normal reach; past it Grim refuses the click",
            3f,
            1f,
            6f,
        )
    val delay = int("Delay", "Milliseconds between feeds", 700, 100, 3000)
    val maxPerType = int("Max Per Type", "Stop breeding a kind of animal once this many of it are within 16 blocks", 12, 2, 50)

    private val timer = Timer()

    /** The animal being aimed at; fed once the rotation has arrived. */
    private var pending: Animal? = null
    private var aimTicks = 0

    /** Ticks since this was turned on: the clock the records below run on. */
    private var ticks = 0

    /** Animal id to the tick its hearts showed: in love, so not fed again, for [LOVE_TICKS]. */
    private val lovedAt = HashMap<Int, Int>()

    /** Animal id to the tick it was fed, until its hearts show or [CONFIRM_TICKS] pass without them. */
    private val fedAt = HashMap<Int, Int>()

    /** Animal id to the tick a feed brought no hearts: on its breeding cooldown, or not one to breed, for [REFUSED_TICKS]. */
    private val refusedAt = HashMap<Int, Int>()

    override fun onEnable() {
        clear()

        onEvent<AnimalLoveEvent> { event ->
            val id = event.animal.id
            lovedAt[id] = ticks
            fedAt.remove(id)
            refusedAt.remove(id)
        }

        onEvent<PreTickEvent> {
            val player = mc.player ?: return@onEvent
            val world = mc.level ?: return@onEvent
            ticks++
            expire()

            pending?.let { animal ->
                if (feedPending(player, world, animal)) return@onEvent
            }

            if (!timer.passed(delay.value.toLong())) return@onEvent
            val animal = pick(player, world) ?: return@onEvent
            pending = animal
            aimTicks = 0
            aim(player, aimPoint(player, world, animal) ?: return@onEvent)
        }
    }

    override fun onDisable() = clear()

    override fun onReset(reason: ResetReason) = clear()

    private fun clear() {
        dropPending()
        ticks = 0
        lovedAt.clear()
        fedAt.clear()
        refusedAt.clear()
    }

    /** A feed whose hearts never came is a refusal; love and refusals wear off. */
    private fun expire() {
        fedAt.entries.removeIf { (id, at) ->
            val unanswered = ticks - at > CONFIRM_TICKS
            if (unanswered) refusedAt[id] = ticks
            unanswered
        }
        lovedAt.values.removeIf { ticks - it > LOVE_TICKS }
        refusedAt.values.removeIf { ticks - it > REFUSED_TICKS }
    }

    /**
     * The nearest animal to feed: an adult not in love or fed lately, in reach and sight, with food in the hotbar and a
     * partner of its kind.
     */
    private fun pick(
        player: LocalPlayer,
        world: ClientLevel,
    ): Animal? {
        val groups =
            world
                .entitiesForRendering()
                .filterIsInstance<Animal>()
                .filter { it.isAlive && it.distanceToSqr(player) <= COUNT_RADIUS * COUNT_RADIUS }
                .groupBy { it.type }

        var best: Animal? = null
        var bestDistance = Double.MAX_VALUE
        for ((_, animals) in groups) {
            if (animals.size >= maxPerType.value) continue
            val adults = animals.filter { !it.isBaby }
            // Fed but not yet answered counts as waiting too: its hearts are on their way.
            val waiting = adults.count { it.id in lovedAt || it.id in fedAt }
            val feedable =
                adults.filter {
                    it.id !in lovedAt && it.id !in fedAt && it.id !in refusedAt &&
                        findFoodSlot(player, it) != null && aimPoint(player, world, it) != null
                }
            // An odd one out is waiting for a partner; an even number are paired already, so a new pair takes two.
            if (feedable.size < if (waiting % 2 == 1) 1 else 2) continue
            for (animal in feedable) {
                val distance = animal.boundingBox.distanceToSqr(player.eyePosition)
                if (distance < bestDistance) {
                    best = animal
                    bestDistance = distance
                }
            }
        }
        return best
    }

    /** Keeps aiming at [animal] and feeds it once the rotation has arrived. True while it holds the tick. */
    private fun feedPending(
        player: LocalPlayer,
        world: Level,
        animal: Animal,
    ): Boolean {
        val point = aimPoint(player, world, animal)
        val slot = findFoodSlot(player, animal)
        if (!animal.isAlive || animal.id in lovedAt || point == null || slot == null || ++aimTicks > AIM_TIMEOUT_TICKS) {
            dropPending()
            return false
        }

        aim(player, point)
        if (!RotationManager.isSettled(this)) return true

        // Refused while your own bite or draw holds the hand: tried again next tick.
        val fed =
            InventoryManager.swapUnlessHeld(slot) {
                mc.gameMode?.interact(player, animal, EntityHitResult(animal, point), InteractionHand.MAIN_HAND)
            }
        if (!fed) return true

        fedAt[animal.id] = ticks
        dropPending()
        timer.reset()
        return true
    }

    private fun dropPending() {
        pending = null
        aimTicks = 0
        RotationManager.withdraw(this)
    }

    private fun aim(
        player: LocalPlayer,
        point: Vec3,
    ) {
        val (yaw, pitch) = RotationUtil.rotationsTo(player.eyePosition, point)
        RotationManager.submit(this, yaw, pitch)
    }

    /**
     * A visible point on [animal] within Range of the eyes: its middle, or failing that higher up, over a fence. Null
     * when there is none.
     */
    private fun aimPoint(
        player: LocalPlayer,
        world: Level,
        animal: Animal,
    ): Vec3? {
        val eye = player.eyePosition
        val box = animal.boundingBox
        val reach = range.value.toDouble()
        if (box.distanceToSqr(eye) > reach * reach) return null
        for (height in AIM_HEIGHTS) {
            val point = Vec3(box.center.x, box.minY + (box.maxY - box.minY) * height, box.center.z)
            if (point.distanceToSqr(eye) > reach * reach) continue
            val hit = world.clip(ClipContext(eye, point, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
            if (hit.type == HitResult.Type.MISS) return point
        }
        return null
    }

    private fun findFoodSlot(
        player: LocalPlayer,
        animal: Animal,
    ): Int? = (0..8).firstOrNull { animal.isFood(player.inventory.getItem(it)) }

    private companion object {
        /** Ticks to wait for the look to settle on a moving animal before giving up on it. */
        const val AIM_TIMEOUT_TICKS = 20

        /** How long hearts take to come back after a feed before it counts as refused: a second, for the round trip. */
        const val CONFIRM_TICKS = 20

        /** Vanilla's 30 seconds of love. */
        const val LOVE_TICKS = 600

        /** Vanilla's 5-minute breeding cooldown: a refused animal is left alone that long. */
        const val REFUSED_TICKS = 6000

        /** How far out Max Per Type counts animals. */
        const val COUNT_RADIUS = 16.0

        /** Where on the body to aim, as a share of its height: the middle, then higher up for over a fence or a wall. */
        val AIM_HEIGHTS = doubleArrayOf(0.5, 0.75, 0.95)
    }
}
