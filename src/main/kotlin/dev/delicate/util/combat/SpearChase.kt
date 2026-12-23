package dev.delicate.util.combat

import dev.delicate.util.player.FlightClearance
import dev.delicate.util.player.FlightRoute
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.Direction
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Flies a spear charge's passes at a target when the glide can be given any velocity (ElytraFly Control or Packet). A
 * charge hits along the look for its closing speed, and the same target only once in 10 ticks, even when that contact
 * was too slow to hurt.
 *
 * With a speed edge it gets in front of the target and comes back head-on, where both speeds add up. Without one it
 * holds over an airborne target and dives on it (see [hover]), learning the lead its dives need. Strikes from behind
 * and above fly at full speed on both axes (see [strikeMove]). Between passes the look stays off the target, so a weak
 * contact doesn't spend the cooldown.
 *
 * Every move goes through [FlightClearance]; a target behind something large is reached by a [FlightRoute]. Faster
 * approaches with ElytraFly's Ramp brake near the target (see [approachSpeed]).
 */
class SpearChase {
    /** On the last stretch of a run: it holds, and the look stays on the target, as the server's ray takes the yaw a tick late. */
    private var striking = false
    private var lastReady = 0

    /** Last tick's look was on the target, so this tick's ray already takes its yaw. */
    private var lookedAt = false

    private val clearance = FlightClearance()
    private val route = FlightRoute(avoidLiquids = false)

    /** Ticks in a row the look-ahead has found the way blocked to a target out of sight. */
    private var stuckTicks = 0

    /** Where the target has been (its server position, one a tick, newest last), to follow it through a gap. */
    private val trail = ArrayDeque<Vec3>()

    /** Following it out of sight, its trail first and a route after, until it is in sight again. */
    private var following = false

    /** Ticks (calls of [pass]) since a run last went through the target, into the spear's dead zone, with no contact counting. */
    private var sincePass = NEVER

    /** Ticks into the dive under way from over the target (see [hover]), or -1. */
    private var diveTick = -1

    /**
     * The lead (ticks) added to a dive's aim, learned from the dives that met this target. Resets with each target, as
     * one learned on another could hold the hover too far ahead for any dive to start.
     */
    private var leadBias = 0.0

    /**
     * This tick's lead added to the aim; the last dive's, the tick it ended, whether it met the target, and how many dives
     * in a row have missed.
     */
    private var bias = 0.0
    private var diveBias = 0.0
    private var diveEnd = Int.MIN_VALUE / 2
    private var diveMet = true
    private var misses = 0

    /** The ticks of the latest dives and the lead each aimed with, to tell which dive the word of a contact is about. */
    private class Dived(
        val tick: Int,
        val serial: Int,
        val bias: Double,
    )

    private val dived = ArrayDeque<Dived>()
    private var diveSerial = 0

    fun reset() {
        striking = false
        lastReady = 0
        lookedAt = false
        clearance.reset()
        route.reset()
        stuckTicks = 0
        trail.clear()
        following = false
        sincePass = NEVER
        diveTick = -1
        bias = 0.0
        leadBias = 0.0
        diveMet = true
        misses = 0
        dived.clear()
    }

    /**
     * This tick's [move], and where to look: null for the target, else a direction that keeps the look off it.
     * [hovering]: holding over the target between dives. [leadBias]: ticks to add to the aim's lead.
     */
    class Plan(
        val move: Vec3,
        val look: Vec3?,
        val hovering: Boolean = false,
        val leadBias: Double = 0.0,
    )

    /**
     * [readyIn] is how many ticks until a contact can count again; [topSpeed] and [vertical] are the glide's top speeds
     * now, and [cruise] the one without a Ramp; [eyeHeight] is the one the server tests the charge from; [rttTicks] is
     * the round trip in ticks. [worth] is the damage of a contact at a closing speed (blocks a tick), after armour and
     * capped at the target's health.
     */
    fun pass(
        player: LocalPlayer,
        target: LivingEntity,
        aim: SpearAim,
        lead: Double,
        readyIn: Int,
        topSpeed: Double,
        vertical: Double,
        cruise: Double,
        eyeHeight: Double,
        rttTicks: Int,
        worth: (Double) -> Double,
    ): Plan {
        val half = target.bbHeight / 2.0
        bias = 0.0
        val eye = player.position().add(0.0, eyeHeight, 0.0)
        // On foot, the spot the target stands in and the air over it are open, so a dive's last stretch may pass close
        // to whatever is beside it. Not under a roof.
        val cells = FlightClearance.LevelCells(player.level())
        val feetThere = aim.predict(0.0)
        val onFoot = !target.isFallFlying && GroundDive.standsOnGround(cells, feetThere, target.bbWidth.toDouble())
        val roofed = onFoot && GroundDive.covered(cells, feetThere, target.bbWidth.toDouble(), target.bbHeight.toDouble())
        val closeIn = if (onFoot && !roofed) CLOSE_IN else 0.0

        // In the air, read its course as the aim does (see [SpearAim.aimPoint]). Led along a straight line, a target
        // flying tight circles is met several blocks outside its turn.
        fun at(ticks: Double): Vec3 = if (onFoot) aim.predict(ticks) else aim.aimPoint(ticks)

        // On foot it keeps to the ground: extrapolating a jump would put it far above or below, and a dive at a point
        // underground pulls up early.
        val drift = if (onFoot) aim.velocity.multiply(1.0, 0.0, 1.0) else at(lead + 1).subtract(at(lead))
        val center = (if (onFoot) aim.predict(lead).with(Direction.Axis.Y, feetThere.y) else at(lead)).add(0.0, half, 0.0)
        val toTarget = center.subtract(eye)
        val distance = toTarget.length()
        val horizontal = approachSpeed(distance, drift, topSpeed, cruise)
        // How we really moved last tick. Not deltaMovement, which ElytraFly's Control sets from the camera at each
        // movement packet.
        val moved = Vec3(player.x - player.xo, player.y - player.yo, player.z - player.zo)
        val heading = moved.takeIf { it.lengthSqr() > MIN_HEADING_SQ }?.normalize()

        // A run ends at the contact (the cooldown starts over), once we stop closing, or when it slips past.
        val contact = readyIn > lastReady + 1
        lastReady = readyIn
        // A contact counted: the server's cooldown is the one we know. Met in a dive: that dive tick's lead was right.
        sincePass = if (contact) NEVER else (sincePass + 1).coerceAtMost(NEVER)
        if (contact) metDive(player.tickCount, rttTicks)
        // Inside the spear's dead zone nothing can be hit: carry on through, looking off it.
        if (distance < DEAD_ZONE) {
            if (readyIn <= PASS_LANDED) sincePass = 0
            striking = false
            lookedAt = false
            val through =
                clearance.steer(
                    player,
                    limit(heading ?: toTarget.normalize(), horizontal, vertical),
                    horizontal,
                    vertical,
                    RUN_OUT,
                    FlightClearance.NO_LIQUID,
                    passNarrow = true,
                )
            return Plan(through, offTarget(through, toTarget))
        }

        // A pass by a target on foot may have touched it without hurting it, which spends the cooldown without us
        // knowing. The next run waits that out.
        val countsIn = if (onFoot) max(readyIn, PASS_COOLDOWN - sincePass) else readyIn
        val line = toTarget.scale(1.0 / distance)
        val ahead = Vec3(drift.x, 0.0, drift.z).takeIf { it.lengthSqr() > MIN_DRIFT_SQ }?.normalize()
        val straight = closingSpeed(line, drift, horizontal, vertical)
        // On foot, a run straight down closes no faster than the glide's dive rate. Starting out to a side, low enough
        // to come in at full speed, hits harder and takes no longer to reach.
        val run = if (onFoot && !roofed) runIn(cells, player, eye, center, heading, drift, horizontal, vertical, straight, closeIn, eyeHeight, countsIn, worth) else null
        // Down a pit, a steep dive is the only run there is, so it may exceed the dive rate, up to ElytraFly's Speed in
        // all.
        val walled = run != null && run.start == null
        val strikeRise = if (walled) max(vertical, cruise) else vertical
        // In the air a strike flies at full speed across and vertically at once: only the closing along the look
        // counts, and the look need not be the way we fly. Used just for the last ticks before contact, when it closes
        // most of what a dive from straight above would, and seen through while it still closes half that.
        val airStrike =
            if (onFoot) {
                null
            } else {
                strikeMove(line, drift, horizontal, vertical).takeIf { m ->
                    val c = m.subtract(drift).dot(line)
                    c > straight &&
                        distance - (WINDOW_FAR + max(0.0, m.dot(line))) <= c * AIR_STRIKE_TICKS &&
                        distance <= AIR_STRIKE_FROM &&
                        c >= closingSpeed(DOWN, drift, horizontal, vertical) * (if (striking) KEEP_SHARE else OVER_SHARE)
                }
            }
        val closing =
            when {
                walled -> min(closingSpeed(line, drift, horizontal, strikeRise), max(cruise, straight))
                airStrike != null -> airStrike.subtract(drift).dot(line)
                else -> straight
            }
        val best = closingSpeed(ahead?.scale(-1.0) ?: line, drift, horizontal, vertical)

        // Our own speed along the look stretches the ray. A run's first tick must not end inside the dead zone, and the
        // server's ray takes the yaw a tick late.
        val reach = WINDOW_FAR + max(0.0, drift.dot(line) + closing)
        val entry = DEAD_ZONE + ENTRY_MARGIN + closing * (if (lookedAt) 1.0 else 2.0)
        val contactIn = max(1.0, ceil((distance - reach) / max(closing, EPSILON)))

        val slipped = moved.subtract(drift).dot(line) < 0 && distance < reach
        // The charge's ray stops at the first block in its way. A block or two floating in open air is passed beside,
        // and doesn't count as a wall.
        val sight = FlightClearance.lineClear(player, eye, center) || StrayBlocks.narrowInWay(eye, center) { a, b -> FlightClearance.lineClear(player, a, b) }
        // A dive onto a target on foot needs the way clear for the whole box, not only the ray, or something beside the
        // line turns it off in the last tick.
        val diveClear =
            !onFoot ||
                GroundDive.clearDive(cells, eye, center, DEAD_ZONE, closeIn, player.bbWidth.toDouble(), player.bbHeight.toDouble(), eyeHeight)
        if (striking && (contact || closing < MIN_CLOSING || slipped || !sight)) striking = false

        // Striking from here against getting in front first, by damage per tick until the next contact. Armour takes
        // far more off a slow contact, and after a totem a weak one pops it as well as a perfect one.
        val opening = closingSpeed(line.scale(-1.0), drift, horizontal, vertical)
        val gap = if (distance < entry) (entry - distance) / max(opening, MIN_CLOSING) else 0.0
        val strikeRate = if (closing < MIN_CLOSING) 0.0 else worth(closing) / (max(contactIn, countsIn.toDouble()) + gap + RECOVER_TICKS)
        // Only worth it with a real speed edge: drawing ahead of a target barely slower than us takes forever.
        val gain = ahead?.let { closingSpeed(it, drift, horizontal, vertical) } ?: 0.0
        val front = ahead?.takeIf { gain >= MIN_GAIN }?.let { center.add(it.scale(FRONT)).add(0.0, LANE, 0.0) }
        val way = front?.subtract(eye)?.normalize()
        val wayClosing = way?.let { closingSpeed(it, drift, horizontal, vertical) } ?: 0.0
        // Getting in front takes long against a fast target, and the longer it takes the likelier it turns first.
        val setupTicks = front?.let { it.distanceTo(eye) / max(wayClosing, EPSILON) } ?: Double.MAX_VALUE
        val setupRate =
            if (front == null || wayClosing < MIN_CLOSING) {
                0.0
            } else {
                worth(best) * exp(-setupTicks / TURN_TICKS) / (max(setupTicks + 1.0, countsIn.toDouble()) + RECOVER_TICKS)
            }
        // One that walks has the head-on set-up, as shallow: offering both would flip between two sides of it.
        val runs = run?.start != null && (front == null || wayClosing < MIN_CLOSING) && run.rate > setupRate
        val setWay = if (runs) run.way else way
        val setClosing = if (runs) run.closing else wayClosing
        val setRate = if (runs) run.rate else setupRate
        // Close to an airborne target we barely out-pace, a straight run closes slowly while a dive closes at the
        // glide's whole vertical speed, so the dive is the run (see [hover]).
        val noEdge = front == null || wayClosing < MIN_CLOSING
        val dives = !onFoot && distance < SHADOW_FROM && vertical > closing * DIVE_EDGE && noEdge && !(striking && airStrike != null)
        val inLine = strikeRate >= setRate && closing >= MIN_CLOSING && sight && diveClear && !dives
        val ready = distance >= entry && contactIn >= countsIn
        if (dives) striking = false
        // Committed only for the last stretch; further out every tick decides again.
        if (!striking && inLine && ready && distance <= reach + closing) striking = true

        val step =
            when {
                striking || (inLine && ready) -> Step.STRIKE
                inLine && distance >= entry -> Step.HOLD
                setWay != null && setClosing >= MIN_CLOSING -> Step.SET_UP
                inLine -> Step.OPEN
                else -> Step.PURSUE
            }
        val feet = player.position()
        // Something big is in the way: fly a route round it until the target is back in sight. Sight is checked to
        // where the server last had it, as a dive's lead point can run into the ground.
        val seen = sight || FlightClearance.lineClear(player, eye, aim.predict(0.0).add(0.0, half, 0.0))
        if (seen) {
            route.reset()
            following = false
        } else if (stuckTicks > 0) {
            following = true
        }
        trail.addLast(aim.predict(0.0))
        while (trail.size > TRAIL_TICKS) trail.removeFirst()
        val stuck = stuckTicks >= STUCK_TICKS
        val routed =
            when {
                seen || (step != Step.PURSUE && step != Step.SET_UP) -> null

                // Out of sight under a roof: following it in or routing to it would take us in under the roof after it.
                roofed -> null

                // Just went through a gap or opening: follow the way it went, which is visible straight away, before
                // trying a route.
                following -> trailPoint(player, feet, targetBox(target)) ?: route.carrot(player, center.subtract(0.0, BOX_MIDDLE, 0.0), stuck)

                route.route != null -> route.carrot(player, center.subtract(0.0, BOX_MIDDLE, 0.0), stuck)

                else -> null
            }
        val move =
            when (step) {
                // On a collision course (the bearing holds while both fly straight).
                Step.STRIKE -> airStrike ?: drift.add(line.scale(closing))

                // In line but early: keep the gap until a contact can count. Behind an airborne target we barely
                // out-pace, wait by moving toward the spot over it.
                Step.HOLD ->
                    when {
                        !onFoot && noEdge -> within(center.add(0.0, HOVER_RISE, 0.0).subtract(eye), horizontal, vertical)
                        onFoot -> holdOver(eye, center, drift, line, distance, max(entry, reach), countsIn, horizontal, vertical)
                        else -> within(drift, horizontal, vertical)
                    }

                // Behind or beside it, or too close for a run: get in front, a little above its path.
                Step.SET_UP -> routed?.let { toward(it.subtract(feet), horizontal, vertical, cruise) } ?: drift.add(setWay!!.scale(setClosing))

                // Too close for a run, with nowhere better to go: draw off along the line.
                Step.OPEN -> drift.add(line.scale(-opening))

                // Nothing better to set up: stay close for when it turns. Near an airborne target we barely out-pace,
                // get over it, as from there every dive is a full run.
                Step.PURSUE ->
                    routed?.let { toward(it.subtract(feet), horizontal, vertical, cruise) }
                        ?: if (!onFoot && distance < SHADOW_FROM) {
                            // Over where its dives have found it to be: their lead, learned, on the latency's.
                            hover(eye, at(lead + leadBias).add(0.0, half, 0.0), drift, horizontal, vertical, countsIn, player.tickCount, rttTicks)
                        } else {
                            pursue(eye, ::at, lead, half, horizontal, vertical, feetThere.y.takeIf { onFoot })
                        }
            }
        // Each tick checks again, and the glide can turn at once: look only as far as where this move is headed, and a
        // little past it.
        val headedFor =
            when {
                step == Step.STRIKE -> max(0.0, distance - DEAD_ZONE)

                // A route turns at its points: look only as far as this one, or the way on round the corner looks shut.
                routed != null -> routed.distanceTo(feet)

                // A run's start is only as far as itself: the run on from there has been found clear, and the same
                // slope continued past it runs into the ground.
                step == Step.SET_UP -> if (runs) run.start.distanceTo(eye) else front!!.distanceTo(eye) + if (onFoot) 0.0 else LOOK_PAST

                step == Step.OPEN -> max(0.0, entry - distance) + LOOK_PAST

                onFoot -> max(0.0, distance - DEAD_ZONE)

                else -> distance + LOOK_PAST
            }
        val wanted = within(move, horizontal, if (step == Step.STRIKE) strikeRise else vertical)
        val safeMove =
            clearance.steer(
                player,
                wanted,
                horizontal,
                vertical,
                headedFor,
                // Water and lava are no obstacle: the fight goes on over a lake or lava as low as the target is.
                FlightClearance.NO_LIQUID,
                closeIn = if (step == Step.STRIKE || step == Step.PURSUE) closeIn else 0.0,
                // A block or two floating in the sky is passed beside: pulling a dive up from it would end the run.
                passNarrow = true,
                // On the last stretch, over or under it: the ray takes the yaw sent a tick before.
                keepHeading = striking && step == Step.STRIKE,
                // Diving at a target on the ground, whatever stops the dive is near the target, so pull up only once
                // that is close; further off the dive eases onto a clear way.
                pullUpTicks = if (onFoot && (step == Step.STRIKE || step == Step.PURSUE)) PULL_UP_TICKS else Double.POSITIVE_INFINITY,
            )

        stuckTicks = if (clearance.blockedAhead && !seen) stuckTicks + 1 else 0

        // A contact spends the cooldown however slow it is. While waiting for a better pass, look at the target only
        // when no contact can happen in the next two ticks.
        val closingNow = safeMove.subtract(drift).dot(line)
        // A run turned well off its line by something in the way is no run.
        val strikes = step == Step.STRIKE && (safeMove === wanted || closingNow >= closing * KEPT_CLOSING)
        if (step == Step.STRIKE && !strikes) striking = false
        val outOfReach = distance - 2 * max(0.0, closingNow) > WINDOW_FAR + max(0.0, safeMove.dot(line)) + TRAP_MARGIN
        val onTarget = strikes || step == Step.PURSUE || readyIn > 2 || outOfReach
        lookedAt = onTarget
        val hovering = step == Step.PURSUE && routed == null && !onFoot && distance < SHADOW_FROM
        // A strike across its path from over it misses beside it as a dive does: it learns the same lead.
        val crossing = strikes && airStrike != null && safeMove.y < 0.0
        if (crossing) diveOn(player.tickCount)
        if (!hovering && !crossing) diveTick = -1
        val aimBias = if (hovering || crossing) bias else 0.0
        val look =
            if (onTarget) {
                val there = if (aimBias != 0.0) at(lead + aimBias).add(0.0, half, 0.0) else center
                if (readyIn <= 2) keptLook(eye.add(safeMove), there, drift, safeMove, toTarget) else null
            } else {
                offTarget(safeMove, toTarget)
            }
        return Plan(safeMove, look, hovering, aimBias)
    }

    /**
     * The look for a tick whose contact could count, from [eye] at the target [there], moving [drift] a tick; null for
     * the usual aim. The ray uses last tick's yaw but the contact's speed is taken along this tick's look, so when this
     * [move] passes the target the usual next-tick yaw would score a contact at no speed. Then the yaw stays put, or
     * the look goes off the target when even that is too slow.
     */
    internal fun keptLook(
        eye: Vec3,
        there: Vec3,
        drift: Vec3,
        move: Vec3,
        toTarget: Vec3,
    ): Vec3? {
        val now = there.subtract(eye)
        val distance = now.length()
        if (distance < EPSILON) return offTarget(move, toTarget)
        val nowLine = now.scale(1.0 / distance)
        if (distance !in (DEAD_ZONE - REACH_SPARE)..(WINDOW_FAR + max(0.0, move.dot(nowLine)) + REACH_SPARE)) return null
        val relative = move.subtract(drift)
        val next = there.add(drift).subtract(eye.add(move))
        val nextFlat = sqrt(next.x * next.x + next.z * next.z)
        val nowFlat = sqrt(now.x * now.x + now.z * now.z)
        val sent =
            if (nextFlat < EPSILON) {
                nowLine
            } else {
                Vec3(next.x / nextFlat * nowFlat / distance, now.y / distance, next.z / nextFlat * nowFlat / distance)
            }
        val nowClosing = nowLine.dot(relative)
        if (nowClosing <= 0.0 || (sent.dot(move) > 0.0 && sent.dot(relative) >= nowClosing * KEPT_CLOSING)) return null
        return if (nowLine.dot(move) > 0.0 && nowClosing >= WORTH_CLOSING) nowLine else offTarget(move, toTarget)
    }

    /**
     * A run at a target on foot from [start] (where the eyes go), flown to along [way] at [closing], worth [rate] a
     * tick. With [start] null, no side has a clear way in.
     */
    private class RunIn(
        val start: Vec3?,
        val way: Vec3,
        val closing: Double,
        val rate: Double,
    )

    /**
     * A run at a target on foot at [center], used when the straight line from [eye] is steeper than the glide can fly
     * at full speed ([RUN_SLOPE]) and [closing] along it is well under the run's. Starts on our side of it, or the
     * nearest side with a clear way in, far enough out to reach full speed; it has no start when no side does. Null
     * when the straight line is not that steep. [RunIn.rate] is damage per tick until the next contact.
     */
    private fun runIn(
        cells: FlightClearance.Cells,
        player: LocalPlayer,
        eye: Vec3,
        center: Vec3,
        heading: Vec3?,
        drift: Vec3,
        horizontal: Double,
        vertical: Double,
        closing: Double,
        closeIn: Double,
        eyeHeight: Double,
        readyIn: Int,
        worth: (Double) -> Double,
    ): RunIn? {
        val across = Vec3(eye.x - center.x, 0.0, eye.z - center.z)
        // Straight over it and going straight up or down any side will do: they are all tried, the nearest first.
        val side =
            (across.takeIf { it.lengthSqr() > MIN_ACROSS_SQ } ?: heading?.let { Vec3(it.x, 0.0, it.z) }?.takeIf { it.lengthSqr() > MIN_DRIFT_SQ })
                ?.normalize() ?: SOUTH
        val slope = vertical / horizontal * RUN_SLOPE
        val runClosing = closingSpeed(Vec3(-side.x, -slope, -side.z).normalize(), drift, horizontal, vertical)
        if (runClosing < MIN_CLOSING || closing >= runClosing * STEEP_SHARE) return null
        val length = WINDOW_FAR + 2 * runClosing + RUN_SPARE
        val start =
            GroundDive.runStart(cells, center, side, slope, length, DEAD_ZONE, closeIn, player.bbWidth.toDouble(), player.bbHeight.toDouble(), eyeHeight)
                ?: return RunIn(null, side, 0.0, 0.0)
        val toStart = start.subtract(eye)
        if (toStart.lengthSqr() < MIN_LOOK_SQ) return null
        val way = toStart.normalize()
        val wayClosing = closingSpeed(way, drift, horizontal, vertical)
        if (wayClosing < MIN_CLOSING) return null
        val ticks = toStart.length() / wayClosing + max(0.0, length - WINDOW_FAR - runClosing) / runClosing
        return RunIn(start, way, wayClosing, worth(runClosing) / (max(ticks + 1.0, readyIn.toDouble()) + RECOVER_TICKS))
    }

    /**
     * The newest place the target was that we can fly to straight from here and have not reached, or null. The trail
     * ends where the target went through blocks.
     */
    private fun trailPoint(
        player: LocalPlayer,
        feet: Vec3,
        targetBox: AABB,
    ): Vec3? {
        val cells = FlightClearance.LevelCells(player.level())
        val box = player.boundingBox
        for (i in trail.indices.reversed()) {
            val point = trail[i]
            val tried = (trail.size - 1 - i) % TRAIL_STEP == 0 && point.distanceTo(feet) >= TRAIL_REACHED
            if (tried && FlightClearance.clear(cells, box, point.subtract(feet), TRAIL_MARGIN, FlightClearance.NO_LIQUID)) return point
            // It went through blocks between this place and the one before, so the trail ends here. Places are a couple
            // of ticks apart, so a thin floor can lie between two of them.
            val before = trail.getOrNull(i - 1) ?: break
            if (!FlightClearance.clear(cells, targetBox.move(before), point.subtract(before), 0.0, FlightClearance.NO_LIQUID)) return null
        }
        return null
    }

    /** The target's box with its feet at the origin, to stand at a trail point. */
    private fun targetBox(target: LivingEntity): AABB {
        val half = target.bbWidth / 2.0
        return AABB(-half, 0.0, -half, half, target.bbHeight.toDouble(), half)
    }

    /** Where to look so the charge's ray misses the target: along [move] when that is clear of it, else square off it. */
    fun offTarget(
        move: Vec3,
        toTarget: Vec3,
    ): Vec3 {
        val line = toTarget.normalize()
        val flight = move.takeIf { it.lengthSqr() > MIN_LOOK_SQ }?.normalize() ?: UP
        if (flight.dot(line) < COS_CLEAR) return flight
        val side = flight.subtract(line.scale(flight.dot(line)))
        return (side.takeIf { it.lengthSqr() > MIN_LOOK_SQ } ?: UP.subtract(line.scale(line.y))).normalize()
    }

    private enum class Step { STRIKE, HOLD, SET_UP, OPEN, PURSUE }

    /**
     * The horizontal speed to fly at, [distance] from the target: the glide's [top] far off, and near it [cruise], or
     * [EDGE] times the target's speed when that is more. Beyond [NEAR] it may go a block a tick faster for every
     * [BRAKE_TICKS] blocks, so a fast pass brakes into a run instead of overshooting.
     */
    private fun approachSpeed(
        distance: Double,
        drift: Vec3,
        top: Double,
        cruise: Double,
    ): Double {
        val near = max(cruise, sqrt(drift.x * drift.x + drift.z * drift.z) * EDGE)
        return min(top, near + max(0.0, distance - NEAR) / BRAKE_TICKS)
    }

    /**
     * A move along [offset] to a route or trail point: at full speed, but above [cruise] never past the point itself,
     * so a Ramp's speed does not overshoot the turn.
     */
    private fun toward(
        offset: Vec3,
        horizontal: Double,
        vertical: Double,
        cruise: Double,
    ): Vec3 = limit(offset, min(horizontal, max(cruise, sqrt(offset.x * offset.x + offset.z * offset.z))), vertical)

    /**
     * Holds our eyes [HOVER_RISE] over [center] as far as the glide's top speeds allow. Once a contact can count again
     * ([readyIn] 0) it dives at the full [vertical] speed, which the charge takes as closing speed. A dive tick is
     * flown only when it ends with the target in reach and closes at least [DIVE_CLOSING] along the look.
     */
    private fun hover(
        eye: Vec3,
        center: Vec3,
        drift: Vec3,
        horizontal: Double,
        vertical: Double,
        readyIn: Int,
        now: Int,
        rttTicks: Int,
    ): Vec3 {
        val spot = center.add(0.0, HOVER_RISE, 0.0)
        val across = Vec3(spot.x - eye.x, 0.0, spot.z - eye.z)
        val flat = across.horizontalDistance()
        val dive = (if (flat > horizontal) across.scale(horizontal / flat) else across).add(0.0, -vertical, 0.0)
        val off = center.subtract(eye.add(dive))
        val line = off.normalize()
        val inReach = off.length() in DIVE_NEAR..(DIVE_FAR + max(0.0, dive.dot(line)))
        // Each dive tick must be tested in reach and fast; one starts once the word on the last has had time to come back.
        val starts = now - diveEnd > max(DIVE_GAP, rttTicks + WORD_TICKS)
        val dives = readyIn <= 0 && inReach && dive.subtract(drift).dot(line) >= DIVE_CLOSING && (diveTick >= 0 || starts)
        if (!dives) {
            diveTick = -1
            return within(spot.subtract(eye), horizontal, vertical)
        }
        diveOn(now)
        return dive
    }

    /**
     * A tick of a dive or strike: it aims with the lead of the last one that met the target, and after each miss tries
     * a little more, then a little less, and so on. Dives are spaced past the round trip, so the last one's result is
     * known.
     */
    private fun diveOn(now: Int) {
        if (diveTick < 0) {
            misses = if (diveMet) 0 else misses + 1
            diveMet = false
            diveSerial++
            diveBias = leadBias + LEAD_TRIES[misses % LEAD_TRIES.size]
        }
        diveTick++
        diveEnd = now
        bias = diveBias
        dived.addLast(Dived(now, diveSerial, diveBias))
        while (dived.size > DIVE_LOG) dived.removeFirst()
    }

    /**
     * A contact was reported [now]. It belongs to the dive tick a round trip and [WORD_TICKS] earlier, whose lead was
     * right; the next dive may already be under way.
     */
    private fun metDive(
        now: Int,
        rttTicks: Int,
    ) {
        val made = now - rttTicks - WORD_TICKS
        val met = dived.filter { it.tick in (made - DIVE_GAP)..now }.minByOrNull { abs(it.tick - made) } ?: return
        leadBias = met.bias.coerceIn(-MAX_BIAS, MAX_BIAS)
        misses = 0
        if (met.serial == diveSerial) diveMet = true
    }

    /**
     * Lead pursuit: head for where it will be when we get there, [course] ticks on; for a target on foot, at the height its
     * feet are at, [ground].
     */
    private fun pursue(
        eye: Vec3,
        course: (Double) -> Vec3,
        lead: Double,
        half: Double,
        horizontal: Double,
        vertical: Double,
        ground: Double?,
    ): Vec3 {
        fun at(ticks: Double) = course(ticks).let { if (ground != null) it.with(Direction.Axis.Y, ground) else it }.add(0.0, half, 0.0)
        var point = at(lead)
        var ticks = point.subtract(eye).length() / horizontal
        repeat(INTERCEPT_ROUNDS) {
            point = at(lead + ticks.coerceAtMost(MAX_INTERCEPT_TICKS))
            ticks = point.subtract(eye).length() / horizontal
        }
        return limit(point.subtract(eye).normalize(), horizontal, vertical)
    }

    /**
     * How fast we can close along [direction] (a unit vector) on a target moving [drift] a tick, within the glide's
     * horizontal and vertical top speeds, or 0.
     */
    private fun closingSpeed(
        direction: Vec3,
        drift: Vec3,
        horizontal: Double,
        vertical: Double,
    ): Double {
        val a = direction.x * direction.x + direction.z * direction.z
        val b = drift.x * direction.x + drift.z * direction.z
        val c = drift.x * drift.x + drift.z * drift.z - horizontal * horizontal
        val flat =
            when {
                a > EPSILON -> (b * b - a * c).takeIf { it >= 0 }?.let { (-b + sqrt(it)) / a } ?: 0.0
                c <= 0 -> Double.MAX_VALUE
                else -> 0.0
            }
        val rise =
            when {
                direction.y > EPSILON -> (vertical - drift.y) / direction.y
                direction.y < -EPSILON -> (vertical + drift.y) / -direction.y
                abs(drift.y) <= vertical -> Double.MAX_VALUE
                else -> 0.0
            }
        val speed = min(flat, rise)
        return if (speed == Double.MAX_VALUE) 0.0 else speed.coerceAtLeast(0.0)
    }

    /**
     * The move that closes fastest along [line] (a unit vector) on a target moving [drift] a tick: full speed on both
     * axes. When nearly over or level with it, the axis that adds next to nothing matches the target's motion instead.
     */
    internal fun strikeMove(
        line: Vec3,
        drift: Vec3,
        horizontal: Double,
        vertical: Double,
    ): Vec3 {
        val flat = sqrt(line.x * line.x + line.z * line.z)
        val driftFlat = sqrt(drift.x * drift.x + drift.z * drift.z)
        val keep = if (driftFlat > horizontal) horizontal / driftFlat else 1.0
        val across = (flat / SQUARE_ON).coerceAtMost(1.0)
        val toward = if (flat > EPSILON) horizontal / flat else 0.0
        val x = drift.x * keep * (1 - across) + line.x * toward * across
        val z = drift.z * keep * (1 - across) + line.z * toward * across
        val upDown = (abs(line.y) / SQUARE_ON).coerceAtMost(1.0)
        val y = drift.y.coerceIn(-vertical, vertical) * (1 - upDown) + (if (line.y < 0) -vertical else vertical) * upDown
        return Vec3(x, y, z)
    }

    /** The fastest move along [direction] that keeps within the glide's horizontal and vertical top speeds. */
    private fun limit(
        direction: Vec3,
        horizontal: Double,
        vertical: Double,
    ): Vec3 {
        val flat = sqrt(direction.x * direction.x + direction.z * direction.z)
        val rise = abs(direction.y)
        val scale = min(if (flat > EPSILON) horizontal / flat else Double.MAX_VALUE, if (rise > EPSILON) vertical / rise else Double.MAX_VALUE)
        return if (scale == Double.MAX_VALUE) Vec3.ZERO else direction.scale(scale)
    }

    /**
     * Waiting over a target on foot for a contact to count again. Beyond [stand] (where the run starts), closes in only
     * as fast as needed; there already, circles at [ORBIT_SPEED] at the same distance and height.
     */
    private fun holdOver(
        eye: Vec3,
        center: Vec3,
        drift: Vec3,
        line: Vec3,
        distance: Double,
        stand: Double,
        countsIn: Int,
        horizontal: Double,
        vertical: Double,
    ): Vec3 {
        val closer = max(0.0, distance - stand) / max(1, countsIn)
        if (closer >= ORBIT_SPEED) return within(drift.add(line.scale(closer)), horizontal, vertical)
        val off = Vec3(eye.x - center.x, 0.0, eye.z - center.z)
        val radius = off.horizontalDistance()
        if (radius < MIN_ORBIT_RADIUS) return within(drift, horizontal, vertical)
        val turn = ORBIT_SPEED / radius
        val round = Vec3(off.x * cos(turn) - off.z * sin(turn), 0.0, off.x * sin(turn) + off.z * cos(turn))
        return within(drift.add(round.subtract(off)), horizontal, vertical)
    }

    /** [move] cut down to the glide's top speeds where it is faster. */
    private fun within(
        move: Vec3,
        horizontal: Double,
        vertical: Double,
    ): Vec3 {
        val flat = sqrt(move.x * move.x + move.z * move.z)
        val rise = abs(move.y)
        val scale = min(1.0, min(if (flat > EPSILON) horizontal / flat else 1.0, if (rise > EPSILON) vertical / rise else 1.0))
        return move.scale(scale)
    }

    private companion object {
        /** Blocks a tick the glide circles one on foot while it waits for a contact to count (see [holdOver]). */
        const val ORBIT_SPEED = 1.0

        /** Closer in than this across, right over it, there is no circle to fly: it holds. */
        const val MIN_ORBIT_RADIUS = 1.5

        /** Ticks off what stops a dive at which it pulls up (see [FlightClearance.steer]): a pull-up takes one tick. */
        const val PULL_UP_TICKS = 3.0

        /** Closer than this (eye to the middle of the target) the charge cannot hit: it starts 2 blocks out. */
        const val DEAD_ZONE = 2.0

        /** How far along the look the charge reaches before our own speed adds to it, plus half a gliding box. */
        const val WINDOW_FAR = 4.9

        /**
         * Pursuing an airborne target with no speed edge, within this distance we hold [HOVER_RISE] over it and dive
         * from there (see [hover]).
         */
        const val SHADOW_FROM = 12.0
        const val HOVER_RISE = 5.5

        /**
         * A dive tick is tested with the target's middle this far from our eyes at most, plus the dive's speed along
         * the look: the charge's 2 to 4.5 blocks, give or take its box.
         */
        const val DIVE_NEAR = 2.0
        const val DIVE_FAR = 4.6

        /** The least a dive tick closes along the look, blocks a tick: 0.6 (12 m/s) is a 15 hit for netherite. */
        const val DIVE_CLOSING = 0.6

        /** The leads (ticks) dives try on top of the learned one, a miss at a time, and the most that is learned. */
        val LEAD_TRIES = doubleArrayOf(0.0, 0.4, -0.4, 0.8, -0.8, 1.2, -1.2)
        const val MAX_BIAS = 1.5

        /**
         * Minimum ticks between dives, on top of the round trip and [WORD_TICKS], so the last dive's result is known;
         * and how many dive ticks are remembered to match a contact to.
         */
        const val DIVE_GAP = 3
        const val WORD_TICKS = 1
        const val DIVE_LOG = 24

        /** A dive is taken over a straight run once the glide's vertical speed is this many times the run's closing. */
        const val DIVE_EDGE = 2.0

        /** Spare distance past the dead zone that a run's first tick must end at. */
        const val ENTRY_MARGIN = 0.5

        /** Closing slower than this (blocks a tick) does no damage: the charge needs 4.6 m/s. */
        const val MIN_CLOSING = 0.25

        /** Drawing ahead of the target slower than this (blocks a tick), there is no getting in front of it. */
        const val MIN_GAIN = 0.8

        /** Where to turn for a head-on pass: this far ahead of the target and this far above its path. */
        const val FRONT = 12.0
        const val LANE = 3.5

        /** Ticks from a contact until the next can count. */
        const val RECOVER_TICKS = 10.0

        /** About how long a target keeps its course: a setup this long is worth a third of one done at once. */
        const val TURN_TICKS = 15.0

        /** Spare distance beyond the charge's reach before the look may rest on a target it would only graze. */
        const val TRAP_MARGIN = 1.5

        /** The look keeps at least 40 degrees off the target while it must stay off it. */
        const val COS_CLEAR = 0.766
        const val MIN_LOOK_SQ = 1.0e-4
        val UP = Vec3(0.0, 1.0, 0.0)

        const val INTERCEPT_ROUNDS = 3
        const val MAX_INTERCEPT_TICKS = 20.0

        /** Within this of the target the chase flies at its cruise speed (see [approachSpeed]); [BRAKE_TICKS] eases it beyond. */
        const val NEAR = 24.0
        const val BRAKE_TICKS = 2.0

        /** How much faster than a target faster than its cruise speed the chase flies near it. */
        const val EDGE = 1.15

        /** The last this many blocks of a dive onto a target on foot may pass just off touching what stands by it. */
        const val CLOSE_IN = 4.0

        /**
         * A run at a target on foot comes in at this share of the steepest slope flown at full speed, and replaces a
         * straight run that closes slower than [STEEP_SHARE] of it. It starts this much past the length it needs to
         * reach full speed.
         */
        const val RUN_SLOPE = 0.85
        const val STEEP_SHARE = 0.85
        const val RUN_SPARE = 1.0

        /** The server's contact cooldown (10 ticks) after a pass through a target on foot, and two ticks to spare. */
        const val PASS_COOLDOWN = 12

        /** Going by it with no more than this many ticks of cooldown known, no contact counted on the pass. */
        const val PASS_LANDED = 2
        const val NEVER = 1_000_000

        /** Within this much across (squared) of a target on foot we are over it: a run goes out the way we head. */
        const val MIN_ACROSS_SQ = 1.0
        val SOUTH = Vec3(0.0, 0.0, 1.0)

        /** Blocks the way is checked past where a move is headed (about two ticks at full speed), and through a pass. */
        const val LOOK_PAST = 6.0
        const val RUN_OUT = 8.0

        /** A run turned aside keeps going only while it still closes this share as fast. */
        const val KEPT_CLOSING = 0.6

        /**
         * Blocks past the charge's reach either way within which this tick's contact may count; and the closing speed
         * (blocks a tick) that makes a contact worth its cooldown, about 10 m/s.
         */
        const val REACH_SPARE = 0.6
        const val WORTH_CLOSING = 0.5

        /** Ticks in a row of turning off a target out of sight before a route is asked for. */
        const val STUCK_TICKS = 3

        /**
         * The trail kept (ticks), how many of its points are tried, which ones count as reached, and the room a point
         * needs round our box.
         */
        const val TRAIL_TICKS = 60
        const val TRAIL_STEP = 3
        const val TRAIL_REACHED = 1.5
        const val TRAIL_MARGIN = FlightClearance.BOX_MARGIN

        /** From a gliding box's feet to its middle: where to put them to meet the target's middle. */
        const val BOX_MIDDLE = 0.3

        /** A strike's line this little across or up and down (its share of a unit) only partly turns that part of the move toward it. */
        const val SQUARE_ON = 0.15

        /**
         * A strike in the air is started only within [AIR_STRIKE_FROM] of the target and closing this share of a dive
         * from straight over it, and kept on while closing [KEEP_SHARE] of one.
         */
        const val OVER_SHARE = 0.75
        const val KEEP_SHARE = 0.5
        const val AIR_STRIKE_FROM = 7.5
        val DOWN = Vec3(0.0, -1.0, 0.0)

        /** Ticks of closing before the contact within which a strike in the air flies [strikeMove] rather than along its line. */
        const val AIR_STRIKE_TICKS = 2.0
        const val MIN_HEADING_SQ = 0.25
        const val MIN_DRIFT_SQ = 0.04
        const val EPSILON = 1.0e-6
    }
}
