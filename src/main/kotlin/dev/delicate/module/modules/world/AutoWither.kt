package dev.delicate.module.modules.world

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.player.AutoNameTag
import dev.delicate.module.modules.render.Freecam
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.ActionScheduler
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.NcpModel
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.player.AirClick
import dev.delicate.util.player.AirTrial
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.ClickAcks
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.world.wither.WitherFail
import dev.delicate.util.world.wither.WitherJob
import dev.delicate.util.world.wither.WitherLayout
import dev.delicate.util.world.wither.WitherPlanner
import dev.delicate.util.world.wither.WitherRules
import dev.delicate.util.world.wither.WitherSite
import dev.delicate.util.world.wither.WitherStep
import dev.delicate.util.world.wither.WitherSupplies
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.Difficulty
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.random.Random

/** Builds withers from soul sand and wither skulls, as far out as AirPlace reaches, and waits for AutoNameTag to name each one. */
class AutoWither :
    Module(
        name = "AutoWither",
        description = "Builds withers where you look, in mid-air with AirPlace, and lets AutoNameTag name each one",
        category = Category.WORLD,
    ) {
    val page = pages(PAGE_GENERAL, PAGE_RENDER)

    private val orientation =
        enum("Orientation", WitherSite.Orientation.labels, 0, ORIENTATION_INFO).on(page, PAGE_GENERAL)

    private val priority =
        enum("Priority", WitherSite.Priority.labels, 0, PRIORITY_INFO).on(page, PAGE_GENERAL)

    private val range =
        float("Range", "How far from your eyes the wither may go. Your reach caps it, as it caps AirPlace, and so does AutoNameTag's Range while it names withers", 6f, 1f, 6f)
            .on(page, PAGE_GENERAL)

    private val minRange = float("Min Range", "Keep every block at least this far from your eyes", 0f, 0f, 4f).on(page, PAGE_GENERAL)

    private val mode = enum("Mode", MODES, 0, "Strict waits for the turn, Packet does not").on(page, PAGE_GENERAL)

    private val rotateSpeed = float("Rotate Speed", "Degrees per tick while aiming", 120f, 20f, 180f).on(page, PAGE_GENERAL)

    private val silent = bool("Silent", "Swap slots by packet only, leaving your visible hand unchanged", true).on(page, PAGE_GENERAL)

    private val placeDelay =
        int("Place Delay", "Ticks between blocks. 0 places as fast as the AntiCheat module allows", 0, 0, 10).on(page, PAGE_GENERAL)

    private val disableWhenDone =
        bool("Disable When Done", "Turn off after one wither. Off keeps building until you run out", true).on(page, PAGE_GENERAL)

    private val witherDelay =
        int("Wither Delay", "Ticks to wait before starting the next wither", 0, 0, 100).on(page, PAGE_GENERAL) { !disableWhenDone.value }

    private val refill =
        bool("Refill Hotbar", "Bring soul sand, soul soil, skulls and renamed name tags down from your inventory when the hotbar runs out", true)
            .on(page, PAGE_GENERAL)

    private val render = bool("Render", "Show where the wither will go", true).on(page, PAGE_RENDER)

    private val shapeOverride =
        enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape for these boxes, or the client's own").on(page, PAGE_RENDER) { render.value }

    private val color =
        color("Color", "Where blocks still have to go", ModColor(r = 119, g = 68, b = 255, a = 160)).on(page, PAGE_RENDER) { render.value }

    private enum class Stage { IDLE, BUILD, SPAWN, NAME, COOL }

    private var stage = Stage.IDLE

    /** The wither being built, or null between them. */
    private var job: WitherJob? = null

    /** The world and player it was switched on with: a new world or a respawn ends the job. */
    private var home: Level? = null
    private var owner: LocalPlayer? = null

    /**
     * Ticks in this stage; with no way forward; with nothing to click and nothing on its way; before the next block
     * (Place Delay); and before looking for a spot again.
     */
    private var stageTicks = 0
    private var stuckTicks = 0
    private var idleTicks = 0
    private var cooldown = 0
    private var scanIn = 0

    /** Withers built since it was switched on, withers in a row given up on, and clicks that really went out. */
    private var built = 0
    private var failsInRow = 0
    private var clicks = 0

    /** Until this tick the server may still show a Swap click's hands swapped, so the hotbar isn't read. */
    private var settlesAt = -1

    /** A probe's slot is held on the server, and the slot its block is in. */
    private var probeHeld = false
    private var probeSlot = -1

    /** The new wither, while AutoNameTag names it, and every wither built this time, to warn before they break out. */
    private var wither: WitherBoss? = null
    private val ours = ArrayList<WitherBoss>()
    private val warned = HashSet<Int>()

    /** Spots that kept something in the way, left alone until it is switched off. */
    private val skip = HashSet<WitherLayout>()

    /** Withers left unfinished when you moved off, tried first next time. Kept until you change worlds. */
    private val unfinished = ArrayDeque<WitherLayout>()

    /** A block this clicked into mid-air stayed, so the server keeps them. Kept until you change worlds. */
    private var airKept = false

    /** A wither has been handed to AutoNameTag, so running out of name tags now means stopping. */
    private var namedOne = false

    /** Notices said once until you change worlds, not again on every wither when each is its own switch-on. */
    private var toldTagLimit = false
    private var toldUnnamed = false
    private val toldTags = HashSet<String>()

    private var infoText: String? = null
    private val random = Random.Default

    private var noRoom = ""
    private var waitReason: String? = null
    private var waitingFor: String? = null
    private var waitTicks = 0

    override val info: String?
        get() = infoText

    override fun onEnable() {
        forget()
        val player = mc.player
        val level = mc.level
        if (player == null || level == null || !canStart(level, player)) {
            disable()
            return
        }
        home = level
        owner = player
        tellAboutTags(level, player)

        onEvent<PreTickEvent> { event -> onTick(event) }
        onEvent<RenderWorldEvent> { event -> onRender(event) }
    }

    override fun onDisable() {
        ModuleManager.get<AutoNameTag>()?.prefer(null)
        forget()
    }

    override fun onReset(reason: ResetReason) {
        // Unfinished withers and what the server allows belong to the world they were found in.
        unfinished.clear()
        airKept = false
        toldTagLimit = false
        toldUnnamed = false
        toldTags.clear()
        namedOne = false
        if (enabled) disable() else forget()
    }

    private fun forget() {
        stage = Stage.IDLE
        job = null
        home = null
        owner = null
        wither = null
        stageTicks = 0
        stuckTicks = 0
        idleTicks = 0
        cooldown = 0
        scanIn = 0
        built = 0
        failsInRow = 0
        settlesAt = -1
        // A probe's slot held on the server goes back at once, not ten ticks after the module stops.
        releaseProbe()
        clicks = 0
        infoText = null
        ours.clear()
        warned.clear()
        skip.clear()
        waitReason = null
        waitingFor = null
        waitTicks = 0
    }

    /** Whether there is anything to build with here; says why not. */
    private fun canStart(
        level: Level,
        player: LocalPlayer,
    ): Boolean {
        if (player.isSpectator || !player.abilities.mayBuild) {
            say("You can't build here.")
            return false
        }
        if (level.difficulty == Difficulty.PEACEFUL) {
            say(MSG_PEACEFUL)
            return false
        }

        val body = WitherSupplies.count(player, WitherSupplies::isBody)
        val heads = WitherSupplies.count(player, WitherSupplies::isHead)
        val enough = if (player.hasInfiniteMaterials()) body > 0 && heads > 0 else body >= WitherSupplies.BODY && heads >= WitherSupplies.HEADS
        if (enough) return true
        val skulls = if (heads == 1) "skull" else "skulls"
        say("It needs ${WitherSupplies.BODY} soul sand or soul soil and ${WitherSupplies.HEADS} wither skeleton skulls, and you have $body soul sand and $heads $skulls.")
        return false
    }

    /** Says up front, once until you change worlds, when AutoNameTag won't name these withers or will spend tags on other mobs. */
    private fun tellAboutTags(
        level: Level,
        player: LocalPlayer,
    ) {
        val tagger = ModuleManager.get<AutoNameTag>() ?: return
        if (!tagger.enabled) return
        val hasTags = WitherSupplies.count(player, AutoNameTag::isRenamedTag) > 0
        val near = player.boundingBox.inflate(MOB_WARN_RADIUS)
        val message =
            when {
                !tagger.names(EntityType.WITHER) -> if (hasTags) "AutoNameTag isn't set to name withers. Tick Wither in its Entities, or turn All Mobs back on." else null
                !hasTags -> "AutoNameTag has no renamed name tag, so these withers won't be named."
                !tagger.namesEveryMob() -> null
                level.getEntitiesOfClass(LivingEntity::class.java, near) { it !is Player && it !is ArmorStand && it !is WitherBoss && it.isAlive && !it.hasCustomName() }.isEmpty() -> null
                else -> "AutoNameTag names every mob, so the mobs around you will use up name tags too. Turn off its All Mobs and pick Wither to keep them for withers."
            } ?: return
        if (toldTags.add(message)) say(message)
    }

    private fun onTick(event: PreTickEvent) {
        val player = event.mc.player ?: return
        val level = event.mc.level ?: return
        // A new world or a respawn: the reset that would switch this off only comes at the end of the tick.
        if (level !== home || player !== owner) return disable()
        waitReason = null
        warnBlasts(player)

        val acting = stage == Stage.IDLE || stage == Stage.BUILD
        if (acting && (paused(player) || player.tickCount <= settlesAt)) {
            hold()
        } else {
            when (stage) {
                Stage.IDLE -> idle(level, player)
                Stage.BUILD -> build(level, player)
                Stage.SPAWN -> spawn(level, player)
                Stage.NAME -> name(player)
                Stage.COOL -> cool()
            }
        }
        if (enabled) infoText = describe(player)
        sayWhenStuck()
    }

    /** Looks for a spot, now and again while there is none. */
    private fun idle(
        level: Level,
        player: LocalPlayer,
    ) {
        if (player.isSpectator || !player.abilities.mayBuild) {
            say("You can't build here.")
            return disable()
        }

        // Soul sand and skulls first: with those gone too, running out of name tags isn't the news.
        val naming = namer(player) != null
        if (!supplied(player, WitherSupplies.BODY, WitherSupplies.HEADS, if (naming) 1 else 0)) return
        val tagger = ModuleManager.get<AutoNameTag>()
        if (namedOne && !naming && tagger != null && tagger.enabled && tagger.names(EntityType.WITHER)) {
            val after = if (built > 0) " after $built ${withers(built)}" else ""
            say("Out of renamed name tags$after. Turn off AutoNameTag to keep building withers unnamed.")
            return disable()
        }

        // Not mid-flight: the blocks would be out of reach before the last one went on.
        if (player.deltaMovement.horizontalDistance() > MAX_START_SPEED) return
        if (scanIn > 0) {
            scanIn--
            waitFor(noRoom)
            return
        }

        val choosing = rules(level, player, choosing = true)
        val blasts = WitherSite.blasts(level, player, range.value + BLAST_RADIUS, SOON + 8 * AirTrial.pingTicks(player))
        // An unfinished wither first, if it still fits every limit a new one would, AutoNameTag's reach and blasts included.
        val resumed =
            unfinished.firstOrNull { old ->
                blasts.none { it.distanceTo(old.anchor) < BLAST_RADIUS } && WitherPlanner.plan(level, player, old, choosing).let { it.plan != null && it.fail == null }
            }
        if (resumed != null) {
            unfinished.remove(resumed)
            return start(level, player, resumed, resumed = true)
        }

        val result =
            WitherSite.find(
                level,
                player,
                choosing,
                WitherSite.Priority.of(priority.current),
                WitherSite.Orientation.of(orientation.current),
                random,
                skip,
                blasts,
                BLAST_RADIUS,
            )
        val found = result.found
        if (found == null) {
            scanIn = RESCAN
            noRoom = if (result.blasted) "Waiting for the wither nearby to break out." else noRoomMessage(result.fail)
            waitFor(noRoom)
            return
        }

        if (result.tagLimited && !toldTagLimit && tagger != null) {
            toldTagLimit = true
            say("Withers go within ${tagger.reach.toInt()} blocks so AutoNameTag can name them. Raise its Range to build farther.")
        }
        start(level, player, found.layout)
    }

    private fun start(
        level: Level,
        player: LocalPlayer,
        chosen: WitherLayout,
        resumed: Boolean = false,
    ) {
        job = WitherJob(chosen, resumed)
        enter(Stage.BUILD)
        build(level, player)
    }

    /** Places the next blocks the server is ready for. */
    private fun build(
        level: Level,
        player: LocalPlayer,
    ) {
        val job = job ?: return restart()
        val layout = job.layout
        if (!airKept && job.airCells.any { job.confirmed(level, it) }) airKept = true
        if (lostAnswer(level, player, job)) return

        val outcome = WitherPlanner.plan(level, player, layout, rules(level, player, choosing = false))
        val plan = outcome.plan ?: return stuck(player, level, job, outcome.fail)
        stuckTicks = 0

        // A probe's click waiting on the aim keeps its server-only slot. Once sent, the hold is released on a tick of
        // its own, so no click is judged against the inert hand.
        if (probeHeld && probeSlot >= 0 && ActionScheduler.hasPending(this)) InventoryManager.holdServerSlot(this, probeSlot)
        if (plan.probe == null && probeHeld && !ActionScheduler.hasPending(this)) return releaseProbe()

        val heads = plan.steps.count { layout.isHead(it.cell) }
        if (!supplied(player, plan.steps.size - heads, heads, if (namer(player) != null) 1 else 0)) return
        // Strict direction picks faces from where you stand, and a click goes a tick after it is aimed.
        val moving = player.deltaMovement.horizontalDistance() > MAX_BUILD_SPEED || (!player.onGround() && kotlin.math.abs(player.deltaMovement.y) > MAX_FALL)
        if (AntiCheatConfig.strictDirection && moving) {
            hold()
            return waitFor("Stand still to finish the wither at $layout.")
        }
        val pending = ActionScheduler.hasPending(this)
        if (pending && RotationManager.isOutranked(this)) return waitFor("Waiting for another module to let go of your aim.")
        if (cooldown > 0) {
            cooldown--
            return
        }

        // While the server hasn't kept a mid-air block, nothing else goes until it has answered the probe.
        val air = ModuleManager.get<AirPlace>()
        val proven = airKept || air?.proven() == true
        if (plan.probe == null && !proven && job.airCells.any { job.inFlight(level, it) }) return

        val before = clicks
        var submitted = false
        for (step in if (pending) emptyList() else plan.steps) {
            // The first mid-air block goes out alone, so a server that takes it back strands nothing.
            if (plan.probe != null && step.cell != plan.probe) break
            if (!job.ready(level, step, plan.probe != null)) continue

            if ((job.attempts[step.cell] ?: 0) >= MAX_ATTEMPTS) {
                say("The server keeps taking back the block at ${at(step.cell)}. The area may be protected.")
                return abandon(layout)
            }
            val target = targetFor(level, player, air, layout, step) ?: continue
            val head = layout.isHead(step.cell)
            val slot = WitherSupplies.hotbarSlot(player, if (head) WitherSupplies::isHead else WitherSupplies::isBody) ?: return
            // Said only once the wait outlasts the slot's settle: another module holding the hand, such as a mining tool.
            if (plan.probe != null && !readyToProbe(slot)) return waitFor("Waiting for another module to let go of your hotbar.")
            val last = head && job.finalSkull(level, step.cell)
            place(level, player, layout, target, slot, air, last, probe = plan.probe != null)
            submitted = true
            if (ActionScheduler.hasPending(this) || cooldown > 0 || last || stage != Stage.BUILD) break
        }
        // A combat module holding the head drops the click: wait for it rather than count the tick as stuck.
        if (submitted && clicks == before && RotationManager.isOutranked(this)) return waitFor("Waiting for another module to let go of your aim.")

        // Nothing went out and nothing is on its way that might change that. A click BlockPlacer dropped doesn't count.
        if (clicks != before || layout.cells.any { job.inFlight(level, it) }) {
            idleTicks = 0
        } else if (++idleTicks > IDLE_LIMIT + 4 * AirTrial.pingTicks(player)) {
            say("The wither at $layout can't be finished from here.")
            abandon(layout)
        }
    }

    /** A click the server never answered. Sending it again could put a second block beside the first, so it stops instead. */
    private fun lostAnswer(
        level: Level,
        player: LocalPlayer,
        job: WitherJob,
    ): Boolean {
        if (!job.lostAnswer(level, player.tickCount, ANSWER_LIMIT + 4 * AirTrial.pingTicks(player))) return false
        say("The server stopped answering, so it's switching off.")
        disable()
        return true
    }

    /** The click for [step]: on the face the plan picked, or into mid-air through AirPlace. */
    private fun targetFor(
        level: Level,
        player: LocalPlayer,
        air: AirPlace?,
        layout: WitherLayout,
        step: WitherStep,
    ): PlacementTarget? {
        val support = step.support ?: return air?.airClickFor(level, player, step.cell)?.takeIf { it.pos == step.cell }
        val face = step.face ?: return null
        if (AntiCheatConfig.ncp && !NcpModel.blockVisible(level, player, support)) return null
        val hit = Vec3.atCenterOf(support).add(face.unitVec3.scale(0.5))
        // A skull only needs its own small box clear, as the server and Grim check, not the whole cell BlockPlacer would want.
        return PlacementTarget(step.cell, support, face, hit, passable = layout.isHead(step.cell))
    }

    private fun place(
        level: Level,
        player: LocalPlayer,
        layout: WitherLayout,
        target: PlacementTarget,
        slot: Int,
        air: AirPlace?,
        last: Boolean,
        probe: Boolean,
    ) {
        BlockPlacer.submit(
            owner = this,
            target = target,
            hand = InteractionHand.MAIN_HAND,
            mode = if (mode.value == MODE_STRICT) PlaceMode.STRICT else PlaceMode.PACKET,
            priority = ROTATION_PRIORITY,
            speed = rotateSpeed.value,
            silentSlot = slot,
            // A probe goes from the server-only slot readyToProbe settled, Silent or not.
            serverSlot = probe || silent.value,
            onPlaced = { placed(level, player, layout, target, air, last) },
        )
    }

    private fun placed(
        level: Level,
        player: LocalPlayer,
        layout: WitherLayout,
        target: PlacementTarget,
        air: AirPlace?,
        last: Boolean,
    ) {
        val job = job
        if (job == null || job.layout != layout || stage != Stage.BUILD) return

        val cell = target.pos
        val click = ClickAcks.last(level)
        job.record(cell, click, player.tickCount, target.air != null)
        clicks++
        cooldown = placeDelay.value
        if (target.air != null) {
            air?.sent(level, player, target)
            if (target.air == AirClick.SWAP) settlesAt = player.tickCount + SWAP_SETTLE + AirTrial.pingTicks(player)
        }
        if (!last) return

        // The spawn empties the cells on purpose, which AirPlace mustn't take for the server refusing its block.
        air?.cleared(cell)
        job.finalCell = cell
        job.finalClick = click
        job.answeredAt = -1
        job.noteWithers(level)
        enter(Stage.SPAWN)
    }

    /** Why the wither being built can't go on, and what to do about it. */
    private fun stuck(
        player: LocalPlayer,
        level: Level,
        job: WitherJob,
        fail: WitherFail?,
    ) {
        val layout = job.layout
        // Clicks still on their way: only their answers tell whether anything of ours stands there.
        if (layout.cells.any { job.inFlight(level, it) }) return hold()
        // Nothing of ours stands there, so nothing is lost by looking again.
        if (layout.cells.none { job.ours(level, it) }) return restart()

        when (fail) {
            WitherFail.REACH -> {
                hold()
                if (layout.anchor.distanceTo(player.eyePosition) <= LEASH) {
                    return waitFor(if (player.isCrouching) "Stand up to finish the wither at $layout." else "Get back within reach of the wither at $layout.")
                }
                remember(layout)
                if (disableWhenDone.value) {
                    say("You moved away from the wither at $layout, so it's left unfinished and switching off.")
                    return disable()
                }
                say("You moved away from the wither at $layout, so it's left unfinished.")
                restart()
            }

            WitherFail.SUPPORT, WitherFail.FACE -> {
                hold()
                val airPlace = ModuleManager.get<AirPlace>()
                if (fail == WitherFail.SUPPORT && airPlace != null && !airPlace.enabled && !AntiCheatConfig.ncp) {
                    return waitFor("Turn AirPlace back on to finish the wither at $layout.")
                }
                if (++stuckTicks <= STUCK_LIMIT) {
                    return waitFor(if (fail == WitherFail.FACE) "Stand higher to finish the wither at $layout." else "Waiting for a way to finish the wither at $layout.")
                }
                val refused = fail == WitherFail.SUPPORT && airPlace?.enabled == true
                say(if (refused) "The server takes back blocks placed in mid-air, so the wither at $layout can't be finished." else "The wither at $layout can't be finished from here.")
                remember(layout)
                abandon(layout)
            }

            else -> {
                hold()
                if (++stuckTicks <= STUCK_LIMIT) return waitFor("Waiting for room to finish the wither at $layout.")
                say("Something is in the way of the wither at $layout.")
                abandon(layout)
            }
        }
    }

    /** Waits for the server's answer to the last skull, then for the wither it calls. */
    private fun spawn(
        level: Level,
        player: LocalPlayer,
    ) {
        val job = job ?: return restart()
        val layout = job.layout
        val cell = job.finalCell ?: return enter(Stage.BUILD)
        stageTicks++

        val found = job.newWither(level)
        if (found != null) return spawned(found)

        val ping = AirTrial.pingTicks(player)
        if (!ClickAcks.answered(level, job.finalClick)) {
            if (stageTicks > ANSWER_LIMIT + 4 * ping) {
                say("The server stopped answering, so it's switching off.")
                disable()
            }
            return
        }
        if (job.answeredAt < 0) job.answeredAt = stageTicks
        val since = stageTicks - job.answeredAt

        // The spawn empties every cell. The ones the click didn't touch may come a moment after its answer.
        if (layout.cells.count { level.getBlockState(it).isAir } >= CLEARED_CELLS) {
            if (since >= SPAWN_WAIT + 2 * ping) spawned(null)
            return
        }
        if (since < SETTLE + ping) return

        // The server took the last skull back: put it on again.
        if (!WitherPlanner.isHead(level.getBlockState(cell))) return enter(Stage.BUILD)

        if (since >= SPAWN_WAIT + 2 * ping) {
            say(if (level.difficulty == Difficulty.PEACEFUL) MSG_PEACEFUL else "The wither didn't spawn, so the server may not allow it here.")
            disable()
        }
    }

    private fun spawned(wither: WitherBoss?) {
        built++
        failsInRow = 0
        if (wither != null) ours.add(wither)

        val player = owner
        // A tag left only in the inventory is brought down while it waits; that is no reason to skip naming.
        val tagger = if (player != null) namer(player) else null
        if (wither != null && tagger != null && !wither.hasCustomName()) {
            this.wither = wither
            namedOne = true
            tagger.prefer(wither)
            hold()
            return enter(Stage.NAME)
        }
        done()
    }

    /** Leaves the head and hotbar to AutoNameTag until the new wither has its name, or that stops being possible. */
    private fun name(player: LocalPlayer) {
        stageTicks++
        val wither = wither
        val tagger = ModuleManager.get<AutoNameTag>()
        val alive = wither != null && wither.isAlive && !wither.isRemoved
        val waiting =
            alive &&
                tagger != null &&
                !wither.hasCustomName() &&
                tagger.enabled &&
                tagger.names(wither.type) &&
                stageTicks <= NAME_WAIT + 2 * AirTrial.pingTicks(player)
        if (waiting) {
            // A tag left in the inventory comes down to the hotbar, where AutoNameTag looks.
            if (!tagger.ready()) supplied(player, 0, 0, 1)
            return
        }

        tagger?.prefer(null)
        if (alive && tagger != null && !wither.hasCustomName() && !toldUnnamed) {
            toldUnnamed = true
            val where = at(wither.blockPosition())
            val why =
                when {
                    !tagger.enabled -> "AutoNameTag was switched off"
                    !tagger.names(wither.type) -> "AutoNameTag isn't set to name withers"
                    tagger.tagged(wither) -> "the server didn't take the name tag. It may not allow name tags from that far, so try a lower AutoNameTag Range"
                    WitherSupplies.count(player, AutoNameTag::isRenamedTag) == 0 -> "you're out of renamed name tags"
                    !tagger.ready() -> "no renamed name tag was in your hotbar"
                    !tagger.reaches(player, wither.boundingBox) -> "it was out of AutoNameTag's reach"
                    else -> "another module held your aim or hotbar until it was too late"
                }
            say("The wither at $where wasn't named: $why.")
        }
        done()
    }

    private fun done() {
        job = null
        wither = null
        if (!disableWhenDone.value) return enter(Stage.COOL)

        // Switching off here also ends the warning before it breaks out, so give it now while you're close.
        val player = owner
        val last = ours.lastOrNull()
        if (player != null && last != null && last.isAlive && last.distanceTo(player) <= WARN_RADIUS) {
            say("The wither at ${at(last.blockPosition())} breaks out in ${(last.invulnerableTicks + 19) / 20} seconds.")
        }
        disable()
    }

    private fun cool() {
        if (++stageTicks >= witherDelay.value) enter(Stage.IDLE)
    }

    private fun enter(next: Stage) {
        stage = next
        stageTicks = 0
        stuckTicks = 0
        idleTicks = 0
    }

    /** Drops the wither being built and looks for another spot. */
    private fun restart() {
        job = null
        hold()
        enter(Stage.IDLE)
    }

    /** Gives up on [layout] for good, and on the whole job after a few in a row. */
    private fun abandon(layout: WitherLayout) {
        skip.add(layout)
        if (++failsInRow >= MAX_FAILS) {
            say("$MAX_FAILS withers in a row couldn't be finished, so it's switching off.")
            return disable()
        }
        restart()
    }

    private fun remember(layout: WitherLayout) {
        unfinished.remove(layout)
        unfinished.addFirst(layout)
        while (unfinished.size > UNFINISHED_KEPT) unfinished.removeLast()
    }

    /** Lets go of the head and any click waiting on it. */
    private fun hold() {
        ActionScheduler.cancel(this)
        RotationManager.withdraw(this)
        if (probeHeld) releaseProbe()
    }

    private fun releaseProbe() {
        InventoryManager.releaseServerSlot(this)
        probeHeld = false
        probeSlot = -1
    }

    /** Readies a probe the server may refuse: its block in the server's hand alone for a few ticks first ([InventoryManager.settled]). */
    private fun readyToProbe(slot: Int): Boolean {
        probeHeld = true
        probeSlot = slot
        return InventoryManager.settled(this, slot)
    }

    /** Dead, eating, a chest open, or Freecam holding your position back: no clicks for now. */
    private fun paused(player: LocalPlayer): Boolean {
        if (!player.isAlive || player.isUsingItem || player.containerMenu !== player.inventoryMenu) return true
        val freecam = ModuleManager.get<Freecam>() ?: return false
        return freecam.enabled && freecam.active && freecam.holdPackets.value
    }

    /** Warns once per wither built this time when it is about to break out near you. */
    private fun warnBlasts(player: LocalPlayer) {
        ours.removeIf { !it.isAlive || it.isRemoved }
        for (wither in ours) {
            val left = wither.invulnerableTicks
            if (left !in 1..WARN_TICKS || wither.distanceTo(player) > WARN_RADIUS || !warned.add(wither.id)) continue
            say("The wither at ${at(wither.blockPosition())} breaks out in ${(left + 19) / 20} ${if (left <= 20) "second" else "seconds"}.")
        }
    }

    /** AutoNameTag, when it is on, names withers and you carry a renamed name tag. */
    private fun namer(player: LocalPlayer): AutoNameTag? = ModuleManager
        .get<AutoNameTag>()
        ?.takeIf { it.enabled && it.names(EntityType.WITHER) && WitherSupplies.count(player, AutoNameTag::isRenamedTag) > 0 }

    /**
     * The planner's view of this tick. Choosing a spot stays a little inside Range, Min Range and AutoNameTag's reach;
     * once a wither is started only your reach matters.
     */
    private fun rules(
        level: Level,
        player: LocalPlayer,
        choosing: Boolean,
    ): WitherRules {
        val air = ModuleManager.get<AirPlace>()
        return WitherRules.at(
            level,
            player,
            range = if (choosing) range.value.toDouble() else Double.MAX_VALUE,
            minRange = if (choosing) minRange.value.toDouble() else 0.0,
            margin = if (choosing) CHOOSE_MARGIN else 0.0,
            airOk = air?.available() == true,
            airProven = airKept || air?.proven() == true,
            inFlight = { pos -> job?.inFlight(level, pos) == true },
            tagRange = if (choosing) namer(player)?.reach else null,
            sinkTicks = SINK_TICKS + 2 * AirTrial.pingTicks(player),
            cached = choosing,
        )
    }

    /**
     * Whether the hotbar holds what the next [body] soul sand, [heads] skulls and [tags] name tags need. Brings stacks
     * down from the inventory, and stops when there isn't enough.
     */
    private fun supplied(
        player: LocalPlayer,
        body: Int,
        heads: Int,
        tags: Int,
    ): Boolean {
        val infinite = player.hasInfiniteMaterials()
        val haveBody = WitherSupplies.count(player, WitherSupplies::isBody)
        val haveHeads = WitherSupplies.count(player, WitherSupplies::isHead)
        if (body > 0 && (haveBody == 0 || (!infinite && haveBody < body))) return runOut("soul sand and soul soil")
        if (heads > 0 && (haveHeads == 0 || (!infinite && haveHeads < heads))) return runOut("wither skeleton skulls")

        val missing =
            when {
                body > 0 && WitherSupplies.hotbarSlot(player, WitherSupplies::isBody) == null -> WitherSupplies::isBody to "soul sand"
                heads > 0 && WitherSupplies.hotbarSlot(player, WitherSupplies::isHead) == null -> WitherSupplies::isHead to "wither skeleton skulls"
                tags > 0 && WitherSupplies.hotbarSlot(player, AutoNameTag::isRenamedTag) == null -> AutoNameTag::isRenamedTag to "a renamed name tag"
                else -> return true
            }
        waitFor(WitherSupplies.fetch(player, missing.first, missing.second, refill.value))
        return false
    }

    private fun runOut(what: String): Boolean {
        say(if (built > 0) "Out of $what after $built ${withers(built)}." else "Not enough $what for a wither.")
        disable()
        return false
    }

    /** What the ArrayList shows: "Waiting" while stuck, else how many more withers the materials make. */
    private fun describe(player: LocalPlayer): String? {
        if (waitReason != null) return "Waiting"
        if (player.hasInfiniteMaterials()) return null
        return WitherSupplies.withersLeft(player, namer(player) != null).toString()
    }

    private fun noRoomMessage(fail: WitherFail?): String {
        val air = ModuleManager.get<AirPlace>()
        val uprightOnly = orientation.current == WitherSite.Orientation.UPRIGHT.label
        val hint = WitherSite.noRoomHint(fail, AntiCheatConfig.ncp, air?.enabled == true, air?.available() == true, uprightOnly)
        return "No room for a wither within reach. $hint"
    }

    private fun onRender(event: RenderWorldEvent) {
        if (event.phase != RenderPhase.AFTER_ENTITIES || !render.value || stage != Stage.BUILD) return
        val layout = job?.layout ?: return
        val level = mc.level ?: return
        val shape = BoxStyle.shapeFor(shapeOverride.value)
        val paint = color.value

        event.ctx.draw {
            for (cell in layout.cells) {
                if (WitherPlanner.holds(layout, cell, level.getBlockState(cell))) continue
                BoxStyle.draw(this, layout.blockBox(cell), paint.rgb, paint.a / 255f, shape)
            }
        }
    }

    private fun waitFor(reason: String) {
        if (waitReason == null) waitReason = reason
    }

    /** Says what it's waiting on once that has lasted a couple of seconds, then now and again. */
    private fun sayWhenStuck() {
        val reason = waitReason
        if (reason != waitingFor) {
            waitingFor = reason
            waitTicks = 0
        }
        if (reason == null) return
        if (waitTicks++ % WAIT_REPEAT == WAIT_BEFORE_SAYING) say(reason)
    }

    private fun say(message: String) {
        mc.player?.displayClientMessage(Component.literal("§8[§5AutoWither§8] §r$message"), false)
    }

    private fun at(pos: BlockPos): String = "${pos.x}, ${pos.y}, ${pos.z}"

    private fun withers(count: Int): String = if (count == 1) "wither" else "withers"

    private companion object {
        const val PAGE_GENERAL = "General"
        const val PAGE_RENDER = "Render"

        val MODES = listOf("Strict", "Packet")
        const val MODE_STRICT = 0

        /** The rotation world builders use, under every combat module's. */
        const val ROTATION_PRIORITY = CombatPriority.UTILITY

        /** A new spot sits a hair inside each limit: more would cost reach, and a step back only pauses the build. */
        const val CHOOSE_MARGIN = 0.05

        /** Ticks between looks for a spot while there is none. */
        const val RESCAN = 10

        /** Horizontal blocks a tick above which no new wither is started, and, under strict direction, nothing is clicked. */
        const val MAX_START_SPEED = 0.4
        const val MAX_BUILD_SPEED = 0.03
        const val MAX_FALL = 0.08

        /**
         * Ticks a started wither may have no way forward, and (on top of the round trip) nothing to click, before it is
         * abandoned; and a click may go unanswered before it counts as lost.
         */
        const val STUCK_LIMIT = 60
        const val IDLE_LIMIT = 80
        const val ANSWER_LIMIT = 100

        /** Clicks on one cell before the server is taken to refuse it (AutoPortal's), withers given up in a row, unfinished ones kept. */
        const val MAX_ATTEMPTS = 6
        const val MAX_FAILS = 3
        const val UNFINISHED_KEPT = 4

        /** How far you may wander from a wither in progress before it is left. */
        const val LEASH = 16.0

        /**
         * After the last skull's answer: ticks for the cleared blocks to arrive, then for the wither to show up; and
         * how many of the seven cells must read empty.
         */
        const val SETTLE = 5
        const val SPAWN_WAIT = 20
        const val CLEARED_CELLS = 5

        /** Ticks, on top of the round trip, AutoNameTag gets to name a new wither, and before it gets to it (how far it sinks). */
        const val NAME_WAIT = 40
        const val SINK_TICKS = 10

        /** No new wither within this of one breaking out in under [SOON] ticks, on top of the round trip. */
        const val BLAST_RADIUS = 7.0
        const val SOON = 60

        /** A wither of ours this close, this many ticks from breaking out, gets a warning. */
        const val WARN_RADIUS = 10.0
        const val WARN_TICKS = 60

        /** How far around you to look for mobs AutoNameTag would also name. */
        const val MOB_WARN_RADIUS = 16.0

        /** Ticks, on top of your ping, for the server's view of your hands to settle after a Swap click. */
        const val SWAP_SETTLE = 5

        const val WAIT_BEFORE_SAYING = 40
        const val WAIT_REPEAT = 400

        const val MSG_PEACEFUL = "Withers don't spawn on Peaceful."

        const val ORIENTATION_INFO =
            "Upright stands it up, as you would by hand. Flat lays it down, so every block goes on a face you can see. Any takes whichever " +
                "needs fewer blocks in mid-air, upright when they tie, so with the AntiCheat module's Strict Direction on (the default) " +
                "withers on open ground are laid flat"

        const val PRIORITY_INFO =
            "Where to put the wither. Crosshair builds where you look, or as far as you reach when you look at the sky. Furthest and " +
                "Closest go by distance from you, and Random picks any spot"
    }
}
