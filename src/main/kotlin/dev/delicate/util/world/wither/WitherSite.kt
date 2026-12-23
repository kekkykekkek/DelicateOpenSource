package dev.delicate.util.world.wither

import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.random.Random

/** Finds where to build the next wither around you, the way Priority and Orientation ask. */
object WitherSite {
    enum class Priority(
        val label: String,
    ) {
        CROSSHAIR("Crosshair"),
        FURTHEST("Furthest"),
        CLOSEST("Closest"),
        RANDOM("Random"),
        ;

        companion object {
            val labels = entries.map { it.label }

            fun of(label: String): Priority = entries.firstOrNull { it.label == label } ?: CROSSHAIR
        }
    }

    enum class Orientation(
        val label: String,
    ) {
        ANY("Any"),
        UPRIGHT("Upright"),
        FLAT("Flat"),
        ;

        companion object {
            val labels = entries.map { it.label }

            fun of(label: String): Orientation = entries.firstOrNull { it.label == label } ?: ANY
        }
    }

    class Found(
        val layout: WitherLayout,
        val plan: WitherPlan,
    )

    class Result(
        val found: Found?,
        /** Why there was no spot. */
        val fail: WitherFail?,
        /** A better spot was only ruled out because AutoNameTag couldn't reach the wither there. */
        val tagLimited: Boolean,
        /** Spots were passed over because a wither nearby is about to break out. */
        val blasted: Boolean,
    )

    private class Scored(
        val found: Found,
        val bucket: Int,
        val air: Int,
        val rank: Int,
        val key: Double,
    ) {
        fun beats(other: Scored): Boolean = when {
            bucket != other.bucket -> bucket < other.bucket
            air != other.air -> air < other.air
            rank != other.rank -> rank < other.rank
            else -> key < other.key
        }
    }

    /**
     * The best spot within [WitherRules.range] of your eyes, skipping [skip] and anywhere [blastRadius] from one of
     * [avoid]. Spots are ranked in whole-block steps of the Priority's distance, then by fewest mid-air clicks, then
     * upright over flat.
     */
    fun find(
        level: Level,
        player: LocalPlayer,
        rules: WitherRules,
        priority: Priority,
        orientation: Orientation,
        random: Random,
        skip: Set<WitherLayout>,
        avoid: List<Vec3>,
        blastRadius: Double,
    ): Result {
        val eye = player.eyePosition
        val aim = if (priority == Priority.CROSSHAIR) aimPoint(level, player, rules.range) else eye
        val shapes =
            when (orientation) {
                Orientation.UPRIGHT -> WitherLayout.UPRIGHT
                Orientation.FLAT -> WitherLayout.FLAT
                Orientation.ANY -> WitherLayout.UPRIGHT + WitherLayout.FLAT
            }

        // The base is never more than this past the farthest cell, so nothing beyond it can fit.
        val limit = rules.range + SPREAD
        val radius = ceil(limit).toInt()
        val centre = BlockPos.containing(eye)
        val blastSq = blastRadius * blastRadius
        var blasted = false
        val bases = ArrayList<Pair<BlockPos, Double>>()
        for (dx in -radius..radius) {
            for (dy in -radius..radius) {
                for (dz in -radius..radius) {
                    val pos = centre.offset(dx, dy, dz)
                    val anchor = Vec3.atCenterOf(pos)
                    if (anchor.distanceToSqr(eye) > limit * limit) continue

                    val state = rules.state(pos)
                    if (!state.canBeReplaced() && !WitherPlanner.isBody(state)) continue
                    if (avoid.any { it.distanceToSqr(anchor) < blastSq }) {
                        blasted = true
                        continue
                    }

                    val key =
                        when (priority) {
                            Priority.CROSSHAIR -> anchor.distanceTo(aim)
                            Priority.CLOSEST -> anchor.distanceTo(eye)
                            Priority.FURTHEST -> limit - anchor.distanceTo(eye)
                            Priority.RANDOM -> 0.0
                        }
                    bases.add(pos to key)
                }
            }
        }
        if (priority == Priority.RANDOM) bases.shuffle(random) else bases.sortBy { it.second }

        var best: Scored? = null
        var tagBest: Scored? = null
        var fail: WitherFail? = null
        // Why the spots nearest what was asked failed: the hint that speaks to where you aimed, not to the far side of the sky.
        var nearFail: WitherFail? = null
        var picks = 0
        for ((index, entry) in bases.withIndex()) {
            val (pos, key) = entry
            val bucket = floor(key).toInt()
            if (best != null && bucket > best.bucket) break

            for ((up, row) in shapes) {
                val layout = WitherLayout(pos, up, row)
                if (layout in skip) continue

                val outcome = WitherPlanner.plan(level, player, layout, rules)
                val plan = outcome.plan
                val why = outcome.fail
                if (why != null && (fail == null || why.ordinal > fail.ordinal)) fail = why
                if (why != null && index < NEAR_BASES && (nearFail == null || why.ordinal > nearFail.ordinal)) nearFail = why
                if (plan == null) continue

                val scored = Scored(Found(layout, plan), bucket, plan.airClicks, if (layout.upright) 0 else 1, key)
                if (why == WitherFail.TAG) {
                    if (tagBest == null || scored.beats(tagBest)) tagBest = scored
                    continue
                }
                if (best == null || scored.beats(best)) best = scored
                picks++
            }
            if (priority == Priority.RANDOM && picks >= RANDOM_PICKS) break
        }

        val chosen = best
        val tagLimited = tagBest != null && (chosen == null || tagBest.beats(chosen))
        return Result(chosen?.found, if (chosen == null) nearFail ?: fail else null, tagLimited, blasted)
    }

    /**
     * Where the crosshair points: the block it meets within [reach], else the end of the look. Uses the camera's own
     * look, since a module may be holding the head elsewhere.
     */
    fun aimPoint(
        level: Level,
        player: LocalPlayer,
        reach: Double,
    ): Vec3 {
        val eye = player.eyePosition
        val look = dev.delicate.util.rotation.viewVector(RotationManager.cameraPitch(player), RotationManager.cameraYaw(player))
        val end = eye.add(look.scale(reach))
        val hit = level.clip(ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
        return if (hit.type == HitResult.Type.BLOCK) hit.location else end
    }

    /** The furthest a click reaches: your reach (Reach widens it), but never past what a server takes, its own reach and a block more. */
    fun clickReach(player: LocalPlayer): Double {
        val server = player.getAttributeValue(Attributes.BLOCK_INTERACTION_RANGE) + SERVER_SLACK
        return minOf(player.blockInteractionRange(), server) - REACH_MARGIN
    }

    /** Where the withers about to break out within [radius] of you are (their eyes, where they blow up). */
    fun blasts(
        level: Level,
        player: LocalPlayer,
        radius: Double,
        soonTicks: Int,
    ): List<Vec3> = level
        .getEntitiesOfClass(WitherBoss::class.java, player.boundingBox.inflate(radius)) { it.isAlive && it.invulnerableTicks in 1 until soonTicks }
        .map { it.eyePosition }

    /** The last words of "No room for a wither", from why the best spot failed. */
    fun noRoomHint(
        fail: WitherFail?,
        ncp: Boolean,
        airPlaceOn: Boolean,
        airAvailable: Boolean,
        uprightOnly: Boolean,
    ): String = when (fail) {
        WitherFail.SUPPORT -> {
            when {
                ncp -> "Nothing goes in mid-air while the AntiCheat module's NoCheatPlus is on."
                !airPlaceOn && uprightOnly -> "Turn on AirPlace to build in mid-air, or set Orientation to Any."
                !airPlaceOn -> "Turn on AirPlace to build in mid-air."
                !airAvailable && uprightOnly -> "The server takes back blocks placed in mid-air, so it needs something to build against, or set Orientation to Any."
                !airAvailable -> "The server takes back blocks placed in mid-air, so it needs something to build against."
                else -> "It needs something to build against here."
            }
        }

        WitherFail.GAP -> {
            val what = "Grass, flowers, snow or water beside the bottom block stop the wither"
            if (!airPlaceOn && !ncp) "$what. Clear them, or turn on AirPlace to build above them." else "$what, so clear them."
        }

        WitherFail.FACE -> if (uprightOnly) "Stand higher, or set Orientation to Any." else "Stand higher so it can click the tops of the blocks."

        WitherFail.TAG -> "AutoNameTag can't reach that far. Raise its Range, or switch it off."

        WitherFail.REACH -> "Move closer to open ground."

        WitherFail.SPACE, null -> "It needs a clear 3 by 3 space with plain air on both sides of the bottom block."
    }

    /** How far a wither's cells reach from its base: one to the side and two along. */
    private const val SPREAD = 2.3

    /** A server takes a click on a block up to its reach and one block more. */
    private const val SERVER_SLACK = 1.0

    /** A click's aim point stays this far inside the reach (Grim `RotationPlace`). */
    private const val REACH_MARGIN = 0.05

    /** Random takes the cheapest of this many open spots. */
    private const val RANDOM_PICKS = 8

    /** Spots, nearest what was asked first, whose failure gives the hint when none is found. */
    private const val NEAR_BASES = 3
}
