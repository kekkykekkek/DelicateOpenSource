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
import dev.delicate.util.ServerQueue
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.entity.ProjectileThreat
import dev.delicate.util.player.DodgePlanner
import dev.delicate.util.player.DodgeState
import dev.delicate.util.player.ElytraDrive
import dev.delicate.util.player.ElytraHelper
import dev.delicate.util.player.FleeHeights
import dev.delicate.util.player.FlightClearance
import dev.delicate.util.player.ReturnHoming
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Sidesteps projectiles on a hit course while ElytraFly flies, inside Max and Min Height. In Control and Packet it
 * steers directly; in Grim, Firework and Pitch40 it turns your view. A hover returns to its spot afterwards.
 * ElytraAvoid yields to it during a dodge.
 */
class ArrowAvoid :
    Module(
        name = "ArrowAvoid",
        description = "While you fly with ElytraFly, sidesteps arrows about to hit you",
        category = Category.MOVEMENT,
    ) {
    val allProjectiles =
        bool(
            "All Projectiles",
            "Also dodge snowballs, eggs, pearls, thrown potions, fireballs and wind charges. Arrows and tridents are always dodged",
            false,
        )
    val ignoreOwn = bool("Ignore Own", "Leave projectiles you shot yourself alone", true)
    val ignoreFriends = bool("Ignore Friends", "Leave projectiles your friends shot alone", true)
    val lookAhead = int("Look Ahead", "Ticks of flight checked for a hit", 20, 5, 40)
    val onlyWhenIdle =
        bool(
            "Only When Idle",
            "Dodge only after a second with no movement input; a key then hands you the flight at once. Off, it also dodges " +
                "while you fly yourself and then hands the flight straight back",
            true,
        )
    val flyBack =
        bool(
            "Return",
            "After a dodge, fly back to the spot you hovered at (Control, Packet, Grim with Hover). A glide always turns back " +
                "to the way it was going",
            true,
        )
    val maxHeight =
        int(
            "Max Height",
            "A dodge and its return never take you above this, in any ElytraFly mode but Pitch40, which keeps its own Upper " +
                "and Lower Bound. Climbs level off a little under it, and your own flying is left alone. 6b6t hurts you and " +
                "closes the elytra over y 500",
            480,
            -64,
            4096,
        )
    val minHeight =
        int(
            "Min Height",
            "A dodge and its return never take you below this, in any ElytraFly mode but Pitch40, which keeps its own Upper " +
                "and Lower Bound. Your own flying is left alone. At -64 only the bottom of the world counts",
            -64,
            -64,
            4096,
        )
    val notify = bool("Notify", "Say in chat when it dodges (at most every 5 s) and when it cannot get back to the spot", true)

    private val state = DodgeState()
    private val planner = DodgePlanner()
    private val drive = ElytraDrive()
    private val clearance = FlightClearance()

    /** A dodge move was flown this tick. */
    private var flown = false

    /** This dodge has fired its one rocket. */
    private var rocketFired = false
    private var lastNotedAt = Int.MIN_VALUE / 2

    /** A dodge move is being flown this tick (state DODGE and the planner found one). ElytraAvoid yields only then. */
    fun dodging(): Boolean = enabled && state.dodging && flown

    override val info: String?
        get() =
            when (state.phase) {
                DodgeState.Phase.DODGE -> "Dodging"
                DodgeState.Phase.WAIT -> "Waiting"
                DodgeState.Phase.RETURN -> "Returning"
                DodgeState.Phase.IDLE -> null
            }

    override fun onEnable() {
        reset()
        // Ahead of ElytraAvoid, so it sees this tick's dodge and yields.
        onEvent<PreTickEvent>(EventBus.Priority.HIGH) { event -> event.mc.player?.let { tick(event.mc, it) } }
        onEvent<MovementInputEvent>(INPUT_PRIORITY) { event ->
            if (dodging()) {
                drive.onInput(event)
                ModuleManager.get<ElytraFly>()?.let { drive.reissue(it) }
            } else if (!avoidActive()) {
                drive.onInput(event)
            }
        }
        onEvent<TickEvent>(EventBus.Priority.LOW) { event ->
            val player = event.mc.player ?: return@onEvent
            if (dodging() || !avoidActive()) drive.turnView(player)
        }
    }

    override fun onDisable() = reset()

    override fun onReset(reason: ResetReason) = reset()

    private fun reset() {
        state.reset()
        planner.reset()
        drive.reset()
        clearance.reset()
        flown = false
        FleeHeights.claim(this, null)
        ModuleManager.get<ElytraFly>()?.heights = FleeHeights.claimed
    }

    private fun avoidActive(): Boolean = ModuleManager.get<ElytraAvoid>()?.let { it.enabled && it.active() } == true

    private class Seen(
        val projectile: Projectile,
        val threat: DodgePlanner.Threat,
        val gap: Double,
    )

    private fun tick(
        mc: Minecraft,
        player: LocalPlayer,
    ) {
        drive.beginTick()
        flown = false
        if (ServerQueue.inQueue || player.isSpectator) return
        val level = mc.level ?: return
        val fly = ModuleManager.get<ElytraFly>()
        val d = drive.drive(fly)
        val limits = if (fly != null && d != null) drive.limits(player, fly, d) else null
        val flying = d != null && limits != null && !player.onGround() && !player.isInLiquid && !player.isPassenger
        val ours = Vec3(player.x - player.xo, player.y - player.yo, player.z - player.zo)
        val keys = ElytraDrive.keysHeld(mc.options)
        val holdsStill = d == ElytraDrive.Drive.LENT || drive.holds(fly, d)
        val others = avoidActive()
        val rest = DodgeState.rest(holdsStill, keys, others, state.phase, ours)
        val box = player.boundingBox
        val seen = if (flying) watch(player, level, box, rest) else emptyList()
        val threats = seen.map { it.threat }
        val spot = state.spot
        val sight =
            DodgeState.Sight(
                input = keys,
                flying = flying,
                busy = ModuleManager.get<SpearGun>()?.chasing() == true,
                danger = planner.danger(box, rest, threats),
                position = player.position(),
                othersActive = others,
                spotThreatened = spot != null && planner.danger(box.move(spot.subtract(player.position())), Vec3.ZERO, threats) != DodgePlanner.Danger.CLEAR,
                steerable = limits != null,
                settled = !drive.holds(fly, d) || (ElytraHelper.boosted(player) && ours.length() < ElytraDrive.STILL),
            )
        val config =
            DodgeState.Config(
                idleTicks = if (onlyWhenIdle.value) IDLE_TICKS else 0,
                flyBack = flyBack.value,
                toSpot = holdsStill && !keys,
                arrive = if (d == ElytraDrive.Drive.LENT) ReturnHoming.ARRIVE else ElytraDrive.GRIM_ARRIVE,
            )
        val before = state.phase
        val act = state.tick(config, sight)
        val band = fly?.let { drive.band(player, it, minHeight.value.toDouble(), maxHeight.value.toDouble()) }
        if (fly != null && band != null) {
            FleeHeights.claim(this, if (state.phase != DodgeState.Phase.IDLE) band.first..band.second else null)
            fly.heights = FleeHeights.claimed
        }
        if (state.event == DodgeState.Event.DODGED) {
            planner.reset()
            clearance.reset()
            drive.remember(RotationManager.cameraYaw(player), RotationManager.cameraPitch(player))
        }
        if (state.phase == DodgeState.Phase.DODGE && before != DodgeState.Phase.DODGE) rocketFired = false
        if (fly != null && d != null && limits != null && band != null) {
            when (act) {
                DodgeState.Act.DODGE -> dodgeStep(player, level, fly, d, limits, band, box, ours, rest, threats)
                DodgeState.Act.RETURN -> state.spot?.let { drive.home(player, fly, d, clearance, it, limits, band) }
                DodgeState.Act.STOP -> if (d == ElytraDrive.Drive.LENT) fly.steer(Vec3.ZERO) else drive.restore()
                DodgeState.Act.NONE -> {}
            }
        }
        // Over: a glide turns back the way it was going, unless ElytraAvoid or your keys are flying it now.
        if (before != DodgeState.Phase.IDLE && state.phase == DodgeState.Phase.IDLE && d == ElytraDrive.Drive.VIEW) {
            if (others || keys) drive.forgetView() else drive.restore()
        }
        note(player, seen)
    }

    /** Watched projectiles near enough to matter, nearest way first. */
    private fun watch(
        player: LocalPlayer,
        level: Level,
        box: AABB,
        rest: Vec3,
    ): List<Seen> {
        val still = { k: Int -> rest.scale(k.toDouble()) }
        val out = ArrayList<Seen>()
        for (p in level.getEntitiesOfClass(Projectile::class.java, box.inflate(SCAN_RANGE))) {
            if (!ProjectileThreat.watched(player, p, allProjectiles.value, ignoreOwn.value, ignoreFriends.value)) continue
            if (p.deltaMovement.lengthSqr() < ProjectileThreat.MIN_SPEED_SQ) continue
            val threat = DodgePlanner.Threat(ProjectileThreat.path(level, p, lookAhead.value), own = p.owner === player)
            val gap = ProjectileThreat.gap(threat.path, box, still, threat.own)
            if (gap <= WATCH_GAP) out += Seen(p, threat, gap)
        }
        out.sortBy { it.gap }
        return out.take(MAX_THREATS)
    }

    private fun dodgeStep(
        player: LocalPlayer,
        level: Level,
        fly: ElytraFly,
        d: ElytraDrive.Drive,
        limits: Pair<Double, Double>,
        band: Pair<Double, Double>,
        box: AABB,
        ours: Vec3,
        rest: Vec3,
        threats: List<DodgePlanner.Threat>,
    ) {
        val (h, v) = limits
        val mode = fly.mode.current
        val boosted = ElytraHelper.boosted(player)
        // A Grim or Firework dodge with no rocket attached answers slowly or not at all: one rocket, once per dodge.
        if (!rocketFired && !boosted && fly.rockets.value && !fly.chestFlying(player) && (mode == ElytraDrive.MODE_GRIM || mode == MODE_FIREWORK)) {
            rocketFired = true
            ElytraHelper.useRocket(player, fly.preferOffhand.value, fly.silentSwap.value)
        }
        val rtt = ceil(NetworkModel.rttMs() / NetworkModel.tickMs()).toInt()
        val glide = max(ElytraDrive.MIN_GLIDE, hypot(ours.x, ours.z))
        val response = DodgePlanner.responseFor(mode, boosted, limits, glide, RotationManager.cameraYaw(player).toDouble(), rtt) ?: return
        val cells = FlightClearance.LevelCells(level)
        val move =
            planner.dodge(box, ours, rest, threats, response, band.first, band.second) { off ->
                FlightClearance.sweep(cells, box, off) >= 1.0 && drive.loaded(player, off, h, d == ElytraDrive.Drive.LENT)
            } ?: return
        var step = drive.clear(player, fly, d, clearance, move, h, v, h * DodgePlanner.SAFE_TICKS)
        if (d == ElytraDrive.Drive.LENT) {
            // Level off before the band's edge, as ElytraFly's own climb and dive keys do.
            val up = max(0.0, (band.second - player.y) / FleeHeights.LEVEL_OFF_TICKS)
            val down = max(0.0, (player.y - band.first) / FleeHeights.LEVEL_OFF_TICKS)
            step = Vec3(step.x, min(step.y, up).coerceAtLeast(-down), step.z)
        }
        drive.fly(fly, d, step, v)
        flown = true
    }

    private fun note(
        player: LocalPlayer,
        seen: List<Seen>,
    ) {
        if (!notify.value) return
        when (state.event) {
            DodgeState.Event.DODGED -> {
                if (player.tickCount - lastNotedAt in 0 until NOTE_TICKS) return
                lastNotedAt = player.tickCount
                val p = seen.firstOrNull()?.projectile
                val what = if (p == null || p is AbstractArrow) "an arrow" else "a projectile"
                val from = p?.owner?.name?.string?.let { " from §f$it" } ?: ""
                CommandManager.chat("§5[ArrowAvoid] §rdodging $what$from")
            }

            DodgeState.Event.GAVE_UP -> CommandManager.chat("§5[ArrowAvoid] §rcould not get back to the spot, holding here")

            null -> {}
        }
    }

    private companion object {
        /** Ticks with no movement input before Only When Idle lets it dodge. */
        const val IDLE_TICKS = 20

        /** Projectiles are looked for this far out, and kept while their way comes within [WATCH_GAP]. */
        const val SCAN_RANGE = 64.0
        const val WATCH_GAP = 16.0
        const val MAX_THREATS = 8

        /** A dodge is announced at most this often (5 s). */
        const val NOTE_TICKS = 100

        /** After ElytraAvoid and TrailFollower (HIGH), before ElytraFly (NORMAL), which reads the input. */
        const val INPUT_PRIORITY = 50
        const val MODE_FIREWORK = "Firework"
    }
}
