package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.mixin.accessor.FishingHookAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.Timer
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.projectile.FishingHook
import net.minecraft.world.item.FishingRodItem
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class AutoFish :
    Module(
        name = "AutoFish",
        description = "Legit automatic fishing, with the rod in either hand",
        category = Category.PLAYER,
    ) {
    val recastMin = int("Recast Min", "Shortest wait before casting again, in ms", 800, 200, 5000)
    val recastMax = int("Recast Max", "Longest wait before casting again, in ms", 1400, 400, 6000)

    val reactMin = int("React Min", "Shortest wait before reeling in a bite, in ms", 150, 50, 500)
    val reactMax = int("React Max", "Longest wait before reeling in a bite, in ms", 300, 100, 800)

    private val timer = Timer()

    private var hookTime = 0L
    private var waitingForReel = false

    private var castTime = 0L

    /** Rolled once per wait, so the delay does not collapse to the minimum. */
    private var recastDelay = 0L
    private var reactDelay = 0L

    override fun onEnable() {
        recastDelay = randomDelay(recastMin.value, recastMax.value)
        reactDelay = randomDelay(reactMin.value, reactMax.value)

        onEvent<PreTickEvent> {
            val player = mc.player ?: return@onEvent

            // The main hand wins, as it does for a right-click.
            val hand =
                when {
                    player.mainHandItem.item is FishingRodItem -> InteractionHand.MAIN_HAND
                    player.offhandItem.item is FishingRodItem -> InteractionHand.OFF_HAND
                    else -> return@onEvent
                }

            val bobber = player.fishing

            if (bobber == null) {
                if (timer.passed(recastDelay)) {
                    mc.gameMode?.useItem(player, hand)
                    timer.reset()
                    recastDelay = randomDelay(recastMin.value, recastMax.value)

                    castTime = System.currentTimeMillis() // track cast
                }

                waitingForReel = false
                return@onEvent
            }

            if (System.currentTimeMillis() - castTime < 400) return@onEvent

            if (!waitingForReel) {
                if (isBite(bobber)) {
                    hookTime = System.currentTimeMillis()
                    reactDelay = randomDelay(reactMin.value, reactMax.value)
                    waitingForReel = true
                }
            }

            if (waitingForReel) {
                if (System.currentTimeMillis() - hookTime >= reactDelay) {
                    mc.gameMode?.useItem(player, hand)
                    timer.reset()
                    recastDelay = randomDelay(recastMin.value, recastMax.value)
                    waitingForReel = false
                }
            }
        }
    }

    /** The server's bite flag, synced to the hook as entity data. */
    @Suppress("CAST_NEVER_SUCCEEDS")
    private fun isBite(bobber: FishingHook): Boolean = (bobber as FishingHookAccessor).delicateBiting()

    /** Inclusive, and tolerant of equal or inverted bounds (the sliders overlap). */
    private fun randomDelay(
        a: Int,
        b: Int,
    ): Long {
        val lo = min(a, b).toLong()
        val hi = max(a, b).toLong()
        return Random.nextLong(lo, hi + 1)
    }
}
