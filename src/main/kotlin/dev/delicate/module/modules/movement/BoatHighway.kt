package dev.delicate.module.modules.movement

import dev.delicate.event.ResetReason
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.interact
import dev.delicate.module.setting.on
import dev.delicate.util.BaritoneBridge
import dev.delicate.util.input.Keys
import dev.delicate.util.oneDecimal
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundEvents
import net.minecraft.tags.ItemTags
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** AFK-safe ice highway travel. */
class BoatHighway :
    Module(
        name = "BoatHighway",
        description = "AFK-safe ice highway travel: full-lane hazard scanning and a guaranteed full stop",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    private enum class AxisLock {
        OFF,
        CARDINAL,
        DIAGONAL,
    }

    private enum class BypassPhase {
        DISMOUNT,
        RECLAIM,
        PICKUP,
        WALK,
    }

    private enum class Hazard(
        val description: String,
    ) {
        NONE("clear"),
        HOLE("gap in the lane"),
        FLUID("liquid in the lane"),
        LANE_END("end of the ice"),
        MISSING_RAIL("missing guard rail"),
        UNLOADED("unloaded chunk"),
    }

    val page = pages(PAGE_STEER, PAGE_SAFETY, PAGE_REBOAT, PAGE_BYPASS)

    private val axisLock =
        enum(
            "Axis Lock",
            listOf("Off", "Cardinal", "Diagonal"),
            1,
            "Snap the boat's heading to a highway axis. Cardinal = 90 degree steps, Diagonal = 45",
        ).on(page, PAGE_STEER)

    private val lockView = bool("Lock View", "Snap your camera to the locked axis as well", false).on(page, PAGE_STEER)

    private val autoForward =
        bool(
            "Auto Forward",
            "Hold forward automatically so the boat drives itself. Released instantly on any halt or brake",
            true,
        ).on(page, PAGE_STEER)

    private val laneWidth = int("Lane Width", "Width of the ice lane in blocks. Standard 2b2t highways are 3", 3, 1, 9).on(page, PAGE_STEER)

    private val lookAhead =
        int("Look Ahead", "Blocks ahead to scan. This is your stopping room, so do not set it short", 48, 8, 160).on(page, PAGE_SAFETY)

    private val checkRails =
        bool(
            "Check Guard Rails",
            "Treat a missing guard rail beside the lane as a hazard. The likeliest source of false stops on an unrailed highway",
            true,
        ).on(page, PAGE_SAFETY)

    private val chunkLookAhead = int("Chunk Look Ahead", "Chunks ahead that must be loaded", 3, 1, 16).on(page, PAGE_SAFETY)

    private val brakeStrength =
        float("Brake Strength", "Fraction of speed kept each tick while braking. Lower stops harder", 0.55f, 0.05f, 0.95f).on(page, PAGE_SAFETY)

    private val safetyFactor =
        float(
            "Safety Factor",
            "Multiplier on the computed stopping distance. 2 means it starts stopping twice as early as the maths says",
            2f,
            1f,
            6f,
        ).on(page, PAGE_SAFETY)

    private val clearance = int("Clearance", "Blocks of margin to leave between where you stop and the hazard", 6, 0, 32).on(page, PAGE_SAFETY)

    private val neverOutrunScan =
        bool(
            "Never Outrun Scan",
            "Brake whenever stopping distance exceeds the scan range, keeping you at a speed you can always stop from",
            true,
        ).on(page, PAGE_SAFETY)

    private val alertSound = bool("Alert Sound", "Play a sound on halt, so a halt is noticeable if you are near the machine", true).on(page, PAGE_SAFETY)

    private val showStatus = bool("Show Status", "Print speed and distance travelled to the action bar", false).on(page, PAGE_SAFETY)

    private val autoReboat =
        bool("Auto Reboat", "Remount, or place and mount a fresh boat, when you end up out of one", true).on(page, PAGE_REBOAT)

    private val mountRange = float("Mount Range", "How far away an existing boat may be to remount it", 4f, 1f, 6f).on(page, PAGE_REBOAT)

    private val reboatDelay = int("Reboat Delay", "Ticks between remount attempts", 20, 1, 100).on(page, PAGE_REBOAT)

    private val maxReboatAttempts =
        int(
            "Max Attempts",
            "Give up remounting after this many tries rather than placing boats forever while you are away",
            5,
            1,
            30,
        ).on(page, PAGE_REBOAT)

    private val baritoneBypass =
        bool(
            "Baritone Bypass",
            "On a halt, dismount and let Baritone walk past the obstacle on foot, then re-boat. Baritone has no vehicle pathing, so the detour is always on foot",
            false,
        ).on(page, PAGE_BYPASS)

    private val bypassDistance = int("Bypass Distance", "Blocks further along the axis to aim for, past the obstacle", 64, 16, 256).on(page, PAGE_BYPASS)

    private val bypassTimeout = int("Bypass Timeout", "Seconds before giving up on the detour and halting for good", 180, 15, 900).on(page, PAGE_BYPASS)

    private val reclaimBoat =
        bool("Reclaim Boat", "Break the boat and pick it up before walking, instead of abandoning one boat per obstacle", true).on(page, PAGE_BYPASS)

    private val maxBypasses =
        int("Max Bypasses", "Stop attempting detours after this many, so a bad stretch cannot loop forever", 3, 1, 20).on(page, PAGE_BYPASS)

    private var reboatTimer = 0
    private var reboatAttempts = 0

    private var bypassing = false
    private var bypassGoalSet = false
    private var bypassPathingSeen = false
    private var bypassTicks = 0
    private var bypassesUsed = 0
    private var bypassPhase = BypassPhase.DISMOUNT
    private var phaseTicks = 0
    private var bypassBoatId = -1
    private var bypassTargetX = 0
    private var bypassTargetZ = 0
    private var warnedNoBaritone = false

    private var hazard = Hazard.NONE
    private var hazardDistance = -1
    private var halted = false

    private var forwardHeld = false
    private var sneakHeld = false

    private var traveled = 0.0
    private var lastX = 0.0
    private var lastZ = 0.0

    /** Whether [lastX]/[lastZ] describe this world; false until the first tick after a reset. */
    private var distanceSeeded = false
    private var statusTicks = 0

    private val axisLockMode: AxisLock get() = AxisLock.entries[axisLock.value.coerceIn(0, AxisLock.entries.lastIndex)]

    override fun onEnable() {
        resetState()

        mc.player?.let {
            lastX = it.x
            lastZ = it.z
            distanceSeeded = true
        }

        onEvent<TickEvent> { event -> onTick(event.mc) }
    }

    override fun onDisable() {
        releaseForward()
        releaseSneak()
        if (bypassing && BaritoneBridge.isAvailable) BaritoneBridge.cancel()
        bypassing = false
    }

    override fun onReset(reason: ResetReason) {
        releaseForward()
        releaseSneak()
        resetState()
    }

    private fun resetState() {
        reboatTimer = 0
        reboatAttempts = 0
        hazard = Hazard.NONE
        hazardDistance = -1
        halted = false
        forwardHeld = false
        sneakHeld = false
        bypassing = false
        bypassGoalSet = false
        bypassPathingSeen = false
        bypassTicks = 0
        bypassesUsed = 0
        bypassPhase = BypassPhase.DISMOUNT
        phaseTicks = 0
        bypassBoatId = -1
        warnedNoBaritone = false
        traveled = 0.0
        distanceSeeded = false
        statusTicks = 0
    }

    private fun onTick(mc: Minecraft) {
        val player = mc.player ?: return
        mc.level ?: return
        mc.gameMode ?: return

        trackDistance(player)

        if (bypassing) {
            tickBypass(mc)
            return
        }

        val boat = player.vehicle as? AbstractBoat
        if (boat == null) {
            releaseForward()
            handleReboat(mc)
            return
        }

        reboatTimer = 0
        reboatAttempts = 0

        val mode = axisLockMode
        if (mode != AxisLock.OFF) {
            val step = if (mode == AxisLock.CARDINAL) 90f else 45f
            val target = snap(boat.yRot, step)
            boat.yRot = target
            if (lockView.value) player.yRot = target
        }

        scan(mc, boat)

        val stopDistance = requiredStopDistance(boat)

        if (hazard != Hazard.NONE && hazardDistance <= stopDistance) {
            releaseForward()
            halt(player, boat)
            maybeStartBypass(boat)
            return
        }

        clearHalt()

        if (neverOutrunScan.value && stopDistance > lookAhead.value) {
            releaseForward()
            brake(boat)
            return
        }

        holdForward()
        updateStatus(player, boat)
    }

    private fun holdForward() {
        if (!autoForward.value) {
            releaseForward()
            return
        }

        mc.options.keyUp.isDown = true
        forwardHeld = true
    }

    private fun releaseForward() {
        if (!forwardHeld) return
        mc.options.keyUp.isDown = false
        forwardHeld = false
    }

    private fun holdSneak() {
        mc.options.keyShift.isDown = true
        sneakHeld = true
    }

    private fun releaseSneak() {
        if (!sneakHeld) return
        mc.options.keyShift.isDown = false
        sneakHeld = false
    }

    private fun maybeStartBypass(boat: AbstractBoat) {
        if (!baritoneBypass.value || bypassing) return
        if (bypassesUsed >= maxBypasses.value) return

        if (!BaritoneBridge.isAvailable) {
            if (!warnedNoBaritone) {
                warnedNoBaritone = true
                announce("Baritone bypass is enabled but Baritone is not installed.")
            }
            return
        }

        val velocity = boat.deltaMovement
        if (sqrt(velocity.x * velocity.x + velocity.z * velocity.z) > 0.05) return

        val forward = heading(boat)
        bypassTargetX = Mth.floor(boat.x + forward.x * bypassDistance.value)
        bypassTargetZ = Mth.floor(boat.z + forward.z * bypassDistance.value)

        bypassing = true
        bypassGoalSet = false
        bypassPathingSeen = false
        bypassTicks = 0
        bypassBoatId = boat.id
        bypassesUsed++
        enterPhase(BypassPhase.DISMOUNT)

        announce("Detouring on foot past ${hazard.description} ($bypassesUsed/${maxBypasses.value}).")
    }

    private fun tickBypass(mc: Minecraft) {
        releaseForward()
        bypassTicks++
        phaseTicks++

        if (bypassTicks > bypassTimeout.value * 20) {
            endBypass("timed out")
            return
        }

        when (bypassPhase) {
            BypassPhase.DISMOUNT -> tickDismount(mc)
            BypassPhase.RECLAIM -> tickReclaim(mc)
            BypassPhase.PICKUP -> tickPickup()
            BypassPhase.WALK -> tickWalk()
        }
    }

    private fun tickDismount(mc: Minecraft) {
        val player = mc.player ?: return

        if (player.isPassenger()) {
            holdSneak()
            return
        }

        releaseSneak()
        enterPhase(if (reclaimBoat.value) BypassPhase.RECLAIM else BypassPhase.WALK)
    }

    private fun tickReclaim(mc: Minecraft) {
        val player = mc.player ?: return
        val world = mc.level ?: return

        val old = world.getEntity(bypassBoatId)
        if (old !is AbstractBoat || !old.isAlive) {
            enterPhase(BypassPhase.PICKUP)
            return
        }

        if (phaseTicks > 60) {
            announce("Couldn't break the boat — leaving it behind.")
            enterPhase(BypassPhase.WALK)
            return
        }

        if (player.distanceToSqr(old) <= 25.0) {
            mc.gameMode?.attack(player, old)
            Interactions.swingAttack(player)
        }
    }

    /** A broken boat drops an item; give it a moment to reach the inventory. */
    private fun tickPickup() {
        if (phaseTicks >= 15) enterPhase(BypassPhase.WALK)
    }

    private fun tickWalk() {
        if (!bypassGoalSet) {
            if (!BaritoneBridge.pathTo(bypassTargetX, bypassTargetZ)) {
                endBypass("Baritone unavailable")
                return
            }
            bypassGoalSet = true
            return
        }

        if (BaritoneBridge.isPathing()) {
            bypassPathingSeen = true
            return
        }

        if (bypassPathingSeen) {
            endBypass("detour complete")
        } else if (phaseTicks > 200) {
            endBypass("Baritone never started pathing")
        }
    }

    private fun enterPhase(phase: BypassPhase) {
        bypassPhase = phase
        phaseTicks = 0
    }

    private fun endBypass(reason: String) {
        if (BaritoneBridge.isAvailable) BaritoneBridge.cancel()

        releaseSneak()
        bypassing = false
        bypassGoalSet = false
        bypassPathingSeen = false
        bypassTicks = 0
        reboatAttempts = 0
        reboatTimer = 0
        halted = false

        announce("Bypass ended: $reason.")
    }

    private fun scan(
        mc: Minecraft,
        boat: AbstractBoat,
    ) {
        hazard = Hazard.NONE
        hazardDistance = -1

        val world = mc.level ?: return
        val forward = heading(boat)
        val side = Vec3(-forward.z, 0.0, forward.x)
        val half = laneWidth.value / 2
        val floorY = boat.y - 0.35

        for (distance in 1..lookAhead.value) {
            val cx = boat.x + forward.x * distance
            val cz = boat.z + forward.z * distance

            if (world.chunkSource.getChunk(Mth.floor(cx) shr 4, Mth.floor(cz) shr 4, ChunkStatus.FULL, false) == null) {
                report(Hazard.UNLOADED, distance)
                return
            }

            for (offset in -half..half) {
                val pos = BlockPos.containing(cx + side.x * offset, floorY, cz + side.z * offset)
                val state = world.getBlockState(pos)

                if (isIce(state)) continue

                when {
                    !state.fluidState.isEmpty -> report(Hazard.FLUID, distance)
                    state.isAir -> report(Hazard.HOLE, distance)
                    else -> report(Hazard.LANE_END, distance)
                }
                return
            }

            if (checkRails.value && railMissing(world, cx, cz, side, half, floorY)) {
                report(Hazard.MISSING_RAIL, distance)
                return
            }
        }

        if (chunkAheadUnloaded(world, boat)) report(Hazard.UNLOADED, lookAhead.value)
    }

    private fun railMissing(
        world: ClientLevel,
        cx: Double,
        cz: Double,
        side: Vec3,
        half: Int,
        floorY: Double,
    ): Boolean {
        for (sign in intArrayOf(-1, 1)) {
            val offset = sign * (half + 1)
            val pos = BlockPos.containing(cx + side.x * offset, floorY + 1.0, cz + side.z * offset)
            if (world.getBlockState(pos).isAir) return true
        }
        return false
    }

    private fun report(
        type: Hazard,
        distance: Int,
    ) {
        hazard = type
        hazardDistance = distance
    }

    private fun chunkAheadUnloaded(
        world: ClientLevel,
        boat: AbstractBoat,
    ): Boolean {
        val direction = heading(boat)
        val distance = chunkLookAhead.value * 16.0
        val chunkX = Mth.floor(boat.x + direction.x * distance) shr 4
        val chunkZ = Mth.floor(boat.z + direction.z * distance) shr 4
        return world.chunkSource.getChunk(chunkX, chunkZ, ChunkStatus.FULL, false) == null
    }

    /**
     * Braking multiplies speed by a constant each tick, so the distance still to be covered is the
     * sum of a geometric series.
     */
    private fun requiredStopDistance(boat: AbstractBoat): Double {
        val velocity = boat.deltaMovement
        val perTick = sqrt(velocity.x * velocity.x + velocity.z * velocity.z)
        val decay = perTick / max(0.05, 1.0 - brakeStrength.value.toDouble())
        return decay * safetyFactor.value + clearance.value
    }

    private fun halt(
        player: LocalPlayer,
        boat: AbstractBoat,
    ) {
        brake(boat)

        val velocity = boat.deltaMovement
        if (sqrt(velocity.x * velocity.x + velocity.z * velocity.z) < 0.02) {
            boat.deltaMovement = Vec3(0.0, velocity.y, 0.0)
        }

        if (halted) return
        halted = true

        announce("Halted $hazardDistance blocks from ${hazard.description}.")
        if (alertSound.value) player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 0.6f, 1f)
    }

    private fun clearHalt() {
        if (!halted) return
        halted = false
        announce("Lane clear — resuming.")
    }

    private fun brake(boat: AbstractBoat) {
        val velocity = boat.deltaMovement
        val factor = brakeStrength.value.toDouble()
        boat.deltaMovement = Vec3(velocity.x * factor, velocity.y, velocity.z * factor)
    }

    private fun handleReboat(mc: Minecraft) {
        if (!autoReboat.value) return
        if (reboatAttempts >= maxReboatAttempts.value) return

        if (reboatTimer > 0) {
            reboatTimer--
            return
        }

        val player = mc.player ?: return
        val interaction = mc.gameMode ?: return

        val nearest = nearestBoat(mc)
        if (nearest != null) {
            interaction.interact(player, nearest, EntityHitResult(nearest), InteractionHand.MAIN_HAND)
            reboatTimer = reboatDelay.value
            reboatAttempts++
            return
        }

        val slot = InventoryManager.findHotbarSlot { it.`is`(ItemTags.BOATS) }
        if (slot == -1) {
            reboatAttempts = maxReboatAttempts.value
            announce("Out of a boat with none in the hotbar — stopping here.")
            return
        }

        InventoryManager.swapUnlessHeld(slot) {
            interaction.useItem(player, InteractionHand.MAIN_HAND)
        }

        reboatTimer = 5
        reboatAttempts++

        if (reboatAttempts >= maxReboatAttempts.value) {
            announce("Gave up remounting after $reboatAttempts attempts.")
        }
    }

    private fun nearestBoat(mc: Minecraft): AbstractBoat? {
        val player = mc.player ?: return null
        val world = mc.level ?: return null

        var best: AbstractBoat? = null
        var bestSq = (mountRange.value * mountRange.value).toDouble()

        for (entity in world.entitiesForRendering()) {
            if (entity !is AbstractBoat) continue
            if (entity.isVehicle()) continue

            val distanceSq = entity.distanceToSqr(player)
            if (distanceSq > bestSq) continue

            bestSq = distanceSq
            best = entity
        }

        return best
    }

    private fun trackDistance(player: LocalPlayer) {
        // After a world change the first tick re-seeds, so a teleport does not count.
        if (!distanceSeeded) {
            lastX = player.x
            lastZ = player.z
            distanceSeeded = true
            return
        }

        val dx = player.x - lastX
        val dz = player.z - lastZ
        traveled += sqrt(dx * dx + dz * dz)
        lastX = player.x
        lastZ = player.z
    }

    private fun updateStatus(
        player: LocalPlayer,
        boat: AbstractBoat,
    ) {
        if (!showStatus.value) return

        statusTicks++
        if (statusTicks < 10) return
        statusTicks = 0

        val velocity = boat.deltaMovement
        val blocksPerSecond = sqrt(velocity.x * velocity.x + velocity.z * velocity.z) * 20.0
        val km = oneDecimal((traveled / 1000.0).toFloat())

        player.displayClientMessage(Component.literal("BoatHighway: ${blocksPerSecond.roundToInt()} b/s | $km km"), true)
    }

    private fun snap(
        yaw: Float,
        step: Float,
    ): Float {
        val wrapped = Mth.wrapDegrees(yaw)
        return Mth.wrapDegrees((wrapped / step).roundToInt() * step)
    }

    private fun heading(boat: AbstractBoat): Vec3 {
        val yaw = Math.toRadians(boat.yRot.toDouble())
        return Vec3(-sin(yaw), 0.0, cos(yaw))
    }

    private fun isIce(state: BlockState) = state.`is`(Blocks.ICE) ||
        state.`is`(Blocks.PACKED_ICE) ||
        state.`is`(Blocks.BLUE_ICE) ||
        state.`is`(Blocks.FROSTED_ICE)

    private fun announce(message: String) {
        mc.player?.displayClientMessage(Component.literal("BoatHighway: $message"), false)
    }

    private companion object {
        const val PAGE_STEER = "Steer"
        const val PAGE_SAFETY = "Safety"
        const val PAGE_REBOAT = "Reboat"
        const val PAGE_BYPASS = "Bypass"
    }
}
