package dev.delicate.util.combat

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.BlockBreakingEvent
import dev.delicate.event.events.BlockUpdateEvent
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB

/**
 * The board combat modules coordinate through: blocks about to be placed or broken, crystal spots about to be used, and
 * who is defending. Every claim expires unless renewed.
 */
object CombatCoordinator : Resettable {
    private val mc
        get() = Minecraft.getInstance()

    private class Claim(
        val positions: LongOpenHashSet,
        var tick: Int,
    )

    private val reservations = HashMap<Any, Claim>()
    private val crystalClaims = HashMap<Any, Claim>()
    private val defenders = HashMap<Any, Int>()
    private val crystalHolds = HashMap<Any, Int>()
    private val openings = HashMap<Any, Claim>()

    /** A dig in progress: [progress] 0..1, [eta] ticks until it drops, and whether the finishing STOP went out. */
    class Dig(
        var progress: Float,
        var stamp: Long,
        var ours: Boolean,
        var eta: Int,
        var stopSentMs: Long,
    )

    private val digs = Long2ObjectOpenHashMap<Dig>()

    /** Bumped whenever a dig starts, finishes or is dropped, for caches keyed on pending breaks. */
    var digRevision = 0L
        private set

    fun init() {
        EventBus.on<BlockBreakingEvent> { event ->
            if (event.entityId == mc.player?.id) return@on
            val key = event.pos.asLong()
            if (event.stage in 0..9) {
                val dig = digs.get(key) ?: Dig(0f, 0L, false, Int.MAX_VALUE, 0L).also {
                    digs.put(key, it)
                    digRevision++
                }
                dig.progress = (event.stage + 1) / STAGES
                dig.stamp = System.currentTimeMillis()
                dig.ours = false
            } else if (digs.remove(key) != null) {
                digRevision++
            }
        }
        EventBus.on<BlockUpdateEvent> { event ->
            if (event.state.isAir && digs.remove(event.pos.asLong()) != null) digRevision++
        }
    }

    private fun now(): Int = mc.player?.tickCount ?: 0

    /** Renewed this tick or last; a stamp from before a respawn, or never set, is not. */
    private fun live(tick: Int): Boolean = now() - tick in 0..1

    /** Claims [positions] as blocks [owner] is about to fill. Renew every tick. */
    fun reserve(
        owner: Any,
        positions: Collection<BlockPos>,
    ) = claim(reservations, owner, positions)

    private fun claim(
        map: HashMap<Any, Claim>,
        owner: Any,
        positions: Collection<BlockPos>,
    ) {
        val claim = map.getOrPut(owner) { Claim(LongOpenHashSet(), now()) }
        claim.positions.clear()
        for (pos in positions) claim.positions.add(pos.asLong())
        claim.tick = now()
    }

    fun release(owner: Any) {
        reservations.remove(owner)
        crystalClaims.remove(owner)
        defenders.remove(owner)
        crystalHolds.remove(owner)
        openings.remove(owner)
    }

    /** [owner] is mining [pos] out of the floor for Base Place to put obsidian in (AutoCity's Terrain). Renew every tick. */
    fun opening(
        owner: Any,
        pos: BlockPos,
    ) = claim(openings, owner, listOf(pos))

    /** Whether a floor block is being mined out for Base Place, renewed this tick or last, by anyone but [except]. */
    fun openingPending(except: Any? = null): Boolean = openings.any { (owner, claim) -> owner !== except && live(claim.tick) }

    /** Whether a crystal is about to use [pos]; a block placed there would block it. */
    fun isCrystalSpace(pos: BlockPos): Boolean = claimed(crystalClaims, pos.asLong())

    /** [owner] is setting up a crystal that any other hit or blast nearby would spoil. Renew every tick. */
    fun holdCrystals(owner: Any) {
        crystalHolds[owner] = now()
    }

    /** Whether someone asked crystal modules to hold off with [holdCrystals]. */
    fun crystalsHeld(): Boolean = crystalHolds.values.any { live(it) }

    private fun claimed(
        map: HashMap<Any, Claim>,
        key: Long,
    ): Boolean {
        for (claim in map.values) if (live(claim.tick) && claim.positions.contains(key)) return true
        return false
    }

    /** [owner] has a placement to make this tick that keeps the player alive. */
    fun defend(owner: Any) {
        defenders[owner] = now()
    }

    /** Whether some module said [defend] this tick or last. */
    fun defending(): Boolean = defenders.values.any { live(it) }

    /** Our own dig on [pos], [progress] of the way, dropping in [eta] ticks. Renew every tick. */
    fun mining(
        pos: BlockPos,
        progress: Float,
        eta: Int = Int.MAX_VALUE,
    ) {
        val key = pos.asLong()
        val dig = digs.get(key) ?: Dig(0f, 0L, true, eta, 0L).also {
            digs.put(key, it)
            digRevision++
        }
        dig.progress = progress
        dig.stamp = System.currentTimeMillis()
        dig.ours = true
        dig.eta = eta
    }

    /** The finishing STOP for [pos] has gone out: the server removes the block before our next packet. */
    fun breakSent(pos: BlockPos) {
        val key = pos.asLong()
        val dig = digs.get(key) ?: Dig(1f, 0L, true, 0, 0L).also { digs.put(key, it) }
        dig.progress = 1f
        dig.eta = 0
        dig.ours = true
        dig.stamp = System.currentTimeMillis()
        dig.stopSentMs = dig.stamp
        digRevision++
    }

    /** A block we broke at [pos] is back and our dig still points at it: it is a live dig again until its next STOP. */
    fun rearm(pos: BlockPos) {
        val dig = digs.get(pos.asLong()) ?: return
        if (dig.stopSentMs == 0L) return
        dig.stopSentMs = 0L
        dig.stamp = System.currentTimeMillis()
        digRevision++
    }

    /** Whether one of our own digs is under way with its STOP not yet sent: a START anywhere would restart its timing. */
    fun ownDigActive(): Boolean {
        val now = System.currentTimeMillis()
        for (dig in digs.values) {
            if (dig.ours && dig.stopSentMs == 0L && now - dig.stamp <= OUR_DIG_MEMORY_MS) return true
        }
        return false
    }

    fun stopMining(pos: BlockPos) {
        val dig = digs.get(pos.asLong()) ?: return
        if (dig.ours && dig.stopSentMs == 0L) {
            digs.remove(pos.asLong())
            digRevision++
        }
    }

    /** The blocks of [ownDigActive], whoever is digging them for us. */
    fun ownDigs(out: MutableCollection<BlockPos>) {
        out.clear()
        val now = System.currentTimeMillis()
        val iterator = digs.long2ObjectEntrySet().fastIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val dig = entry.value
            if (dig.ours && dig.stopSentMs == 0L && now - dig.stamp <= OUR_DIG_MEMORY_MS) out.add(BlockPos.of(entry.longKey))
        }
    }

    /** How far someone else's dig on [pos] has got (0..1), or 0 when nobody is mining it. */
    fun theirDigProgress(pos: BlockPos): Float {
        val dig = digs.get(pos.asLong()) ?: return 0f
        if (dig.ours || System.currentTimeMillis() - dig.stamp > THEIR_DIG_MEMORY_MS) return 0f
        return dig.progress
    }

    /** 0..1: how sure it is that [pos] is about to become air. */
    fun breakExpected(pos: BlockPos): Float = breakExpected(pos.asLong())

    /** [breakExpected] for a packed position. */
    fun breakExpected(key: Long): Float {
        val dig = digs.get(key) ?: return 0f
        val age = System.currentTimeMillis() - dig.stamp
        if (dig.ours) {
            if (dig.stopSentMs != 0L) return if (age <= STOP_TRUST_MS) STOP_CONFIDENCE else 0f
            return if (age <= OUR_DIG_MEMORY_MS) dig.progress * OURS_CONFIDENCE else 0f
        }
        return if (age <= THEIR_DIG_MEMORY_MS) dig.progress * THEIRS_CONFIDENCE else 0f
    }

    /** Our blocks whose finishing STOP has gone out: still standing to us, already air to whatever we send next. */
    fun stopped(out: MutableCollection<BlockPos>) {
        out.clear()
        val now = System.currentTimeMillis()
        // The air comes back within a round trip; a block still standing after that refused the STOP.
        val trust = minOf(STOP_TRUST_MS, NetworkModel.rttMs().toLong() + STOP_SLACK_MS)
        val iterator = digs.long2ObjectEntrySet().fastIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val dig = entry.value
            if (dig.ours && dig.stopSentMs != 0L && now - dig.stopSentMs <= trust) out.add(BlockPos.of(entry.longKey))
        }
    }

    /** Blocks being mined at least [threshold] of the way, ours or anyone's, still fresh. */
    fun breakingSoon(
        threshold: Float,
        out: MutableCollection<BlockPos>,
    ) {
        out.clear()
        val now = System.currentTimeMillis()
        val iterator = digs.long2ObjectEntrySet().fastIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val dig = entry.value
            val memory =
                when {
                    dig.stopSentMs != 0L -> STOP_TRUST_MS
                    dig.ours -> OUR_DIG_MEMORY_MS
                    else -> THEIR_DIG_MEMORY_MS
                }
            if (now - dig.stamp > memory) {
                iterator.remove()
                digRevision++
                continue
            }
            if (dig.progress >= threshold) out.add(BlockPos.of(entry.longKey))
        }
    }

    override fun onReset(reason: ResetReason) {
        reservations.clear()
        crystalClaims.clear()
        defenders.clear()
        crystalHolds.clear()
        openings.clear()
        digs.clear()
    }

    private const val STAGES = 10f
    private const val OUR_DIG_MEMORY_MS = 200L
    private const val THEIR_DIG_MEMORY_MS = 3000L

    /** A STOP we sent is trusted this long; after that the block update should have arrived. */
    private const val STOP_TRUST_MS = 1200L
    private const val STOP_SLACK_MS = 150L
    private const val STOP_CONFIDENCE = 0.9f
    private const val OURS_CONFIDENCE = 0.85f
    private const val THEIRS_CONFIDENCE = 0.6f
}
