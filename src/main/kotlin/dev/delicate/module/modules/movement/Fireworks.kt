package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.mixin.accessor.FireworkRocketAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.player.ElytraHelper
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.projectile.FireworkRocketEntity
import net.minecraft.world.item.Items

/** Keeps hand-used rockets from going to waste, and can fire them for you while you glide by hand. */
class Fireworks :
    Module(
        name = "Fireworks",
        description = "Keeps rockets from being wasted, launches the glider with one, and keeps one going while you glide",
        category = Category.MOVEMENT,
    ) {
    private val antiWaste =
        bool(
            "Anti Waste",
            "While gliding, right-clicking a block with a rocket fires it as a boost instead of setting it off from the block",
            true,
        )
    private val oneAtATime =
        bool("One At A Time", "While gliding, ignore a rocket you use while the last one is still boosting you", true)
    private val fastLaunch =
        bool("Fast Launch", "Use a rocket in mid-air with an elytra on and the glider opens first, then the rocket fires", true)
    private val autoLaunch =
        bool("Auto Launch", "While you glide by hand, fire the next rocket when the last one burns out. ElytraFly fires its own", false)
    private val launchDelay =
        float("Launch Delay", "Seconds to coast between rockets. 0 fires as one ends", 0f, 0f, 10f).visibleWhen { autoLaunch.value }
    private val onlyFirst =
        bool("Only First", "Fire one rocket per takeoff, then glide on your own", false).visibleWhen { autoLaunch.value }

    private val takeoff = ElytraHelper.Takeoff()
    private var pendingHand: InteractionHand? = null
    private var pendingTicks = 0
    private var boostedAt = 0L
    private var launchedThisFlight = false

    override fun onEnable() {
        reset()
        onEvent<MovementInputEvent> { event -> mc.player?.let { takeoff.onInput(event, it) } }
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            tickLaunch(player)
            tickAuto(player)
        }
    }

    override fun onDisable() = reset()

    private fun reset() {
        takeoff.cancel()
        pendingHand = null
        boostedAt = 0L
        launchedThisFlight = false
    }

    /** Fast Launch: the held-back rocket goes off once the glider is open. */
    private fun tickLaunch(player: LocalPlayer) {
        val hand = pendingHand ?: return
        if (player.isFallFlying) {
            pendingHand = null
            if (player.getItemInHand(hand).`is`(Items.FIREWORK_ROCKET)) mc.gameMode?.useItem(player, hand)
            return
        }
        if (++pendingTicks > LAUNCH_TIMEOUT_TICKS || player.onGround()) {
            pendingHand = null
            takeoff.cancel()
        }
    }

    /** Auto Launch: a rocket at takeoff, then another whenever the last has burnt out and the coast is over. */
    private fun tickAuto(player: LocalPlayer) {
        if (!player.isFallFlying) {
            launchedThisFlight = false
            boostedAt = 0L
            return
        }
        if (!autoLaunch.value || ModuleManager.get<ElytraFly>()?.enabled == true) return
        val now = System.currentTimeMillis()
        if (boosted(player)) {
            boostedAt = now
            return
        }
        if (onlyFirst.value && launchedThisFlight) return
        // A fired rocket takes a tick or two to come back from the server; never double up meanwhile.
        if (boostedAt != 0L && now - boostedAt < maxOf((launchDelay.value * MILLIS).toLong(), SPAWN_GRACE_MS)) return
        if (ElytraHelper.useRocket(player, preferOffhand = true, silent = true)) {
            launchedThisFlight = true
            boostedAt = now
        }
    }

    /** Whether the player's own right-click on a block with [hand] should be passed over, so the rocket is used as an item. */
    fun skipsBlock(
        player: LocalPlayer,
        hand: InteractionHand,
    ): Boolean = enabled && antiWaste.value && player.isFallFlying && player.getItemInHand(hand).`is`(Items.FIREWORK_ROCKET)

    /** Whether the player's own use of [hand] is held back: for Fast Launch, or because a rocket is already boosting them. */
    fun holdsBack(
        player: LocalPlayer,
        hand: InteractionHand,
    ): Boolean {
        if (!enabled || !player.getItemInHand(hand).`is`(Items.FIREWORK_ROCKET)) return false
        if (fastLaunch.value && !player.isFallFlying && !player.onGround() && ElytraHelper.isWearing(player) && ElytraHelper.canDeploy(player)) {
            pendingHand = hand
            pendingTicks = 0
            takeoff.request()
            return true
        }
        if (!oneAtATime.value || !player.isFallFlying) return false
        return boosted(player)
    }

    private fun boosted(player: LocalPlayer): Boolean = player
        .level()
        .getEntitiesOfClass(FireworkRocketEntity::class.java, player.boundingBox.inflate(ROCKET_SEARCH))
        .any {
            @Suppress("CAST_NEVER_SUCCEEDS")
            it.isAlive && (it as FireworkRocketAccessor).getAttachedToEntity() === player
        }

    private companion object {
        /** An attached rocket sits on the player; this only has to find it. */
        const val ROCKET_SEARCH = 3.0
        const val LAUNCH_TIMEOUT_TICKS = 10
        const val SPAWN_GRACE_MS = 500L
        const val MILLIS = 1000f
    }
}
