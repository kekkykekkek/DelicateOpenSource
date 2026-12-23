package dev.delicate.util.player

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level

/** What a server makes of blocks clicked into mid-air, tried one at a time until it shows whether it keeps them. */
class AirTrial {
    private class Sent(
        val click: AirClick,
        val tick: Int,
        /** Whether the client showed the block: then the answer is it taken back, else it arriving at all. */
        val shown: Boolean,
    )

    /** Cells clicked into mid-air, until the server's answer is clear. */
    private val pending = HashMap<BlockPos, Sent>()

    /**
     * When each cell was last clicked into mid-air. A second click before the server answers would land on the first
     * block and place beside it.
     */
    private val clicked = HashMap<BlockPos, Int>()

    /** What this server made of each way of clicking into mid-air: true keeps the blocks, false takes them back. Kept until you leave it. */
    private val verdicts = HashMap<AirClick, Boolean>()

    /** Mid-air blocks this server took back in a row, per way of clicking. */
    private val refusals = HashMap<AirClick, Int>()

    /** How to click into mid-air, [direct] or by swapping hands; null when not [enabled] or this server has refused that way. */
    fun click(
        enabled: Boolean,
        direct: Boolean,
    ): AirClick? {
        if (!enabled) return null

        val click = if (direct) AirClick.DIRECT else AirClick.SWAP
        return click.takeIf { verdicts[it] != false }
    }

    /** [preferred], or the other way once this server has refused it; null when it has refused both. */
    fun usable(preferred: AirClick): AirClick? {
        val other = if (preferred == AirClick.SWAP) AirClick.DIRECT else AirClick.SWAP
        return click(true, preferred == AirClick.DIRECT) ?: click(true, other == AirClick.DIRECT)
    }

    /** Whether this server has shown what it makes of [click]. */
    fun answered(click: AirClick): Boolean = verdicts[click] != null

    /** Whether this server has kept a block clicked into mid-air with [click]. */
    fun kept(click: AirClick): Boolean = verdicts[click] == true

    /** A mid-air block sent to a server that hasn't yet shown whether it keeps them. */
    fun onTrial(): Boolean = pending.values.any { verdicts[it.click] == null }

    /** Whether [pos] may be clicked into mid-air with [click] now. */
    fun mayClick(
        pos: BlockPos,
        click: AirClick,
        player: LocalPlayer,
    ): Boolean {
        // One block at a time until the server shows it keeps them.
        if (verdicts[click] == null && pending.isNotEmpty()) return false

        // Clicked a moment ago: wait for the server's answer before clicking there again.
        val clickedAt = clicked[pos]
        return clickedAt == null || player.tickCount - clickedAt > answerTicks(player)
    }

    /**
     * A block clicked into [pos] at [tick]; [shown] when the client shows it there. Blocks it doesn't predict, such as
     * falling ones, show nothing until the server's own block arrives.
     */
    fun sent(
        pos: BlockPos,
        click: AirClick,
        tick: Int,
        shown: Boolean,
    ) {
        clicked[pos] = tick
        pending[pos] = Sent(click, tick, shown)
    }

    /** Digging a block out isn't the server taking it back. */
    fun dug(pos: BlockPos) {
        pending.remove(pos)
    }

    /**
     * Reads the server's answer to blocks sent into mid-air: one taken back is a refusal, one still there after the
     * click is acknowledged is a yes. A server that never acknowledges gets a second. [refused] hears each way of
     * clicking that is given up on.
     */
    fun judge(
        level: Level,
        player: LocalPlayer,
        refused: (AirClick) -> Unit,
    ) {
        clicked.values.removeIf { player.tickCount - it > answerTicks(player) }
        if (pending.isEmpty()) return

        // A round trip at your ping, and a second to spare.
        val settle = SETTLE + 2 * pingTicks(player)

        val entries = pending.entries.iterator()
        while (entries.hasNext()) {
            val (pos, sent) = entries.next()
            val taken = level.getBlockState(pos).canBeReplaced()
            val due = player.tickCount - sent.tick >= settle
            if (sent.shown) {
                val answered = player.tickCount > sent.tick && !BlockPlacer.awaitingServer(pos)
                if (!taken && !answered && !due) continue
            } else if (taken && !due) {
                continue
            }
            entries.remove()

            if (!taken) {
                verdicts.putIfAbsent(sent.click, true)
                refusals.remove(sent.click)
                continue
            }

            val count = (refusals[sent.click] ?: 0) + 1
            refusals[sent.click] = count
            if (count >= REFUSALS && verdicts[sent.click] != false) {
                verdicts[sent.click] = false
                refused(sent.click)
            }
        }
    }

    /** The job's cells, forgotten when it ends. */
    fun forgetCells() {
        pending.clear()
        clicked.clear()
    }

    /** What this server allowed, forgotten on leaving it: the next one hasn't said yet. */
    fun forgetServer() {
        verdicts.clear()
        refusals.clear()
    }

    companion object {
        /** Mid-air blocks taken back in a row before it stops placing in mid-air on this server. */
        private const val REFUSALS = 2

        /** Ticks a mid-air block has to stay, on top of the round trip, to count as kept. */
        private const val SETTLE = 20

        /** Ticks, on top of the round trip, before a mid-air cell is clicked again. */
        private const val ANSWER_SPARE = 4

        fun pingTicks(player: LocalPlayer): Int = (Minecraft.getInstance().connection?.getPlayerInfo(player.uuid)?.latency ?: 0) / 50

        /** Ticks for a click to reach the server and its answer to come back, with a little to spare. */
        private fun answerTicks(player: LocalPlayer): Int = ANSWER_SPARE + 2 * pingTicks(player)
    }
}
