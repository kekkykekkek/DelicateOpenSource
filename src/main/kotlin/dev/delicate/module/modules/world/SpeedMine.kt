package dev.delicate.module.modules.world

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.AttackEvent
import dev.delicate.event.events.BlockUpdateEvent
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.mixin.accessor.InteractionManagerAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.combat.KillAura
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.ActionScheduler
import dev.delicate.util.ServerStats
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.FastBreakModel
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.anticheat.PingOrder
import dev.delicate.util.anticheat.ServerTicks
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.ClickAcks
import dev.delicate.util.player.DigVisuals
import dev.delicate.util.player.ForeignDig
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MiningMath
import dev.delicate.util.player.RebreakWatch
import dev.delicate.util.player.SessionTicks
import dev.delicate.util.player.SpeedMineSettings
import dev.delicate.util.player.SpeedMineTools
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Faster mining, two ways. */
class SpeedMine :
    Module(
        name = "SpeedMine",
        description = "Mines faster: removes the delays, or mines in the background after one click",
        category = Category.WORLD,
        key = Keys.UNKNOWN,
    ) {
    val cfg = SpeedMineSettings(this)
    private val tools = SpeedMineTools(this, cfg)

    private class Job(
        val pos: BlockPos,
    ) {
        var started = false
        var startTick = 0
        var face = Direction.UP
        var stoppedTick = -1
        var progress = 0f
        var lastClickTick = -1

        /** The finish lined up with a delayed block; it stands if that block's air arrives first. */
        var pairedFinish = -1
    }

    private val queue = ArrayDeque<BlockPos>()
    private var job: Job? = null
    private var delayed: DelayedDig? = null
    private val clock = ServerTicks()

    /** Server ticks, as digs are timed by the server whatever the client's clock is doing. */
    private var tick = 0
    private var rebreakPos: BlockPos? = null

    /** The block last broken at [rebreakPos]: the armed tool is the one for it while the spot is air. */
    private var rebreakState: BlockState? = null
    private val watch = RebreakWatch()
    private var lastInstantMs = 0L

    /** The armed tool was held last tick; when a hit or another module wants the hand, it goes back at once. */
    private var armedHold = false
    private var lastMeleeMs = 0L

    /** Swings sent since [rebreakPos] went to air, so Grim sees the air too. */
    private var airSwings = 0
    private var sending = false
    private val foreign = ForeignDig()

    fun damageMode(): Boolean = enabled && cfg.damageMode

    override fun onEnable() {
        reset()

        onEvent<ClientTickEvent> { event ->
            if (!cfg.damageMode || !cfg.noCooldown.value) return@onEvent
            val interaction = event.mc.gameMode ?: return@onEvent

            @Suppress("CAST_NEVER_SUCCEEDS")
            if ((interaction as InteractionManagerAccessor).getBlockBreakingCooldown() > 0) BlockBreaker.clearCooldown()
        }

        // Any start we did not send ourselves moves the server's dig somewhere else, and is waited on (ForeignDig).
        onEvent<PacketSendEvent> { event ->
            if (sending) return@onEvent
            val packet = event.packet as? ServerboundPlayerActionPacket ?: return@onEvent
            if (packet.action == ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK && packet.pos != rebreakPos) forgetSpot()
            foreign.sent(packet.action, packet.pos, tick)
        }

        // The spot just mined going to air, or a block put back, which Instant breaks the moment it is back.
        onEvent<BlockUpdateEvent> { event -> onSpotUpdate(event.pos, event.state) }

        // Grim sends a transaction ping just ahead of each block change it reports: each update carries whether one did.
        onEvent<PacketReceiveEvent> { event ->
            val packet = event.packet
            PingOrder.arrived(packet, packet is ClientboundPingPacket, packet is ClientboundBlockUpdatePacket || packet is ClientboundSectionBlocksUpdatePacket)
        }

        // The server credits a hit with the item it held at its last tick, so the armed tool gives way after one.
        onEvent<AttackEvent>(EventBus.Priority.LOWEST) { event -> if (event.target is LivingEntity) lastMeleeMs = System.currentTimeMillis() }

        onEvent<PreTickEvent> { event ->
            if (!cfg.packetMode) return@onEvent release()
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            if (player.abilities.instabuild) return@onEvent release()
            tick = clock.advance()
            if (tools.swapBack(player, digging() || keepsSwap(player, level))) return@onEvent
            tickDelayed(player, level)
            if (!tryRebreak(player, level)) work(player, level)
            keepArmed(player, level)
        }

        // At the end of the tick, after the dig has had its say.
        onEvent<ClientTickEvent> { showCracks() }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !cfg.packetMode || !cfg.render.value) return@onEvent
            val current = job
            val held = delayed
            if (current == null && held == null) return@onEvent
            val (dig, parked) = shownProgress(current, held)
            event.ctx.draw {
                if (current != null) DigVisuals.box(this, current.pos, dig, cfg.startColor.value, cfg.endColor.value)
                if (held != null) DigVisuals.box(this, held.pos, parked, cfg.startColor.value, cfg.endColor.value)
                for (queued in queue) BoxStyle.draw(this, AABB(queued), cfg.startColor.value.rgb, 0.25f, BoxStyle.Shape.OUTLINE)
            }
        }
    }

    /** Vanilla's crack on the blocks being mined, which vanilla never draws for a dig done by packet. */
    private fun showCracks() {
        if (!cfg.cracks.value || !cfg.packetMode) return DigVisuals.clearCracks()
        val (dig, parked) = shownProgress(job, delayed)
        DigVisuals.crack(CRACK_DIG, job?.pos, dig)
        DigVisuals.crack(CRACK_DELAYED, delayed?.pos, parked)
    }

    /** How far along the dig and the delayed block look, 0..1 each: lined up to break in the same tick, they fill as one. */
    private fun shownProgress(
        current: Job?,
        held: DelayedDig?,
    ): Pair<Float, Float> {
        val dig = if (current?.started == true) current.progress else 0f
        if (held == null || current == null || !current.started || current.pairedFinish < 0) return dig to (held?.progress ?: 0f)
        val both = (tick - current.startTick + 1f) / (current.pairedFinish - current.startTick + 1)
        return both to both
    }

    override fun onDisable() = release(abort = true)

    override fun onReset(reason: ResetReason) = reset()

    /** Whether Packet mode is running and can take blocks from other modules. */
    fun acceptsRequests(): Boolean = enabled && cfg.packetMode

    /** Queues [pos] for another module; false when it is not mineable here or the queue is full. */
    fun request(pos: BlockPos): Boolean {
        if (!acceptsRequests()) return false
        val current = job
        if (current?.pos == pos || pos in queue || delayed?.pos == pos) return true
        val player = mc.player ?: return false
        val level = mc.level ?: return false
        val state = level.getBlockState(pos)
        if (!BlockBreaker.isBreakable(state, level, pos) || state.getDestroyProgress(player, level, pos) >= 1f) return false
        if (!cfg.allows(state)) return false
        if (current == null) {
            job = Job(pos.immutable())
            return true
        }
        if (queue.size >= cfg.queueSize.value - 1 && !doubleCandidate(current)) return false
        queue.addLast(pos.immutable())
        return true
    }

    /** Whether [pos] is being mined, waits in the queue, or breaks on the server's delayed timer. */
    fun isMining(pos: BlockPos): Boolean = job?.pos == pos || pos in queue || delayed?.pos == pos

    /** The spot a block put back is broken out of again, while Rebreak is on and watching one. */
    fun rebreakSpot(): BlockPos? = if (enabled && cfg.rebreak.value) rebreakPos else null

    /** Stops watching [pos] for a block put back: another module is putting its own block there, which must stay. */
    fun leave(pos: BlockPos) {
        if (pos == rebreakPos) forgetSpot()
    }

    /** Whether a dig of ours holds the server's one dig: a START elsewhere would throw it away. */
    fun digging(): Boolean = job?.let { it.started && it.stoppedTick < 0 } == true

    /**
     * Whether another module's START now would get in the way: a dig running, a block parked for Double Mine, or the
     * next block about to start.
     */
    fun busy(): Boolean {
        if (!acceptsRequests()) return false
        if (digging() || delayed != null) return true
        val next = job?.takeIf { !it.started }?.pos ?: queue.firstOrNull() ?: return false
        return mc.player?.isWithinBlockInteractionRange(next, 0.0) == true
    }

    /** A left-click on a block, from `Minecraft.startAttack` or `continueAttack`. */
    fun takeClick(
        pos: BlockPos,
        face: Direction,
    ): Boolean {
        if (!enabled || !cfg.packetMode) return false
        val player = mc.player ?: return false
        val level = mc.level ?: return false
        if (player.abilities.instabuild) return false
        val state = level.getBlockState(pos)
        if (!BlockBreaker.isBreakable(state, level, pos) || !cfg.allows(state)) return false
        // Anything the hand breaks in one hit, vanilla breaks better.
        if (state.getDestroyProgress(player, level, pos) >= 1f) return false

        val current = job
        if (current != null && current.pos == pos) {
            // Holding the button repeats this every tick; only a fresh press resets.
            val fresh = tick - current.lastClickTick > CLICK_GAP_TICKS
            current.lastClickTick = tick
            if (fresh && cfg.clickReset.value && current.started && current.stoppedTick < 0) {
                abort(current, now = true)
                job = null
            }
            return true
        }
        if (pos in queue || delayed?.pos == pos) return true

        if (current == null) {
            val fresh = Job(pos.immutable()).also { it.lastClickTick = tick }
            job = fresh
            // A new block by hand: the spot behind it no longer gets to run ahead of this dig.
            forgetSpot()
            // The click is a real start with a real look, sent where vanilla sends its own.
            if (canStart()) start(level, fresh, face)
            return true
        }

        if (doubleCandidate(current)) {
            // It waits beside the first, which goes to the server's timer once that is safe (see handOver).
            queue.addFirst(pos.immutable())
            return true
        }

        if (cfg.queueSize.value <= 1) {
            // Vanilla's order from the same click: the old dig's abort, then the new start (Grim WrongBreak).
            abort(current, now = true)
            job = Job(pos.immutable()).also { it.lastClickTick = tick }
            forgetSpot()
            if (canStart()) start(level, job!!, face)
            return true
        }
        if (queue.size >= cfg.queueSize.value - 1) queue.removeFirst()
        queue.addLast(pos.immutable())
        return true
    }

    private fun work(
        player: LocalPlayer,
        level: Level,
    ) {
        val current = job ?: queue.removeFirstOrNull()?.let { Job(it).also { next -> job = next } } ?: return idle()
        val state = level.getBlockState(current.pos)

        if (current.stoppedTick >= 0) {
            // Waiting for the server to agree the block is gone.
            if (state.isAir || !BlockBreaker.isBreakable(state, level, current.pos)) return finished()
            if (tick - current.stoppedTick < CONFIRM_TICKS) return
            current.started = false
            current.stoppedTick = -1
        }
        if (!BlockBreaker.isBreakable(state, level, current.pos)) return finished()
        if (!player.isWithinBlockInteractionRange(current.pos, 0.0)) {
            // The dig keeps running on the server; just wait to be back in reach.
            if (current.started && tick - current.startTick > OUT_OF_RANGE_TICKS) {
                abort(current)
                job = null
            }
            return
        }

        if (!current.started) {
            // Another module's dig runs (AutoCity's): a block you did not click yourself waits for it rather than end it.
            if (current.lastClickTick < 0 && foreign.running(level, tick)) return
            val face = visibleFace(level, player, current.pos) ?: return
            if (!looked(player, current.pos, face)) return
            if (!canStart()) return
            start(level, current, face)
            return
        }

        val tool = tools.best(player, level, current.pos)
        val damage = MiningMath.progressWith(player, level, current.pos, state, tool.stack)
        if (damage <= 0f) return
        val elapsed = tick - current.startTick
        current.progress = damage * (elapsed + 1)
        CombatCoordinator.mining(current.pos, current.progress.coerceAtMost(1f))

        if (handOver(player, level, current, state, damage)) return

        val slot = tool.hotbarSlot(player)
        val held = delayed
        val otherTool = held != null && held.toolSlot >= 0 && held.toolSlot != slot
        if (held != null) pair(player, level, current, held, damage, otherTool)
        val needed = if (current.pairedFinish >= 0) current.pairedFinish - current.startTick else ownTicks(damage)
        // The delayed block's tool has the hand until it breaks.
        val toolFree = !otherTool || tick < held.breakTick - TOOL_LEAD_TICKS || tick > held.breakTick
        // Beside a delayed block sharing the tool, the tool comes in when that block is to break.
        val lead = if (held != null && !otherTool) triggerLead(held) else TOOL_LEAD_TICKS

        if (toolFree && cfg.swapHold && slot >= 0 && !tools.yieldsToAim(keep = held != null)) tools.hold(slot, SLOT_PRIORITY, soft = true)
        if (toolFree && cfg.swapAuto && slot >= 0 && elapsed >= needed - lead && !tools.yieldsToAim(keep = held != null)) tools.hold(slot, SLOT_PRIORITY)
        if (elapsed >= needed - lead) tools.track(player, slot, tick)
        // The look eases in over several ticks: it starts early so it is there when the finish is due.
        if (cfg.rotate.value && elapsed >= needed - AIM_LEAD_TICKS) aim(player, current.pos, visibleFace(level, player, current.pos) ?: current.face)
        if (elapsed < needed - 1 || (tool.inventorySlot < 0 && elapsed < needed)) return
        if (tool.inventorySlot >= 0 && !tools.swapIn(player, tool.inventorySlot)) return
        if (elapsed < needed) return

        if (cfg.pauseUsing.value && player.isUsingItem) return
        if (!tools.ready(player, tool.hotbarSlot(player), tick)) return
        val face = visibleFace(level, player, current.pos) ?: current.face
        if (!looked(player, current.pos, face)) return
        if (PacketLedger.tick.dug || !PacketLedger.canSend(PacketLedger.Category.ACTION, 2)) return

        if (!finish(level, player, current.pos, face)) return
        current.stoppedTick = tick
    }

    /** Keeps the best tool in hand once the delayed dig's timer is up, so the server breaks it on its next tick. */
    private fun tickDelayed(
        player: LocalPlayer,
        level: Level,
    ) {
        val held = delayed ?: return
        val state = level.getBlockState(held.pos)
        if (state.isAir || !BlockBreaker.isBreakable(state, level, held.pos)) {
            delayed = null
            return
        }
        val tool = tools.best(player, level, held.pos)
        val damage = MiningMath.progressWith(player, level, held.pos, state, tool.stack)
        if (damage <= 0f) {
            delayed = null
            return
        }
        held.naturalTick = naturalTick(held.startTick, damage)
        // Parked at the hand-over for a dig that never got going: it goes on its own timer.
        val lined = job?.started == true || tick - held.handOverTick <= PARK_WAIT_TICKS
        if (held.parked && held.breakTick == Int.MAX_VALUE && !lined) held.parked = false
        if (!held.parked) held.breakTick = held.naturalTick
        held.toolSlot = tool.hotbarSlot(player)
        held.progress = damage * (tick - held.startTick + 1)
        CombatCoordinator.mining(held.pos, held.progress.coerceAtMost(1f))
        if (held.breakTick != Int.MAX_VALUE && tick > held.breakTick + CONFIRM_TICKS * 2) {
            // Still standing long after it was due: the server never took the hand-over, so it is dug again.
            delayed = null
            if (job?.pos != held.pos && held.pos !in queue) queue.addFirst(held.pos)
            return
        }
        if (cfg.swapOff || held.toolSlot < 0) return
        when {
            // Its Efficiency counts a server tick after the tool comes into hand.
            tick >= held.breakTick - triggerLead(held) || held.keepTool -> tools.hold(held.toolSlot, SLOT_PRIORITY + 1)

            // The tool goes back where it came from; when silent and that is a tool too, the server holds something else.
            held.parked -> {
                tools.release()
                val idle = tools.idleSlot(player, level, held.pos, held.breakTick - held.startTick + 2)
                if (tools.quiet() && idle >= 0 && idle != player.inventory.selectedSlot) tools.hold(idle, SLOT_PRIORITY + 1)
            }
        }
    }

    /** A block put back into the spot just mined. True while the rebreak keeps the next dig waiting. */
    private fun tryRebreak(
        player: LocalPlayer,
        level: Level,
    ): Boolean {
        val pos = rebreakPos ?: return false
        if (!cfg.rebreak.value) return false
        val current = job
        if (current != null && current.started && current.stoppedTick < 0) return false
        // The dig's own finish is still waiting on the server: the dig sees to it.
        if (current != null && current.pos == pos && current.stoppedTick >= 0) return false
        val state = level.getBlockState(pos)
        if (state.isAir) {
            watch.opened(tick)
            // Grim forgives the Instant rebreak's lone STOP only once a swing or movement packet has shown it the block as air.
            if (!cfg.fastRebreak && airSwings < AIR_SWINGS) {
                airSwings++
                swing()
            }
            return false
        }
        if (!BlockBreaker.isBreakable(state, level, pos)) return false
        if (!player.isWithinBlockInteractionRange(pos, 0.0)) return false
        // Nothing follows a finish to the air Grim already has there until its own air is back (AirLiquidBreak).
        watch.answer(ClickAcks.answered(level, watch.sequence), PacketLedger.pongs)
        if (watch.inFlight) {
            val now = System.currentTimeMillis()
            if (!watch.failed(now, NetworkModel.rttMs(), NetworkModel.tickMs(), PacketLedger.pongs, PacketLedger.pingSilent)) return true
            // Still standing a round trip and two ticks after its STOP: the server refused it, so a fresh dig takes over.
            freshDig(pos, current)
            return false
        }
        watch.refilled(tick, PacketLedger.pongs)

        if (cfg.fastRebreak) {
            freshDig(pos, current)
            return false
        }

        if (System.currentTimeMillis() - lastInstantMs < cfg.instantDelay.value) return true
        if (AntiCheatConfig.mining == AntiCheatConfig.Mining.GRIM && !FastBreakModel.finishOnTime()) return false
        rebreak(between = false)
        return true
    }

    /** A fresh dig on [pos] straight away, ahead of anything queued: Fast mode, or a refused Instant one. */
    private fun freshDig(
        pos: BlockPos,
        current: Job?,
    ) {
        forgetSpot()
        if (current != null && current.stoppedTick < 0) queue.addFirst(current.pos)
        job = Job(pos)
    }

    /** An inventory tool swapped in for the Instant rebreak stays until its STOP, while the block put back stands in reach. */
    private fun keepsSwap(
        player: LocalPlayer,
        level: Level,
    ): Boolean {
        val pos = rebreakPos ?: return false
        val standing = !level.getBlockState(pos).isAir && player.isWithinBlockInteractionRange(pos, 0.0)
        return cfg.rebreak.value && !cfg.fastRebreak && watch.keepsSwap(tick, standing)
    }

    /** The spot is no longer watched: nothing in flight or armed outlives it. */
    private fun forgetSpot() {
        rebreakPos = null
        watch.reset()
    }

    /** A block update at the spot just mined, between ticks: its air, or a block put back, which Instant breaks at once. */
    private fun onSpotUpdate(
        pos: BlockPos,
        state: BlockState,
    ) {
        if (pos != rebreakPos || !cfg.packetMode) return
        if (state.isAir) return watch.opened(tick)
        val afterPing = PingOrder.afterPing()
        watch.refilled(tick, PacketLedger.pongs, afterPing)
        // NoCheatPlus and Grim's experimental checks read more into a dig between ticks: there it waits for the tick.
        if (!cfg.rebreak.value || cfg.fastRebreak || AntiCheatConfig.experimental || AntiCheatConfig.ncp) return
        // A dig between ticks must come after a pong (Post), and after the one that gave Grim the block (AirLiquidBreak).
        val now = PacketLedger.pingSilent || (afterPing && PacketLedger.betweenTicksClear)
        if (now) rebreak(between = true) else PacketLedger.afterPong { rebreak(between = true) }
    }

    /**
     * The Instant rebreak's lone STOP on a block put back into the spot just mined; [between] ticks only with the tool
     * already in hand. True when it went out.
     */
    private fun rebreak(between: Boolean): Boolean {
        val player = mc.player ?: return false
        val level = mc.level ?: return false
        val pos = rebreakPos ?: return false
        if (!enabled || !cfg.packetMode || !cfg.rebreak.value || cfg.fastRebreak || player.abilities.instabuild || digging()) return false
        val state = level.getBlockState(pos)
        if (state.isAir || !BlockBreaker.isBreakable(state, level, pos) || !player.isWithinBlockInteractionRange(pos, 0.0)) return false
        if (watch.inFlight || !watch.refillSeen(PacketLedger.pongs, PacketLedger.pingSilent)) return false
        if (System.currentTimeMillis() - lastInstantMs < cfg.instantDelay.value) return false
        if (AntiCheatConfig.mining == AntiCheatConfig.Mining.GRIM && !FastBreakModel.finishOnTime()) return false
        if (cfg.pauseUsing.value && player.isUsingItem) return false

        val tool = tools.best(player, level, pos)
        // A tool from the inventory comes into hand by a click, which only the tick sends; the STOP follows once it is there.
        if (tool.inventorySlot >= 0) {
            if (!between) tools.swapIn(player, tool.inventorySlot)
            return false
        }
        val slot = tool.hotbarSlot(player)
        if (!between && !cfg.swapOff && slot >= 0 && !tools.yieldsToAim(keep = true)) tools.hold(slot, SLOT_PRIORITY)
        if (!tools.ready(player, slot, tick)) return false
        val face = visibleFace(level, player, pos) ?: return false
        // Only NoCheatPlus and Grim's experimental checks read the look on a dig: elsewhere the STOP does not wait for it.
        if (cfg.rotate.value && (AntiCheatConfig.experimental || AntiCheatConfig.ncp) && !looked(player, pos, face)) return false
        if (PacketLedger.tick.dug || !PacketLedger.canSend(PacketLedger.Category.ACTION, 2)) return false
        if (!finish(level, player, pos, face)) return false
        lastInstantMs = System.currentTimeMillis()
        return true
    }

    /**
     * Keeps the tool on the server while waiting for a block to be put back, so the rebreak's STOP can go at once.
     * Silent only. Released when another module wants a slot or a hit goes out.
     */
    private fun keepArmed(
        player: LocalPlayer,
        level: Level,
    ) {
        val pos = rebreakPos
        val on = pos != null && armed(player, pos)
        val slot = if (pos != null && on) armedTool(player, level, pos) else -1
        if (slot >= 0) {
            tools.hold(slot, SLOT_PRIORITY, soft = true)
            tools.track(player, slot, tick)
        } else if (on && armedHold) {
            tools.release()
            tools.forget()
        }
        armedHold = slot >= 0
        if (pos != null && on && keepsLook()) aim(player, pos, visibleFace(level, player, pos) ?: Direction.UP)
    }

    /** The hotbar slot the tool waits in on the server for [pos], or -1: silent only, and never against another module or a hit. */
    private fun armedTool(
        player: LocalPlayer,
        level: Level,
        pos: BlockPos,
    ): Int {
        if (!tools.quiet() || cfg.swapOff || handWanted()) return -1
        val state = level.getBlockState(pos).takeUnless { it.isAir } ?: rebreakState ?: return -1
        return tools.best(player, level, pos, state).slot
    }

    /** Whether the tool waits on [pos], the spot just mined, for a block put back: no dig of ours needs the hand meanwhile. */
    private fun armed(
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        if (!cfg.rebreak.value || cfg.fastRebreak || delayed != null || queue.isNotEmpty()) return false
        val current = job
        if (current != null && (current.pos != pos || current.stoppedTick < 0)) return false
        return watch.armed(tick) && player.isWithinBlockInteractionRange(pos, 0.0)
    }

    /** Another module wants a slot, KillAura has a target, or a hit went out lately: the server credits a hit with what it held at its tick. */
    private fun handWanted(): Boolean = InventoryManager.wantedByOthers(this) ||
        ModuleManager.get<KillAura>()?.guarded { it.hasTarget() } == true ||
        System.currentTimeMillis() - lastMeleeMs < MELEE_YIELD_MS

    /** The look stays on the spot after a finish where it is read and turning it shows nobody: silent, under NCP or experimental checks. */
    private fun keepsLook(): Boolean = cfg.rebreak.value && !cfg.fastRebreak && cfg.rotate.value && cfg.silent.value && (AntiCheatConfig.experimental || AntiCheatConfig.ncp)

    /** Whether a block clicked or asked for now should wait beside [current] for Double Mine. */
    private fun doubleCandidate(current: Job?): Boolean = cfg.doubleMine.value &&
        delayed == null &&
        queue.isEmpty() &&
        current != null &&
        current.started &&
        current.stoppedTick < 0

    /**
     * Double Mine: ends the dig on [current] early so the server finishes it on its own timer (a delayed destroy) while
     * the next block starts. True when the STOP went out.
     */
    private fun handOver(
        player: LocalPlayer,
        level: Level,
        current: Job,
        state: net.minecraft.world.level.block.state.BlockState,
        damage: Float,
    ): Boolean {
        if (!cfg.doubleMine.value || delayed != null || queue.isEmpty()) return false
        // Not in the START's own tick: one dig packet a tick (Grim MultiBreak).
        if (current.stoppedTick >= 0 || tick - current.startTick < 1 || PacketLedger.tick.dug) return false
        val next = queue.first()
        if (!player.isWithinBlockInteractionRange(next, 0.0) || !BlockBreaker.isBreakable(level.getBlockState(next), level, next)) return false
        // Under 0.7 of the block at the STOP the server parks the dig instead of breaking it. If none would stay
        // parked, there is no hand-over and the two are dug in turn.
        val elapsed = tick - current.startTick
        val idle = tools.idleSlot(player, level, current.pos, elapsed + 1, anySlot = true, startClock = SessionTicks.ticks - elapsed)
        if (idle < 0) return false
        // Held while it waits, so the look is there the tick the hand-over is allowed.
        val face = visibleFace(level, player, current.pos) ?: current.face
        val aimed = !cfg.rotate.value || aim(player, current.pos, face)
        val grim = AntiCheatConfig.mining == AntiCheatConfig.Mining.GRIM
        if (grim && !showTool(player, level, current, state)) return false
        if (!aimed || !handOverAllowed() || !PacketLedger.canSend(PacketLedger.Category.ACTION, 2)) return false
        // Already due: the tool would break it before the next dig is lined up beside it, so it parks at once.
        val due = naturalTick(current.startTick, damage) <= tick + LINE_UP_TICKS + TOOL_LEAD_TICKS
        if (due && tools.quiet()) {
            InventoryManager.holdServerSlot(this, idle)
            InventoryManager.sendServerSlot()
        }
        // Else in and out within the tick: the tool's Efficiency stays applied for the next START.
        InventoryManager.withServerSlotForDig(idle) {
            Interactions.swing(player, tools.quiet())
            send(level, ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, current.pos, face)
        }
        delayed =
            DelayedDig(current.pos, current.startTick).also {
                it.parked = due
                it.keepTool = grim && !due
                it.handOverTick = tick
            }
        job = null
        return true
    }

    /**
     * Grim times an early STOP by the fastest tool seen on the dig, with Efficiency from the synced attribute. The tool
     * comes in as the hand-over nears and is swung once that has synced. True once Grim has seen it at full speed.
     */
    private fun showTool(
        player: LocalPlayer,
        level: Level,
        current: Job,
        state: net.minecraft.world.level.block.state.BlockState,
    ): Boolean {
        val tool = tools.best(player, level, current.pos)
        val slot = tool.hotbarSlot(player)
        if (cfg.swapOff || slot < 0 || tool.inventorySlot >= 0) return false
        val full = MiningMath.progressWith(player, level, current.pos, state, tool.stack).toDouble()
        val seen = FastBreakModel.sampledDamage >= full * SAMPLE_TOLERANCE
        if (!seen) {
            // Early enough for the attribute's round trip, late enough to leave the hand alone for the rest of the dig.
            val ready = System.currentTimeMillis() + TOOL_LEAD_TICKS * TICK_MS + NetworkModel.rttMs().toLong()
            if (FastBreakModel.breakBalanceWith(full, ready) > FastBreakModel.FLAG_BALANCE * AntiCheatConfig.breakMargin) return false
        }
        tools.hold(slot, SLOT_PRIORITY)
        if (seen) return true
        val inHand = InventoryManager.sentSlot() == slot && (tools.quiet() || player.inventory.selectedSlot == slot)
        if (inHand && MiningMath.progressHeld(player, level, current.pos, state, tool.stack) >= full * SAMPLE_TOLERANCE) Interactions.swing(player, tools.quiet())
        return false
    }

    /**
     * Lines [current] up with [held]. A parked block waits for the tool; otherwise this one finishes as the held one's
     * timer runs out. With two tools to hold, the delayed block goes first.
     */
    private fun pair(
        player: LocalPlayer,
        level: Level,
        current: Job,
        held: DelayedDig,
        damage: Float,
        otherTool: Boolean,
    ) {
        // Lined up already; one parked at the hand-over still needs its tick.
        if (held.parked && held.breakTick != Int.MAX_VALUE) return
        val earliest = current.startTick + lineUpFloor(damage, ownTicks(damage))
        val parkedTick = maxOf(earliest, held.naturalTick + PARKED_SLACK_TICKS)
        if (!otherTool && cfg.swapAuto && tools.idleSlot(player, level, held.pos, parkedTick - held.startTick + 2) >= 0) {
            held.parked = true
            held.breakTick = parkedTick
            current.pairedFinish = parkedTick
        } else {
            // Nothing can keep it waiting: it goes on its own timer.
            held.parked = false
            if (earliest <= held.naturalTick) current.pairedFinish = held.naturalTick + if (otherTool) TOOL_LEAD_TICKS + 1 else 0
        }
    }

    /**
     * 26.3's server compares [damage] times the START's tick number, not the ticks elapsed, so a parked block breaks as
     * soon as the tool is in hand.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun naturalTick(
        startTick: Int,
        damage: Float,
    ): Int = startTick

    /** Ticks a dig needs on its own: the progress target, or what FastBreak's balance allows. */
    private fun ownTicks(damage: Float): Int = synced(maxOf(ceil(cfg.progressTarget.value / damage).toInt(), FastBreakModel.minFinishTicks(damage.toDouble())))

    /**
     * Ticks before [DelayedDig.breakTick] its tool comes in. A parked block breaks the tick the tool arrives, so there
     * is no slack; a visible swap goes out a tick after a server-only one.
     */
    private fun triggerLead(held: DelayedDig): Int = if (held.parked) PARKED_LEAD_TICKS + if (tools.quiet()) 0 else 1 else TOOL_LEAD_TICKS

    /**
     * The soonest a dig may finish to break with a delayed block: the server's own floor (a tick over its 0.7), or on
     * Grim [needed], which FastBreak's balance already allows.
     */
    private fun lineUpFloor(
        damage: Float,
        needed: Int,
    ): Int = if (AntiCheatConfig.mining == AntiCheatConfig.Mining.VANILLA) synced(ceil(SpeedMineTools.SERVER_FINISH / damage).toInt()) else needed

    /** Whether the mining profile lets a dig be handed over now. */
    private fun handOverAllowed(): Boolean = when (AntiCheatConfig.mining) {
        AntiCheatConfig.Mining.VANILLA -> !AntiCheatConfig.ncp

        AntiCheatConfig.Mining.STRICT -> false

        // The early STOP adds what is left of the dig to the break balance, and the START a tick later a short delay.
        AntiCheatConfig.Mining.GRIM -> {
            val limit = FastBreakModel.FLAG_BALANCE * AntiCheatConfig.breakMargin
            FastBreakModel.breakBalanceAt() <= limit && FastBreakModel.delayBalanceAt(System.currentTimeMillis() + TICK_MS) <= limit
        }
    }

    /** One dig packet a tick, whoever sent the other (Grim MultiBreak). */
    private fun canStart(): Boolean = !PacketLedger.tick.dug && FastBreakModel.startAllowed() && PacketLedger.canSend(PacketLedger.Category.ACTION)

    private fun start(
        level: Level,
        current: Job,
        face: Direction,
    ) {
        current.face = face
        send(level, ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, current.pos, face)
        swing()
        current.started = true
        current.startTick = tick
        current.stoppedTick = -1
        current.progress = 0f
        forgetSpot()
        foreign.clear()
        // Grim has timed this START at the tool's full speed; the block parked beside it can have the hand back.
        delayed?.keepTool = false
    }

    /**
     * The swing, then the STOP, unless Grim would still call it early: it reads the tool's speed off that swing, and
     * the Efficiency once the attribute has synced. True when the STOP went out.
     */
    private fun finish(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
        face: Direction,
    ): Boolean {
        // The swing first, with the tool in hand: Grim credits the fastest speed it has seen.
        Interactions.swing(player, tools.quiet())
        if (AntiCheatConfig.mining == AntiCheatConfig.Mining.GRIM && !FastBreakModel.mayFinish()) return false
        val state = level.getBlockState(pos)
        send(level, ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos, face)
        // Gone to anything sent after this: AutoCrystal fills the gap now, not a round trip later.
        CombatCoordinator.breakSent(pos)
        // The spot is watched for a block put back, this finish in flight until its air is back.
        rebreakPos = pos
        rebreakState = state
        watch.sent(System.currentTimeMillis(), tick, ClickAcks.last(level))
        airSwings = 0
        if (!keepsLook()) RotationManager.withdraw(this)
        return true
    }

    private fun finished() {
        job = null
        idle()
    }

    /** Nothing to dig: let go of the look and the slot, but keep watching the rebreak spot, armed while it waits. */
    private fun idle() {
        val pos = rebreakPos
        val player = mc.player
        val level = mc.level
        val on = pos != null && player != null && level != null && armed(player, pos)
        if (!on || armedTool(player, level, pos) < 0) {
            tools.forget()
            if (delayed == null) tools.release()
        }
        if (!on || !keepsLook()) RotationManager.withdraw(this)
    }

    /**
     * Vanilla aborts on DOWN; any other face obliges the next dig to start on it (Grim `PositionBreakB`). [now] sends
     * it at once, as vanilla does for a click.
     */
    private fun abort(
        current: Job,
        now: Boolean = false,
    ) {
        if (!current.started || current.stoppedTick >= 0) return
        val connection = mc.connection ?: return
        val packet = ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, current.pos, Direction.DOWN)
        if (now || ActionScheduler.inActionWindow) connection.send(packet) else ActionScheduler.submit(this) { connection.send(packet) }
    }

    /** START and STOP through vanilla's prediction, so each carries the next sequence id (Grim `BadPacketsH`). */
    private fun send(
        level: Level,
        action: ServerboundPlayerActionPacket.Action,
        pos: BlockPos,
        face: Direction,
    ) {
        val gameMode = mc.gameMode ?: return
        val clientLevel = level as? ClientLevel ?: return
        sending = true
        try {
            @Suppress("CAST_NEVER_SUCCEEDS")
            (gameMode as InteractionManagerAccessor).invokeStartPrediction(clientLevel) { sequence ->
                ServerboundPlayerActionPacket(action, pos, face, sequence)
            }
        } finally {
            sending = false
        }
    }

    private fun swing() {
        val player = mc.player ?: return
        if (AntiCheatConfig.miningSwing) Interactions.swing(player, tools.quiet())
    }

    /** Client ticks for [serverTicks] of server time, stretched when the server runs slow. */
    private fun synced(serverTicks: Int): Int {
        if (!cfg.tpsSync.value) return serverTicks
        val tps = ServerStats.tps.coerceIn(MIN_TPS, FULL_TPS)
        return ceil(serverTicks * FULL_TPS / tps).toInt()
    }

    /** [synced] to the nearest tick, for when the server will act rather than how long to wait: 19.9 TPS is still 20. */
    private fun predicted(serverTicks: Int): Int {
        if (!cfg.tpsSync.value) return serverTicks
        val tps = ServerStats.tps.coerceIn(MIN_TPS, FULL_TPS)
        return (serverTicks * FULL_TPS / tps).roundToInt()
    }

    /** A face of [pos] that faces your eyes, the clicked one first. Null when none does. */
    private fun visibleFace(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): Direction? {
        val eye = Vec3(player.x, player.eyeY, player.z)
        if (AABB(pos).contains(eye)) return job?.face ?: Direction.UP
        val preferred = job?.face
        if (preferred != null && BlockPlacer.isFaceVisible(level, player, pos, preferred)) return preferred
        return Direction.entries
            .filter { BlockPlacer.isFaceVisible(level, player, pos, it) }
            .minByOrNull { Vec3.atCenterOf(pos).add(it.unitVec3.scale(0.5)).distanceToSqr(eye) }
    }

    /**
     * Whether a dig packet may go: the look has arrived, or a module above this one holds it. Only NoCheatPlus and
     * Grim's experimental checks read the look on a dig.
     */
    private fun looked(
        player: LocalPlayer,
        pos: BlockPos,
        face: Direction,
    ): Boolean {
        if (!cfg.rotate.value || aim(player, pos, face)) return true
        return RotationManager.isOutranked(this) && !AntiCheatConfig.experimental && !AntiCheatConfig.ncp
    }

    /** Looks at [face] of [pos]; true once the look has arrived. */
    private fun aim(
        player: LocalPlayer,
        pos: BlockPos,
        face: Direction,
    ): Boolean {
        val point = Vec3.atCenterOf(pos).add(face.unitVec3.scale(0.5))
        val (yaw, pitch) = RotationUtil.rotationsTo(Vec3(player.x, player.eyeY, player.z), point)
        if (cfg.silent.value) {
            RotationManager.submit(this, yaw, pitch, priority = ROTATION_PRIORITY, silent = true)
        } else {
            RotationManager.submit(this, yaw, pitch, priority = ROTATION_PRIORITY)
        }
        return RotationManager.isSettled(this)
    }

    private fun release(abort: Boolean = false) {
        job?.let { if (abort) abort(it) }
        job = null
        delayed = null
        queue.clear()
        forgetSpot()
        armedHold = false
        tools.forget()
        RotationManager.withdraw(this)
        tools.release()
        DigVisuals.clearCracks()
    }

    private fun reset() {
        job = null
        delayed = null
        queue.clear()
        forgetSpot()
        foreign.clear()
        armedHold = false
        lastMeleeMs = 0L
        PingOrder.reset()
        tools.reset()
        clock.reset()
        tick = 0
        DigVisuals.clearCracks()
    }

    private companion object {
        /** A refill normally lands in 2-4 ticks; a few swings cover it without swinging forever at a hole left open. */
        const val AIR_SWINGS = 3

        /** After a hit the armed tool stays off the server this long: a full charge for any weapon, and a spare tick. */
        const val MELEE_YIELD_MS = 1500L

        /** Above Nuker and the tunnellers, below the combat modules that aim. */
        const val ROTATION_PRIORITY = 8
        const val SLOT_PRIORITY = 12

        /** Round trip allowance for the server's block update after a finish. */
        const val CONFIRM_TICKS = 20

        /** Out of reach this long mid-dig and the dig is given up. */
        const val OUT_OF_RANGE_TICKS = 200

        /** Ticks without a click callback that make the next one a fresh press. */
        const val CLICK_GAP_TICKS = 3

        const val TICK_MS = 50L

        /** Ticks before a finish the tool comes into hand: its Efficiency counts from the server tick after. */
        const val TOOL_LEAD_TICKS = 3

        /** A parked block breaks the tick its tool arrives (26.3, see naturalTick); the dig's STOP goes out the tick after. */
        const val PARKED_LEAD_TICKS = 1

        /** Ticks past its own timer a parked block waits, so it is surely due when the tool comes: TPS Sync only estimates. */
        const val PARKED_SLACK_TICKS = 2

        /** Ticks from a hand-over to the dig beside it being lined up: its START, then the tick after. */
        const val LINE_UP_TICKS = 2

        /** Ticks a block parked at the hand-over waits for the next dig to START before going on its own timer. */
        const val PARK_WAIT_TICKS = 10

        /** Ticks the eased look takes to turn half a circle and settle. */
        const val AIM_LEAD_TICKS = 14

        /** Float rounding between our damage and the one Grim's model sampled. */
        const val SAMPLE_TOLERANCE = 0.999

        const val FULL_TPS = 20f
        const val MIN_TPS = 5f

        /** [DigVisuals.crack] slots. */
        const val CRACK_DIG = 0
        const val CRACK_DELAYED = 1
    }
}
