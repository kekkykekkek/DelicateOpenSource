package dev.delicate.util.world.wither

import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.ClickAcks
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB

/**
 * One wither being built: where it goes, the clicks sent for it, and the server's answer to its last skull. [resumed]
 * when it picks up one left unfinished.
 */
class WitherJob(
    val layout: WitherLayout,
    val resumed: Boolean = false,
) {
    /** A click on a cell: its number, to match the server's answer, and the tick it went. */
    class Sent(
        val click: Int,
        val tick: Int,
    )

    /** The last click on each cell, how many there were, and which went into mid-air. */
    val sent = HashMap<BlockPos, Sent>()
    val attempts = HashMap<BlockPos, Int>()
    val airCells = HashSet<BlockPos>()

    /** The skull that calls the wither, the number of its click, and the stage tick the server answered it on (-1 until then). */
    var finalCell: BlockPos? = null
    var finalClick = 0
    var answeredAt = -1

    /** Withers already about when the last skull went on, so one of them isn't taken for the new one. */
    val known = HashSet<Int>()

    /** Notes the withers about now, as the last skull goes on. */
    fun noteWithers(level: Level) {
        known.clear()
        level.getEntitiesOfClass(WitherBoss::class.java, AABB(layout.base).inflate(KNOWN_RADIUS)).forEach { known.add(it.id) }
    }

    /** A wither just called up at the base: alive, still in its invulnerable spell, and not one of [known]. */
    fun newWither(level: Level): WitherBoss? = level
        .getEntitiesOfClass(WitherBoss::class.java, AABB(layout.base).inflate(SPAWN_SEARCH)) { it.isAlive && it.invulnerableTicks > 0 && it.id !in known }
        .firstOrNull()

    /** A click the server still hasn't answered more than [limit] ticks after it went, at [tick]. */
    fun lostAnswer(
        level: Level,
        tick: Int,
        limit: Int,
    ): Boolean = sent.values.any { !ClickAcks.answered(level, it.click) && tick - it.tick > limit }

    /** A click on [pos] the server hasn't answered yet. */
    fun inFlight(
        level: Level,
        pos: BlockPos,
    ): Boolean {
        val click = sent[pos] ?: return false
        return !ClickAcks.answered(level, click.click)
    }

    /** The server has [pos] as the layout wants it: answered, and the client shows it. */
    fun confirmed(
        level: Level,
        pos: BlockPos,
    ): Boolean = !inFlight(level, pos) && !BlockPlacer.awaitingServer(pos) && WitherPlanner.holds(layout, pos, level.getBlockState(pos))

    /** Whether one of ours stands in [pos]. */
    fun ours(
        level: Level,
        pos: BlockPos,
    ): Boolean = (resumed || pos in sent) && WitherPlanner.holds(layout, pos, level.getBlockState(pos))

    /** Whether [cell] is the last skull to go on: the other two are on or on their way. */
    fun finalSkull(
        level: Level,
        cell: BlockPos,
    ): Boolean = layout.heads.all { it == cell || WitherPlanner.isHead(level.getBlockState(it)) || inFlight(level, it) }

    /**
     * Whether [step] may go now: its cell not already on its way, a skull only once the body stands (a [probing] one
     * aside), the last skull only after every other block, and whatever it goes against confirmed.
     */
    fun ready(
        level: Level,
        step: WitherStep,
        probing: Boolean,
    ): Boolean {
        val cell = step.cell
        if (inFlight(level, cell)) return false
        if (!probing && layout.isHead(cell)) {
            if (!layout.body.all { confirmed(level, it) }) return false
            if (finalSkull(level, cell) && !layout.heads.all { it == cell || confirmed(level, it) }) return false
        }

        val support = step.support ?: return true
        if (support in layout.cells) return confirmed(level, support)
        return !BlockPlacer.awaitingServer(support) && WitherPlanner.isSolid(level.getBlockState(support))
    }

    /** A click on [cell] numbered [click] went at [tick], into mid-air when [air]. */
    fun record(
        cell: BlockPos,
        click: Int,
        tick: Int,
        air: Boolean,
    ) {
        sent[cell] = Sent(click, tick)
        attempts[cell] = (attempts[cell] ?: 0) + 1
        if (air) airCells.add(cell)
    }

    private companion object {
        /** How far from the base a new wither is looked for, and how far off withers already there are noted. */
        const val SPAWN_SEARCH = 2.0
        const val KNOWN_RADIUS = 8.0
    }
}
