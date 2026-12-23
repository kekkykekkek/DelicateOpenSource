package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.world.SpeedMine
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.FastBreakModel
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.anticheat.ServerTicks
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.combat.crystal.FloorOpening
import dev.delicate.util.input.Keys
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MiningMath
import dev.delicate.util.player.OffhandManager
import dev.delicate.util.player.PacketDig
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import kotlin.math.ceil

/** Breaks a block out of the target's surround (or their burrow) and hands the resulting hole to AutoCrystal. */
class AutoCity :
    Module(
        name = "AutoCity",
        description = "Breaks the target's surround and feeds the hole to AutoCrystal",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    private val page = pages(PAGE_GENERAL, PAGE_RENDER)

    private val targetRange = float("Target Range", "Max distance to a citiable player", 6f, 1f, 12f).alias("TargetRange").on(page, PAGE_GENERAL)
    private val range = float("Range", "Max distance to the block being broken", 4.5f, 1f, 6f).on(page, PAGE_GENERAL)

    private val fakePlayers = bool("Fake Players", "Also target Delicate FakePlayer entities", false).on(page, PAGE_GENERAL)
    private val ignoreNaked = bool("Ignore Naked", "Leave players wearing no armour alone", false).on(page, PAGE_GENERAL)
    private val safe =
        bool(
            "Safe",
            "Never break a block of your own surround, the block over your head or the floor you stand on: the gap would " +
                "let the crystal meant for them reach you too",
            true,
        ).on(page, PAGE_GENERAL)
    private val burrow = bool("Burrow", "Also break the block a burrowed target is standing in", true).on(page, PAGE_GENERAL)
    private val fish =
        bool(
            "Fish",
            "A target stuck inside bedrock or another block nothing breaks: break the block under them, so they drop out of it",
            false,
        ).on(page, PAGE_GENERAL)
    private val head =
        bool(
            "Head",
            "When no block of the target's feet ring opens a crystal spot (bedrock, or out of reach), break the trap " +
                "block beside their head instead, so a crystal can stand on their surround at face height",
            true,
        ).on(page, PAGE_GENERAL)
    private val corners =
        bool(
            "Corners",
            "Once a side of their surround is open, also break a corner beside it that stands on obsidian: their Surround " +
                "refills the side, not the corner, so a second spot stays ready. Rebreak then can no longer reopen the side",
            false,
        ).on(page, PAGE_GENERAL)
    private val terrain =
        bool(
            "Terrain",
            "A target on plain ground with no spot to open: break a floor block beside them for AutoCrystal's Base Place " +
                "to put obsidian in. Needs Base Place on",
            false,
        ).on(page, PAGE_GENERAL)
    private val assistant =
        bool(
            "Assistant",
            "Leave a block someone else is already mining, a teammate most often, to them, and break another one",
            false,
        ).on(page, PAGE_GENERAL)
    private val rebreak =
        bool(
            "Rebreak",
            "When their Surround puts the block back, break it again with a lone STOP instead of a new dig: the server's dig " +
                "still points at it, so the gap reopens in a tick or two rather than a full dig",
            true,
        ).on(page, PAGE_GENERAL)

    private val doubleMine =
        bool(
            "Double Mine",
            "Hand two blocks of their surround to SpeedMine, which breaks both together with its Double Mine, instead of " +
                "digging one block itself. Needs SpeedMine on in Packet mode with Double Mine on; AutoCity digs on its own otherwise",
            false,
        ).on(page, PAGE_GENERAL)

    private val rotate = bool("Rotate", "Aim at the block server-side before breaking", true).on(page, PAGE_GENERAL)
    private val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 180f, 5f, 180f).alias("RotateSpeed").on(page, PAGE_GENERAL)

    private val swapPickaxe =
        bool("Swap Pickaxe", "Use the fastest pickaxe in the hotbar for the dig, or the fastest tool for the ground Fish and Terrain break", true)
            .alias("SwapPickaxe")
            .on(page, PAGE_GENERAL)
    private val silent =
        bool(
            "Silent",
            "Hold the pickaxe on the server only, for the last ticks of the dig: your hotbar stays where it is and " +
                "AutoCrystal keeps placing. Falls back to a visible swap with experimental checks on (2b2t)",
            true,
        ).on(page, PAGE_GENERAL)

    private val progressTarget =
        float("Progress", "Break progress to reach before sending STOP (server floor is 0.7)", 1f, 0.7f, 1.2f).on(page, PAGE_GENERAL)

    private val preload = int("Preload", "Ticks before the break lands to request crystals", 5, 0, 20).on(page, PAGE_GENERAL)
    private val preloadOffhand =
        bool(
            "Preload Offhand",
            "Also swap crystals into your offhand before the block drops. " +
                "AutoCrystal places from the hotbar now, so this only costs you the totem",
            false,
        ).on(page, PAGE_GENERAL)

    private val render =
        bool("Render", "Show the block being broken, growing from its centre to full size as it nears breaking", true)
            .on(page, PAGE_RENDER)
    private val shape = enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape of the growing block, or the client's own").on(page, PAGE_RENDER) { render.value }
    private val colorMode =
        enum("Color Mode", listOf(COLOR_PROGRESS, COLOR_CUSTOM), 0, "Progress runs red through amber to green as the block weakens")
            .on(page, PAGE_RENDER) { render.value }
    private val color =
        color("Color", default = ModColor(110, 170, 255, 220))
            .on(page, PAGE_RENDER) { render.value && colorMode.current == COLOR_CUSTOM }

    private var target: Player? = null
    private val picker = CityPicker(range, burrow, head, safe, fish, corners, terrain, assistant)
    private val handOff = CityHandOff(picker)

    /** On with Terrain: it may mine a floor block out for AutoCrystal's Base Place, which then waits for it. */
    fun opensFloor(): Boolean = enabled && terrain.value

    /** The block being dug, and what kind of block may stand there. */
    private var pick: CityPick? = null
    private val blockPos: BlockPos?
        get() = pick?.pos

    /** The dig itself: START, the tool for its last ticks, STOP on time. */
    private val dig = PacketDig(this, CombatPriority.CITY, SLOT_PRIORITY)

    private val clock = ServerTicks()

    /** Mirrors the server's `tickCounter` for progress math, whatever the client's clock is doing. */
    private var tickCounter = 0

    private var stoppedTick = -1

    /** The STOP just sent was a quick Terrain opening's: Base Place keeps waiting until the block reads air. */
    private var openingStopped = false

    /** The level last ticked in: a new one is seen here a tick before the reset comes. */
    private var lastWorld: Level? = null
    private var stoppedPos: BlockPos? = null

    private val progressTint = ModColor()

    /** The block our last STOP broke, while the server's dig still points at it; cleared by any START elsewhere. */
    private var rebreakPos: BlockPos? = null

    /** Whether the block at [rebreakPos] is back and waiting on its STOP. */
    private var rebreakPending = false
    private var rebreakSince = -1

    /** Swings sent since [rebreakPos] went to air, so Grim sees the air too. */
    private var airSwings = 0

    override fun onEnable() {
        // A START anywhere moves the server's dig, and with it the rebreak.
        onEvent<PacketSendEvent> { event ->
            val packet = event.packet as? ServerboundPlayerActionPacket ?: return@onEvent
            if (packet.action != ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK) return@onEvent
            if (packet.pos != rebreakPos) {
                rebreakPos = null
                rebreakPending = false
            }
            // Our dig goes too: a STOP for it now would break nothing, and Grim would time it against the new dig.
            if (dig.started && packet.pos != blockPos) dig.lose()
        }

        // Tick start: digs sent after the tick packet trip Grim `Post`.
        onEvent<PreTickEvent> { event ->
            tickCounter = clock.advance()

            val mc = event.mc
            val player = mc.player ?: return@onEvent
            val world = mc.level ?: return@onEvent
            val conn = player.connection
            if (world !== lastWorld) {
                if (lastWorld != null) forget()
                lastWorld = world
            }

            val t =
                TargetManager.queryShared(
                    TargetManager.Filter(
                        range = targetRange.value,
                        fakePlayers = fakePlayers.value,
                        ignoreNaked = ignoreNaked.value,
                    ),
                    current = target,
                    stickyMargin = TARGET_STICKINESS,
                ) as? Player
            target = t

            // Cev Break has them: a dig of ours would take the server's one dig from SpeedMine on the block over their head.
            if (t == null || ModuleManager.get<AutoCrystal>()?.cevHolds(t) == true) {
                abort(player, conn)
                return@onEvent
            }

            val settling = stoppedPos
            if (settling != null) {
                if (world.getBlockState(settling).isAir || tickCounter - stoppedTick > SETTLE_TICKS) {
                    stoppedPos = null
                    // The opening reads air: Base Place puts obsidian in it this tick, before the block's dropped item rises into it.
                    if (openingStopped) CombatCoordinator.release(this)
                    openingStopped = false
                } else {
                    // Until then Base Place waits for it as it did for the dig, instead of putting obsidian by their legs.
                    if (openingStopped && tickCounter - stoppedTick <= FloorOpening.QUICK_TICKS) CombatCoordinator.opening(this, settling)
                    return@onEvent
                }
            }

            // Grim forgives the rebreak's lone STOP only once a swing or movement packet has shown it the block as air.
            val broken = rebreakPos
            if (rebreak.value && broken != null && world.getBlockState(broken).isAir && airSwings < AIR_SWINGS) {
                airSwings++
                dig.swing(player)
            }

            if (tryRebreak(player, world, t)) return@onEvent

            // Double Mine: SpeedMine breaks the pair, so no dig of ours (one already running finishes first).
            val speedMine = if (doubleMine.value && !dig.started) handOff.speedMine() else null
            if (speedMine == null) {
                handOff.clear()
            } else if (handOff.tick(player, world, t, speedMine) { pick?.takeIf { picker.stillValid(player, world, it) } ?: picker.select(player, world, t) }) {
                pick = null
                dig.restore()
                RotationManager.withdraw(this)
                return@onEvent
            }

            val current = pick

            if (current == null || !picker.stillValid(player, world, current)) {
                val next = picker.select(player, world, t)

                if (next == null) {
                    abort(player, conn)
                    return@onEvent
                }

                beginDig(player, world, next)
            }

            val pos = blockPos ?: return@onEvent
            val state = world.getBlockState(pos)

            val tool = if (swapPickaxe.value) bestPickaxe(player, state) else -1
            val delta =
                if (tool >= 0) {
                    MiningMath.progressWith(player, world, pos, state, player.inventory.getItem(tool))
                } else {
                    state.getDestroyProgress(player, world, pos)
                }
            if (delta <= 0f) {
                abort(player, conn)
                return@onEvent
            }

            // The server keeps one dig. SpeedMine's own blocks and Dig Floor's take precedence, so this waits its turn.
            val busy = ModuleManager.get<SpeedMine>()?.busy() == true || CombatCoordinator.openingPending(except = this)
            if (!dig.started && busy) {
                dig.restore()
                RotationManager.withdraw(this)
                return@onEvent
            }

            // Grim times the break from START to STOP against `ceil(1 / delta)` ticks; the mining profile decides how many may be cut.
            val ticksNeeded = maxOf(ceil(progressTarget.value / delta).toInt(), FastBreakModel.minFinishTicks(delta.toDouble()))
            // Base Place waits for a quick dig of this floor block rather than placing obsidian by their legs, where a
            // crystal does a third as much. A slow dig isn't worth waiting for.
            if (pick?.opening == true && ticksNeeded <= FloorOpening.QUICK_TICKS) CombatCoordinator.opening(this, pos)

            val step = dig.step(player, world, tickCounter, tool, delta, ticksNeeded, rotate.value, rotationSpeed.value, silentSwap())

            if (preloadOffhand.value && dig.lastElapsed >= 0 && dig.lastElapsed >= ticksNeeded - preload.value) {
                OffhandManager.request(this, OffhandManager.Priority.CRYSTAL, Items.END_CRYSTAL)
            }
            if (step != PacketDig.Step.STOPPED) return@onEvent

            stoppedPos = pos
            stoppedTick = tickCounter
            openingStopped = pick?.opening == true && ticksNeeded <= FloorOpening.QUICK_TICKS
            rebreakPos = pos
            airSwings = 0
            pick = null
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent

            if (!render.value) return@onEvent
            event.ctx.draw {
                val pending = rebreakPos
                if (rebreakPending && pending != null) {
                    val tint = if (colorMode.current == COLOR_CUSTOM) color.value else progressColor(1f)
                    BoxStyle.draw(this, AABB(pending), tint.rgb, tint.a / 255f, BoxStyle.shapeFor(shape.value))
                    return@draw
                }
                val pos = blockPos ?: return@draw
                if (dig.progress <= 0f) return@draw

                // Progress moves once a tick; the partial tick carries it smoothly between.
                val shown = (dig.progress + dig.progressPerTick * mc.deltaTracker.getGameTimeDeltaPartialTick(false)).coerceIn(0f, 1f)
                val left = 1f - shown
                val size = MIN_SIZE + (1.0 - MIN_SIZE) * (1f - left * left * left)
                val box = AABB(pos).deflate((1.0 - size) / 2.0)

                val tint = if (colorMode.current == COLOR_CUSTOM) color.value else progressColor(shown)
                BoxStyle.draw(this, box, tint.rgb, tint.a / 255f, BoxStyle.shapeFor(shape.value))
            }
        }
    }

    override fun onDisable() {
        val player = mc.player
        val conn = player?.connection

        if (player != null && conn != null) {
            abort(player, conn)
        }

        OffhandManager.release(this)
        reset()
        rebreakPos = null
        rebreakPending = false
    }

    private fun beginDig(
        player: LocalPlayer,
        world: Level,
        next: CityPick,
    ) {
        pick = next
        dig.begin(player, world, next.pos)
    }

    /** The block is back where the server's dig still points: a lone STOP breaks it, timed with AutoCrystal's fill. */
    private fun tryRebreak(
        player: LocalPlayer,
        world: Level,
        target: Player,
    ): Boolean {
        val pos = rebreakPos
        val tool = if (pos != null && swapPickaxe.value) bestPickaxe(player, world.getBlockState(pos)) else -1
        if (pos == null || !rebreak.value || !picker.inRing(target, pos) || !picker.isCitiable(player, world, pos) || (swapPickaxe.value && tool < 0)) {
            if (rebreakPending) endRebreak(player)
            return false
        }
        if (!rebreakPending) {
            rebreakPending = true
            rebreakSince = tickCounter
            dig.faceTo(player, world, pos)
            CombatCoordinator.rearm(pos)
        }

        val quiet = silentSwap()
        if (tool >= 0) dig.holdTool(tool, quiet)
        // The server breaks it with the pickaxe's speed when the STOP lands, Efficiency included once it has applied it.
        val toolReady =
            tool < 0 ||
                (dig.toolInHand(tool, quiet) && (dig.serverSpeedReady(player, tool) || tickCounter - rebreakSince >= PacketDig.FULL_SPEED_TIMEOUT_TICKS))
        CombatCoordinator.mining(pos, 1f, if (toolReady) 0 else 1)

        if (rotate.value && AntiCheatConfig.experimental) {
            if (!dig.aim(player, pos, rotationSpeed.value)) return true
        } else {
            RotationManager.withdraw(this)
        }
        if (!toolReady || !PacketLedger.canSend(PacketLedger.Category.ACTION)) return true
        // Grim forgives a lone STOP once it has seen the block as air; refilled in the same tick, it times it like a dig.
        if (AntiCheatConfig.mining == AntiCheatConfig.Mining.GRIM && !FastBreakModel.finishOnTime()) return true

        if (tool >= 0 && quiet) InventoryManager.sendServerSlot()
        dig.send(world, ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos)
        dig.swing(player)
        CombatCoordinator.breakSent(pos)

        dig.restore()
        stoppedPos = pos
        stoppedTick = tickCounter
        rebreakPending = false
        airSwings = 0
        return true
    }

    private fun endRebreak(player: LocalPlayer) {
        rebreakPending = false
        rebreakPos?.let { CombatCoordinator.stopMining(it) }
        dig.restore()
        RotationManager.withdraw(this)
    }

    /** Cancel an in-flight dig so the server doesn't keep us flagged as mining. */
    private fun abort(
        player: LocalPlayer,
        conn: net.minecraft.client.multiplayer.ClientPacketListener,
    ) {
        dig.abort(player, rotate.value)
        reset()
    }

    /** A new world, respawn or disconnect: the dig, its block, and the tool and aim held for it were the old world's. */
    override fun onReset(reason: ResetReason) = forget()

    /** Drops every dig and hold without a packet: whatever the server had is gone with the old world. */
    private fun forget() {
        dig.restore()
        RotationManager.withdraw(this)
        CombatCoordinator.release(this)
        OffhandManager.release(this)
        reset()
        rebreakPos = null
        rebreakPending = false
        airSwings = 0
    }

    private fun reset() {
        handOff.clear()
        pick = null
        dig.clear()
        stoppedPos = null
        openingStopped = false
    }

    private fun silentSwap(): Boolean = silent.value && !AntiCheatConfig.experimental

    /** The hotbar slot holding the fastest tool for [state], or -1: one that drops it for a surround block, any for the ground. */
    private fun bestPickaxe(
        player: LocalPlayer,
        state: BlockState,
    ): Int {
        if (!CityPicker.isCityBlock(state)) return InventoryManager.findBestToolSlot(state)
        val inv = player.inventory
        return (0..8)
            .filter { inv.getItem(it).isCorrectToolForDrops(state) }
            .maxByOrNull { inv.getItem(it).getDestroySpeed(state) }
            ?: -1
    }

    /** Red through amber to green, at full saturation all the way, as the block weakens. */
    private fun progressColor(progress: Float): ModColor {
        val rgb = java.awt.Color.HSBtoRGB(progress / 3f, 0.8f, 1f)
        progressTint.r = (rgb shr 16) and 0xFF
        progressTint.g = (rgb shr 8) and 0xFF
        progressTint.b = rgb and 0xFF
        progressTint.a = 210
        return progressTint
    }

    private companion object {
        const val PAGE_GENERAL = "General"
        const val PAGE_RENDER = "Render"

        /** A refill normally lands in 2-4 ticks; a few swings cover it without swinging forever at a hole left open. */
        const val AIR_SWINGS = 3
        const val COLOR_PROGRESS = "Progress"
        const val COLOR_CUSTOM = "Custom"

        /** How small the block starts, as a share of a full block. */
        const val MIN_SIZE = 0.12

        const val SLOT_PRIORITY = 15

        const val TARGET_STICKINESS = 2.0

        // Round-trip grace before we believe the client's stale view of the block.
        const val SETTLE_TICKS = 20
    }
}
