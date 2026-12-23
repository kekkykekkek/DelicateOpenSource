package dev.delicate.util.anticheat

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MiningMath
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** Grim's `FastBreak`, replayed on the digs we send. */
object FastBreakModel : Resettable {
    const val FLAG_BALANCE = 1000.0

    private const val DELAY_FREE_MS = 275L
    private const val DELAY_TARGET_MS = 300.0
    private const val FINISH_FREE_MS = 25.0
    private const val DECAY = 0.9
    private const val TICK_MS = 50.0

    /** Vanilla's server finishes a break at 70% progress; earlier and it waits (`hasDelayedDestroy`). */
    private const val SERVER_FINISH_PROGRESS = 0.7

    private val mc
        get() = Minecraft.getInstance()

    /** Set while measuring, so SpeedMine's multiplier stays out of the base damage. */
    @JvmField
    var measuring = false

    private var target: BlockPos? = null
    private var maxDamage = 0.0
    private var startMs = 0L
    private var lastFinishMs = 0L

    var delayBalance = 0.0
        private set
    var breakBalance = 0.0
        private set

    /** The highest damage seen on the current dig: Grim times its finish with this. */
    val sampledDamage: Double get() = maxDamage

    /** Captured before client prediction turns an instantly broken block into air. */
    private var capturedPos: BlockPos? = null
    private var capturedState: BlockState? = null

    fun capture(
        pos: BlockPos,
        state: BlockState,
    ) {
        capturedPos = pos.immutable()
        capturedState = state
    }

    fun onPacket(packet: Packet<*>) {
        when (packet) {
            is ServerboundMovePlayerPacket, is ServerboundPunchPacket -> sample()

            is ServerboundPlayerActionPacket ->
                when (packet.action) {
                    ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK -> onStart(packet.pos)
                    ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK -> onFinish()
                    else -> Unit
                }
        }
    }

    /** Grim re-reads the block's damage on movement and swing packets only, and keeps the highest; a player standing still sends just the swings. */
    private fun sample() {
        val pos = target ?: return
        val state = mc.level?.getBlockState(pos) ?: return
        // Air has no hardness and Grim divides by it: the infinite damage clears every later STOP on this block.
        maxDamage = if (state.isAir) Double.POSITIVE_INFINITY else max(maxDamage, damage(pos, state))
    }

    private fun onStart(pos: BlockPos) {
        val state = stateBeforePrediction(pos) ?: return
        if (state.isAir) return

        val now = System.currentTimeMillis()
        startMs = now - if (target == null) TICK_MS.toLong() else 0L
        target = pos.immutable()
        maxDamage = damage(pos, state)
        delayBalance = clamp(delayBalanceAt(now))
    }

    private fun onFinish() {
        if (target == null) return

        val now = System.currentTimeMillis()
        breakBalance = clamp(breakBalanceAt(now))
        lastFinishMs = now
        startMs = now
    }

    /** The delay balance a START sent at [now] would leave. */
    fun delayBalanceAt(now: Long = System.currentTimeMillis()): Double {
        val delay = now - lastFinishMs
        return if (delay >= DELAY_FREE_MS) delayBalance * DECAY else delayBalance + (DELAY_TARGET_MS - delay)
    }

    /** The break balance a FINISH sent at [now] would leave. */
    fun breakBalanceAt(now: Long = System.currentTimeMillis()): Double {
        if (maxDamage <= 0.0) return breakBalance
        val diff = predictedMs(maxDamage) - (now - startMs)
        return if (diff < FINISH_FREE_MS) breakBalance * DECAY else breakBalance + diff
    }

    /** [breakBalanceAt] once Grim has also seen [damage] on this dig: for a tool still to come into hand. */
    fun breakBalanceWith(
        damage: Double,
        now: Long,
    ): Double {
        val sampled = max(maxDamage, damage)
        if (sampled <= 0.0) return breakBalance
        val diff = predictedMs(sampled) - (now - startMs)
        return if (diff < FINISH_FREE_MS) breakBalance * DECAY else breakBalance + diff
    }

    /** Whether a FINISH sent at [now] is on time to Grim: it adds nothing to the break balance, which decays instead. */
    fun finishOnTime(now: Long = System.currentTimeMillis()): Boolean = maxDamage <= 0.0 || predictedMs(maxDamage) - (now - startMs) < FINISH_FREE_MS

    /**
     * Whether a FINISH may go out at [now]. One on time only lowers the balance, so it is always allowed; holding it
     * back would wait forever.
     *
     * The default margin of 0.85 leaves 150 ms before [FLAG_BALANCE]. Packet loss or server lag can eat into that, so
     * callers queueing many blocks should keep margin for jitter.
     */
    fun mayFinish(now: Long = System.currentTimeMillis()): Boolean = finishOnTime(now) || breakBalanceAt(now) <= FLAG_BALANCE * AntiCheatConfig.breakMargin

    /**
     * Whether a START may go out now, skipping the vanilla cooldown, and stay under [share] of the flag line. As with
     * [mayFinish], one past the free delay is always allowed.
     */
    fun mayStartNow(share: Float): Boolean {
        val now = System.currentTimeMillis()
        return now - lastFinishMs >= DELAY_FREE_MS || delayBalanceAt(now) <= FLAG_BALANCE * share
    }

    /** Whether a hand-sent START may go out now under the mining profile. */
    fun startAllowed(): Boolean = if (AntiCheatConfig.mining == AntiCheatConfig.Mining.GRIM) {
        mayStartNow(AntiCheatConfig.breakMargin)
    } else {
        System.currentTimeMillis() - lastFinishMs >= DELAY_FREE_MS
    }

    /** Fewest ticks from START to FINISH the mining profile allows for a block taking [damage] per tick. */
    fun minFinishTicks(damage: Double): Int {
        if (damage <= 0.0) return Int.MAX_VALUE

        val baseTicks = ceil(1.0 / damage).toInt()
        if (AntiCheatConfig.mining != AntiCheatConfig.Mining.GRIM) return baseTicks

        val spendable = FLAG_BALANCE * AntiCheatConfig.breakMargin - breakBalance
        if (spendable < FINISH_FREE_MS) return baseTicks

        val serverTicks = max(1, ceil(SERVER_FINISH_PROGRESS / damage).toInt() - 1)
        return max(serverTicks, baseTicks - floor(spendable / TICK_MS).toInt())
    }

    /** The speed scale that finishes a break of [state] at [pos] in [minFinishTicks]. 1 means no early finish. */
    fun speedScale(
        pos: BlockPos,
        state: BlockState,
    ): Float {
        val base = damage(pos, state)
        if (base <= 0.0 || base >= 1.0) return 1f

        val ticks = minFinishTicks(base)
        if (ticks >= ceil(1.0 / base).toInt()) return 1f

        // Progress reaches 1 on exactly `ticks` ticks.
        return (1.0 / (base * ticks) * (1.0 + 1.0e-4)).toFloat()
    }

    private fun predictedMs(damage: Double): Double = ceil(1.0 / damage) * TICK_MS

    private fun stateBeforePrediction(pos: BlockPos): BlockState? {
        if (pos == capturedPos) return capturedState
        return mc.level?.getBlockState(pos)
    }

    private fun damage(
        pos: BlockPos,
        state: BlockState,
    ): Double {
        val player = mc.player ?: return 0.0
        val level = mc.level ?: return 0.0

        // Grim times the dig with the item the server holds, which may not be the visible one, and its Efficiency
        // attribute as last synced, not the enchantment.
        val sent = InventoryManager.sentSlot()
        if (sent in 0..8 && sent != player.inventory.selectedSlot) {
            return MiningMath.progressHeld(player, level, pos, state, player.inventory.getItem(sent)).toDouble()
        }

        measuring = true
        try {
            return state.getDestroyProgress(player, level, pos).toDouble()
        } finally {
            measuring = false
        }
    }

    private fun clamp(balance: Double): Double = balance.coerceIn(-FLAG_BALANCE, FLAG_BALANCE)

    override fun onReset(reason: ResetReason) {
        target = null
        maxDamage = 0.0
        startMs = 0L
        lastFinishMs = 0L
        delayBalance = 0.0
        breakBalance = 0.0
        capturedPos = null
        capturedState = null
    }
}
