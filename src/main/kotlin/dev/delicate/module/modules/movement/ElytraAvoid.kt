package dev.delicate.module.modules.movement

import dev.delicate.command.CommandManager
import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.combat.SpearGun
import dev.delicate.module.modules.misc.AutoReconnect
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ServerQueue
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.combat.SpearAim
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.player.AvoidState
import dev.delicate.util.player.ClimbCap
import dev.delicate.util.player.ElytraDrive
import dev.delicate.util.player.ElytraHelper
import dev.delicate.util.player.FleeHeights
import dev.delicate.util.player.FleePlanner
import dev.delicate.util.player.FlightClearance
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Flies away from other players who come within Distance while you glide with ElytraFly and leave the controls alone,
 * then returns once nobody has come near for Return Delay. Control and Packet steer directly; the other modes turn your
 * view. Never steers while you hold a movement key or SpearGun's Chase is flying. Disconnect is the last resort against
 * a faster pursuer.
 */
class ElytraAvoid :
    Module(
        name = "ElytraAvoid",
        description = "While you fly with ElytraFly, keeps other players from reaching you",
        category = Category.MOVEMENT,
    ) {
    val distance =
        float("Distance", "Fly away from any player who comes this close, in blocks. Friends and spectators are left alone", 32f, 8f, 96f)
    val onlyWhenIdle =
        bool(
            "Only When Idle",
            "Wait until you have given no movement input for Idle Time. Off, it takes over as soon as you let go. " +
                "Either way, pressing a movement key hands you the controls at once",
            true,
        )
    val idleTime = float("Idle Time", "Seconds with no movement input before it may take over", 3f, 0.5f, 60f).visibleWhen { onlyWhenIdle.value }
    val flyBack =
        bool(
            "Return",
            "Fly back to the spot you left once nobody has come near for Return Delay. Firework and Pitch40, which cannot " +
                "stop, come back near it and fly on the way they were going",
            true,
        )
    val returnDelay = float("Return Delay", "Seconds with nobody near before it flies back", 5f, 1f, 60f).visibleWhen { flyBack.value }
    val disconnect =
        bool(
            "Disconnect",
            "Leave the server whenever a player gets within Disconnect Distance, flying or not, in any ElytraFly mode or none. " +
                "With Only When Idle on, only once you have given no movement input for Idle Time. On a server with a queue " +
                "you wait in it again",
            false,
        )
    val disconnectDistance =
        float("Disconnect Distance", "How close a player may get before it disconnects you, in blocks", 6f, 2f, 32f).visibleWhen { disconnect.value }
    val notify = bool("Notify", "Say in chat when it starts flying away and when it flies back", true)
    val maxHeight =
        int(
            "Max Height",
            "A flee and its return never take you above this, in any ElytraFly mode but Pitch40, which keeps its own Upper and " +
                "Lower Bound. Climbs level off a little under it, and your own flying is left alone. 6b6t hurts you and closes the " +
                "elytra over y 500",
            480,
            -64,
            4096,
        )
    val minHeight =
        int(
            "Min Height",
            "A flee and its return never take you below this, in any ElytraFly mode but Pitch40, which keeps its own Upper and " +
                "Lower Bound. Your own flying is left alone. At -64 only the bottom of the world counts",
            -64,
            -64,
            4096,
        )

    private val state = AvoidState()
    private val planner = FleePlanner()
    private val climbCap = ClimbCap()
    private val clearance = FlightClearance()
    private val drive = ElytraDrive()

    /** Each player's server position and motion, by entity id. */
    private val aims = HashMap<Int, SpearAim>()
    private val found = ArrayList<LivingEntity>()

    /** The last player a flee was announced for, and when: one camping near the spot is not announced every time. */
    private var lastNoted = ""
    private var lastNotedAt = Int.MIN_VALUE / 2

    override val info: String?
        get() =
            when (state.phase) {
                AvoidState.Phase.FLEE -> "Fleeing"
                AvoidState.Phase.WAIT -> "Waiting"
                AvoidState.Phase.RETURN -> "Returning"
                AvoidState.Phase.IDLE -> null
            }

    override fun onEnable() {
        reset()
        onEvent<PreTickEvent> { event -> event.mc.player?.let { tick(event.mc, it) } }
        // Ahead of ElytraFly, which reads this input for its Grim mode.
        onEvent<MovementInputEvent>(EventBus.Priority.HIGH) { event -> drive.onInput(event) }
        // The view turns between ticks, so the next tick's glide and packet both go the new way.
        // A dodge turns the view itself for its few ticks.
        onEvent<TickEvent> { event -> event.mc.player?.let { if (ModuleManager.get<ArrowAvoid>()?.dodging() != true) drive.turnView(it) } }
    }

    /** A flee, its wait or its return is running, or the view is turning back after one. */
    fun active(): Boolean = state.phase != AvoidState.Phase.IDLE || drive.restoring

    override fun onDisable() = reset()

    override fun onReset(reason: ResetReason) = reset()

    private fun reset() {
        state.reset()
        planner.reset()
        climbCap.reset()
        FleeHeights.claim(this, null)
        ModuleManager.get<ElytraFly>()?.heights = FleeHeights.claimed
        clearance.reset()
        aims.clear()
        drive.reset()
    }

    /** A player near us: where it is now, its motion, and how far it will be from us when this tick's move reaches the server. */
    private class Seen(
        val entity: LivingEntity,
        val position: Vec3,
        val velocity: Vec3,
        val distance: Double,
    )

    private fun tick(
        mc: Minecraft,
        player: LocalPlayer,
    ) {
        drive.beginTick()
        // A queue holds you as a spectator with nothing near that could reach you: leaving would only lose the place.
        if (ServerQueue.inQueue || player.isSpectator) return
        val fly = ModuleManager.get<ElytraFly>()
        val d = drive.drive(fly)
        val flying = d != null && !player.onGround() && !player.isInLiquid && !player.isPassenger
        // How we moved last tick: the look-ahead is of their motion against ours, as both move on.
        val ours = Vec3(player.x - player.xo, player.y - player.yo, player.z - player.zo)
        // Tracked in any flight or none: Disconnect works whenever this is on.
        val seen = track(player, ours)
        val nearest = seen.minByOrNull { it.distance }
        val spot = state.spot
        val watch = distance.value + AvoidState.MARGIN
        val limits = if (fly != null && d != null) drive.limits(player, fly, d) else null
        val input = ElytraDrive.keysHeld(mc.options)
        val sight =
            AvoidState.Sight(
                input = input,
                flying = flying,
                busy = ModuleManager.get<SpearGun>()?.chasing() == true || ModuleManager.get<ArrowAvoid>()?.dodging() == true,
                position = player.position(),
                nearest = nearest?.distance ?: Double.POSITIVE_INFINITY,
                spotWatched = spot != null && seen.any { it.position.distanceTo(spot) <= watch },
                steerable = limits != null,
                settled = !drive.holds(fly, d) || (ElytraHelper.boosted(player) && ours.length() < ElytraDrive.STILL),
            )
        val wasActive = state.phase != AvoidState.Phase.IDLE
        val act = state.tick(config(fly, d), sight)
        // During a flee, its wait or its return, ElytraFly's own climbs and dives keep between the heights too, except
        // Pitch40, which keeps its own bounds.
        fly?.let { f ->
            FleeHeights.claim(this, if (state.phase != AvoidState.Phase.IDLE) heights(player, f).let { it.first..it.second } else null)
            f.heights = FleeHeights.claimed
        }
        if (state.event == AvoidState.Event.FLED) drive.remember(player.yRot, player.xRot)
        if (state.event == AvoidState.Event.FLED || state.event == AvoidState.Event.RETURNING) {
            planner.reset()
            clearance.reset()
            drive.fresh()
        }
        note(player, nearest, seen, spot)
        // Your keys take the flight over, view and all: nothing to put back.
        if (input) drive.forgetView()

        when (act) {
            AvoidState.Act.FLEE -> if (fly != null && d != null && limits != null) fleeStep(player, fly, d, seen, ours, limits)

            AvoidState.Act.RETURN ->
                if (fly != null && d != null && limits != null) {
                    state.spot?.let { drive.home(player, fly, d, clearance, it, limits, heights(player, fly)) }
                }

            // Last of a return: a still move, so the glide does not coast past the spot when ElytraFly takes over.
            AvoidState.Act.STOP -> if (d == ElytraDrive.Drive.LENT) fly?.steer(Vec3.ZERO) else drive.restore()

            AvoidState.Act.DISCONNECT -> nearest?.let { leave(mc, it) }

            AvoidState.Act.NONE -> {}
        }
        // Over another way (Return off, given up): the view goes back too.
        if (wasActive && state.phase == AvoidState.Phase.IDLE && !input && d == ElytraDrive.Drive.VIEW) drive.restore()
    }

    private fun config(
        fly: ElytraFly?,
        d: ElytraDrive.Drive?,
    ): AvoidState.Config {
        val glides = d == ElytraDrive.Drive.VIEW && fly?.mode?.current != ElytraDrive.MODE_GRIM
        return AvoidState.Config(
            distance = distance.value.toDouble(),
            idleTicks = if (onlyWhenIdle.value) (idleTime.value * TICKS_PER_SECOND).roundToInt() else 0,
            flyBack = flyBack.value,
            returnTicks = (returnDelay.value * TICKS_PER_SECOND).roundToInt(),
            disconnect = disconnect.value,
            disconnectDistance = disconnectDistance.value.toDouble(),
            arrive =
            when {
                d == ElytraDrive.Drive.LENT -> AvoidState.ARRIVE
                glides -> ElytraDrive.GLIDE_ARRIVE
                else -> ElytraDrive.GRIM_ARRIVE
            },
            level = glides,
        )
    }

    /** Players to keep away from (TargetManager's: friends, spectators and AntiBot's bots left out), with their motion. */
    private fun track(
        player: LocalPlayer,
        ours: Vec3,
    ): List<Seen> {
        TargetManager.queryAll(FILTER, found)
        val tick = player.tickCount
        val from = player.position()
        val halfTrip = NetworkModel.rttMs() / NetworkModel.tickMs() / 2
        val seen = ArrayList<Seen>(found.size)
        for (entity in found) {
            val aim = aims.getOrPut(entity.id) { SpearAim() }
            aim.update(entity, tick)
            // The server position we hold is as old as the ticks since it came plus its way here: it has flown on since.
            val at = aim.predict(aim.ageTicks(tick) + halfTrip)
            seen += Seen(entity, at, aim.velocity, FleePlanner.gap(at, aim.velocity, from, ours, 1.0 + halfTrip))
        }
        aims.keys.retainAll(found.mapTo(HashSet()) { it.id })
        return seen
    }

    private fun fleeStep(
        player: LocalPlayer,
        fly: ElytraFly,
        d: ElytraDrive.Drive,
        seen: List<Seen>,
        ours: Vec3,
        limits: Pair<Double, Double>,
    ) {
        val (horizontal, vertical) = limits
        val near = seen.sortedBy { it.distance }.take(MAX_THREATS)
        if (near.isEmpty()) return
        val from = player.position()
        // Climb only while someone below climbs after us. CLIMB_ROOM_BELOW is enough unless they are faster across,
        // when height is the only lead and the climb goes on up to Max Height.
        val under = near.filter { it.distance <= distance.value + AvoidState.MARGIN && it.position.y < from.y - BELOW }
        if (under.isEmpty()) climbCap.reset()
        val theirs = under.maxOfOrNull { sqrt(it.velocity.x * it.velocity.x + it.velocity.z * it.velocity.z) } ?: 0.0
        val room =
            when {
                under.isEmpty() -> CLIMB_ROOM
                climbCap.capped(horizontal, theirs) -> CLIMB_ROOM_BELOW
                else -> Double.POSITIVE_INFINITY
            }
        val (floor, top) = heights(player, fly)
        val ceiling = FleeHeights.ceiling(state.spot?.y ?: from.y, room, top)
        val threats = near.map { FleePlanner.Threat(it.position, it.velocity) }
        val pace = if (d == ElytraDrive.Drive.VIEW && fly.mode.current == ElytraDrive.MODE_GRIM) grimPace(fly, horizontal) else null
        val move = planner.flee(from, threats, horizontal, vertical, floor, ceiling, ours, pace) { drive.loaded(player, it, horizontal, d == ElytraDrive.Drive.LENT) }
        drive.fly(fly, d, drive.clear(player, fly, d, clearance, move, horizontal, vertical, horizontal * FLEE_AHEAD_TICKS), vertical)
    }

    /** The heights [fly]'s flight keeps between: Min and Max Height, short of each by what its climbs and dives carry past. */
    private fun heights(
        player: LocalPlayer,
        fly: ElytraFly,
    ): Pair<Double, Double> = drive.band(player, fly, minHeight.value.toDouble(), maxHeight.value.toDouble())

    /**
     * Grim mode's horizontal speed along a heading: Grim allows a rocket [GRIM_AXIS] a tick along each axis, so
     * diagonals are faster, up to [top]. Fleeing that way outruns a pursuer flying along an axis.
     */
    private fun grimPace(
        fly: ElytraFly,
        top: Double,
    ): (Double, Double) -> Double {
        val axis = GRIM_AXIS - fly.margin.value
        return { x, z -> min(top, axis / max(abs(x), abs(z)).coerceAtLeast(ElytraDrive.MIN_FLAT)) }
    }

    private fun note(
        player: LocalPlayer,
        nearest: Seen?,
        seen: List<Seen>,
        spot: Vec3?,
    ) {
        if (!notify.value) return
        when (state.event) {
            AvoidState.Event.FLED -> {
                val who = nearest ?: return
                val name = who.entity.name.string
                if (name == lastNoted && player.tickCount - lastNotedAt in 0 until REPEAT_TICKS) return
                lastNoted = name
                lastNotedAt = player.tickCount
                val others = seen.count { it !== who && it.distance <= distance.value }
                val more = if (others > 0) " (and $others more)" else ""
                CommandManager.chat("§5[ElytraAvoid] §rflying away from §f$name§r, ${who.distance.roundToInt()} blocks off$more")
            }

            AvoidState.Event.RETURNING -> {
                val away = spot?.distanceTo(player.position())?.roundToInt() ?: return
                CommandManager.chat("§5[ElytraAvoid] §rnobody near, flying back to the spot $away blocks away")
            }

            AvoidState.Event.GAVE_UP -> CommandManager.chat("§5[ElytraAvoid] §rcould not find a way back to the spot, holding here")

            AvoidState.Event.ARRIVED, null -> {}
        }
    }

    private fun leave(
        mc: Minecraft,
        who: Seen,
    ) {
        val connection = mc.connection ?: return
        // Back on straight away would put us next to them again.
        ModuleManager.get<AutoReconnect>()?.skipNext()
        val reason = "§5[Delicate]§r ElytraAvoid: ${who.entity.name.string} came within ${"%.1f".format(who.distance)} blocks"
        reset()
        connection.connection.disconnect(Component.literal(reason))
    }

    private companion object {
        /** Players are tracked this far out, beyond Distance, so a flee does not head for one further off. */
        val FILTER = TargetManager.Filter(range = 160f, players = true)

        /** The nearest this many weigh in on the heading. */
        const val MAX_THREATS = 8

        /** The flee looks this many ticks ahead for blocks and water. */
        const val FLEE_AHEAD_TICKS = 30.0

        /**
         * How far a flee climbs over the spot it left, [CLIMB_ROOM_BELOW] while someone is more than [BELOW] blocks
         * under us, and how far it keeps over the bottom of the world.
         */
        const val CLIMB_ROOM = 64.0
        const val CLIMB_ROOM_BELOW = 128.0

        const val BELOW = 4.0

        /** Blocks a tick a rocket moves a glide at most along each axis, as Grim's firework box has it. */
        const val GRIM_AXIS = 1.7

        /** A flee from the same player is announced again only after this many ticks (30 s). */
        const val REPEAT_TICKS = 600
        const val TICKS_PER_SECOND = 20f
    }
}
