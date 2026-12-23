package dev.delicate.util.player

import dev.delicate.mixin.accessor.BlockStatePredictionHandlerAccessor
import dev.delicate.mixin.accessor.ClientLevelAccessor
import dev.delicate.mixin.accessor.InteractionManagerAccessor
import dev.delicate.util.ActionScheduler
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.NcpModel
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Input
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

enum class PlaceMode {
    /** Aim, wait until the server holds the look, place one block per tick. Grim-safe. */
    STRICT,

    /** Send a look packet and place immediately. */
    PACKET,

    /** Place without touching rotation. Same treatment as PACKET under `aimedPlacements`. */
    NONE,
}

/** How a click into empty air is sent, for a block with nothing beside it to go against. */
enum class AirClick {
    /** Hands the block to the offhand for the click and takes it back, as 2b2t clients do. Stock Grim still cancels it. */
    SWAP,

    /** Clicks with the block in hand, for servers that don't check. */
    DIRECT,
}

class PlacementTarget(
    val pos: BlockPos,
    val support: BlockPos,
    val face: Direction,
    val hit: Vec3,
    /** A block with no collision (a cobweb) that may be placed where an entity stands. */
    val passable: Boolean = false,
    /** Set when the click goes on the empty cell itself ([support] is [pos]), and how it's sent. */
    val air: AirClick? = null,
    /**
     * Set when the server may well refuse the click, as with a mid-air one it hasn't kept before. Its slot reaches the
     * server a few ticks first ([InventoryManager.settled]) and the stack's count is left to the server, so a refusal
     * leaves nothing wrong on screen.
     */
    val refusable: Boolean = false,
)

object BlockPlacer {
    /** Room around NoCheatPlus's Scaffold zone (1 to 2 blocks below the feet, under 2 from them) for the server's view of the feet. */
    private const val SCAFFOLD_SPARE = 0.5

    private val mc
        get() = Minecraft.getInstance()

    private val candidates = arrayOfNulls<PlacementTarget>(6)

    /** Grim's `PositionPlace` test against the clicked block's collision bounds. */
    fun isFaceVisible(
        world: Level,
        player: LocalPlayer,
        support: BlockPos,
        face: Direction,
    ): Boolean {
        val shape = world.getBlockState(support).getCollisionShape(world, support)
        val box = if (shape.isEmpty) AABB(support) else shape.bounds().move(support)

        return when (face) {
            Direction.UP -> player.eyeY >= box.maxY
            Direction.DOWN -> player.eyeY <= box.minY
            Direction.NORTH -> player.z <= box.minZ
            Direction.SOUTH -> player.z >= box.maxZ
            Direction.WEST -> player.x <= box.minX
            Direction.EAST -> player.x >= box.maxX
        }
    }

    /** tickCount of the last placement; equal values share a movement packet. */
    private var lastPlaceTick = Int.MIN_VALUE

    private val CLICKABLE_LAST = booleanArrayOf(false, true)

    private val SUPPORT_ORDER =
        arrayOf(
            Direction.DOWN,
            Direction.NORTH,
            Direction.SOUTH,
            Direction.EAST,
            Direction.WEST,
            Direction.UP,
        )

    fun resolve(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
        requireLineOfSight: Boolean = false,
        /** For blocks with no collision, such as cobwebs, which may go where an entity stands. */
        passable: Boolean = false,
    ): PlacementTarget? {
        if (passable) {
            if (!world.getBlockState(pos).canBeReplaced()) return null
        } else if (!canOccupy(world, pos)) {
            return null
        }

        val eyeX = player.x
        val eyeY = player.eyeY
        val eyeZ = player.z

        var count = 0

        for (direction in Direction.entries) {
            val support = pos.relative(direction)
            val state = world.getBlockState(support)

            if (state.isAir || state.canBeReplaced()) continue
            if (!state.fluidState.isEmpty) continue

            val face = direction.opposite
            if (!player.isWithinBlockInteractionRange(support, 0.0)) continue
            if (AntiCheatConfig.strictDirection && !isFaceVisible(world, player, support, face)) continue
            if (AntiCheatConfig.ncp && !NcpModel.blockVisible(world, player, support)) continue

            val hit = Vec3.atCenterOf(support).add(face.unitVec3.scale(0.5))
            candidates[count++] = PlacementTarget(pos, support, face, hit, passable)
        }

        if (count == 0) return null

        sortByEyeDistance(count, eyeX, eyeY, eyeZ)

        // A block that opens when clicked is the last resort: placing against it takes a sneak.
        for (clickable in CLICKABLE_LAST) {
            for (i in 0 until count) {
                val target = candidates[i] ?: continue
                if (opens(world, target) != clickable) continue
                if (requireLineOfSight && !hasLineOfSight(world, player, target)) continue
                return target
            }
        }

        return null
    }

    /** Whether clicking [target] would work the block it lands on instead of placing, unless sneaking. */
    private fun opens(
        world: Level,
        target: PlacementTarget,
    ): Boolean = target.air == null && ClickableBlocks.opens(world.getBlockState(target.support))

    /**
     * A click on the empty cell [pos] itself, for a block with nothing beside it. Takes the visible face nearest the
     * eye.
     */
    fun resolveAir(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
        click: AirClick,
        requireLineOfSight: Boolean = false,
        /** The server hasn't kept a block clicked this way yet: see [PlacementTarget.refusable]. */
        refusable: Boolean = false,
    ): PlacementTarget? {
        // NoCheatPlus `Against` cancels any block placed against air.
        if (AntiCheatConfig.ncp) return null
        if (!canOccupy(world, pos)) return null
        if (!player.isWithinBlockInteractionRange(pos, 0.0)) return null

        var count = 0

        for (face in Direction.entries) {
            if (AntiCheatConfig.strictDirection && !isFaceVisible(world, player, pos, face)) continue

            val hit = Vec3.atCenterOf(pos).add(face.unitVec3.scale(0.5))
            candidates[count++] = PlacementTarget(pos, pos, face, hit, air = click, refusable = refusable)
        }

        if (count == 0) return null

        sortByEyeDistance(count, player.x, player.eyeY, player.z)

        for (i in 0 until count) {
            val target = candidates[i] ?: continue
            if (requireLineOfSight && !hasLineOfSight(world, player, target)) continue
            return target
        }

        return null
    }

    fun resolveOrSupport(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
        skip: Set<BlockPos> = emptySet(),
    ): PlacementTarget? {
        if (!skip.contains(pos)) {
            resolve(world, player, pos)?.let { return it }
        }

        for (direction in SUPPORT_ORDER) {
            val support = pos.relative(direction)

            if (skip.contains(support)) continue
            if (!canOccupy(world, support)) continue
            if (!player.isWithinBlockInteractionRange(support, 0.0)) continue

            resolve(world, player, support)?.let { return it }
        }

        return null
    }

    /**
     * Whether a click that changed [pos] still waits on the server. Once this is false, [pos] shows what the server
     * has.
     */
    fun awaitingServer(pos: BlockPos): Boolean {
        val level = mc.level ?: return false

        @Suppress("CAST_NEVER_SUCCEEDS")
        val handler = (level as ClientLevelAccessor).getPredictionHandler()

        @Suppress("CAST_NEVER_SUCCEEDS")
        return (handler as BlockStatePredictionHandlerAccessor).getServerVerifiedStates().containsKey(pos.asLong())
    }

    fun canOccupy(
        world: Level,
        pos: BlockPos,
    ): Boolean {
        if (!world.getBlockState(pos).canBeReplaced()) return false

        val box = AABB(pos)
        return world.getEntities(null, box).none { it is LivingEntity && it.isAlive }
    }

    fun submit(
        owner: Any,
        target: PlacementTarget,
        hand: InteractionHand = InteractionHand.MAIN_HAND,
        mode: PlaceMode = PlaceMode.STRICT,
        priority: Int = 0,
        speed: Float = 180f,
        silentSlot: Int? = null,
        onPlaced: (() -> Unit)? = null,
        yaw: Float? = null,
        pitch: Float? = null,
        /** Hold [silentSlot] on the server only, swing by packet and aim silently: nothing moves on screen. */
        silent: Boolean = false,
        /**
         * Hold [silentSlot] on the server only, leaving the visible hotbar alone. Defaults to the Swaps module's
         * setting.
         */
        serverSlot: Boolean = silent || InventoryManager.silentSwaps,
    ) {
        val player = mc.player ?: return

        when {
            mode == PlaceMode.STRICT -> submitStrict(owner, target, hand, priority, speed, silentSlot, onPlaced, yaw, pitch, silent, serverSlot)

            // Keep the block the caller had in hand: bursts run inside a slot swap, which may be held on the server only.
            AntiCheatConfig.aimedPlacements -> {
                val inHand = silentSlot ?: InventoryManager.sentSlot().takeIf { it in 0..8 } ?: player.inventory.selectedSlot
                val serverOnly = serverSlot || InventoryManager.serverAction
                submitStrict(owner, target, hand, priority, speed, inHand, onPlaced, yaw, pitch, silent, serverOnly)
            }

            mode == PlaceMode.PACKET -> {
                sendLookAt(player, target.hit, yaw, pitch)
                execute(owner, target, hand, false, silentSlot, onPlaced, silent, serverSlot)
            }

            else -> execute(owner, target, hand, false, silentSlot, onPlaced, silent, serverSlot)
        }
    }

    private fun submitStrict(
        owner: Any,
        target: PlacementTarget,
        hand: InteractionHand,
        priority: Int,
        speed: Float,
        silentSlot: Int?,
        onPlaced: (() -> Unit)?,
        yaw: Float?,
        pitch: Float?,
        silent: Boolean,
        serverSlot: Boolean,
    ) {
        val player = mc.player ?: return

        val customLook = yaw != null && pitch != null
        if (!customLook && ActionScheduler.inActionWindow && heldLookCovers(player, target) && placeAllowedNow(player)) {
            // A refusable click still waiting on its slot is kept, as one waiting on the aim is, and tried again every tick.
            if (execute(owner, target, hand, false, silentSlot, onPlaced, silent, serverSlot, retried = true) || !target.refusable) return
        }

        aimAt(owner, target, priority, speed, yaw, pitch, silent)

        // Retained until the head arrives; re-aim each retry so the request doesn't expire.
        ActionScheduler.submitRetained(owner) {
            if (mc.player == null) {
                true
            } else {
                aimAt(owner, target, priority, speed, yaw, pitch, silent)
                execute(owner, target, hand, true, silentSlot, onPlaced, silent, serverSlot)
            }
        }
    }

    /** Grim `RotationPlace`: the look the server holds must meet the clicked block. */
    fun heldLookCovers(
        player: LocalPlayer,
        target: PlacementTarget,
    ): Boolean {
        if (!Interactions.heldLookMeets(player, AABB(target.support), player.blockInteractionRange())) return false
        if (!AntiCheatConfig.ncp) return true
        // NoCheatPlus `Scaffold` Angle: the look has to point into the clicked face, not only cross the block.
        val look = RotationManager.heldLook() ?: return false
        val dir = dev.delicate.util.rotation.viewVector(look.y, look.x)
        val face = target.face
        return dir.x * face.stepX + dir.y * face.stepY + dir.z * face.stepZ < 0.0
    }

    /** Within the limiter, and one placement per movement packet and none after a hit under experimental checks (Grim `MultiPlace`). */
    private fun placeAllowedNow(player: LocalPlayer): Boolean {
        if (AntiCheatConfig.singleActionPerTick && player.tickCount == lastPlaceTick) return false
        return PacketLedger.mayPlace() && PacketLedger.canPlace()
    }

    /**
     * Clicks [target] this instant, with a look packet first when [look] is set: for a module reacting to a packet
     * between ticks.
     */
    fun placeNow(
        owner: Any,
        target: PlacementTarget,
        hand: InteractionHand = InteractionHand.MAIN_HAND,
        look: Boolean = true,
        silentSlot: Int? = null,
        /** Hold [silentSlot] on the server only and swing by packet, as in [submit]. */
        silent: Boolean = false,
        /** Hold [silentSlot] on the server only, keeping the swing on screen, as in [submit]. */
        serverSlot: Boolean = silent || InventoryManager.silentSwaps,
        onPlaced: (() -> Unit)? = null,
    ) {
        val player = mc.player ?: return
        if (look) sendLookAt(player, target.hit, null, null)
        execute(owner, target, hand, false, silentSlot, onPlaced, silent, serverSlot)
    }

    /** Sends a look packet with [yaw] and [pitch], outside the movement packet. */
    fun sendLook(
        player: LocalPlayer,
        yaw: Float,
        pitch: Float,
    ) = sendLookAt(player, player.position(), yaw, pitch)

    /** Sends a look packet by hand. A no-op under `aimedPlacements`, which never sends one. */
    fun restoreLook() {
        if (AntiCheatConfig.aimedPlacements) return

        val player = mc.player ?: return
        val network = player.connection

        network.send(
            ServerboundMovePlayerPacket.Rot(
                player.yRot,
                player.xRot,
                player.onGround(),
                player.horizontalCollision,
            ),
        )
    }

    private fun sendLookAt(
        player: LocalPlayer,
        hit: Vec3,
        lookYaw: Float?,
        lookPitch: Float?,
    ) {
        val network = player.connection

        val (yaw, pitch) =
            if (lookYaw != null && lookPitch != null) {
                lookYaw to lookPitch
            } else {
                RotationUtil.rotationsTo(Vec3(player.x, player.eyeY, player.z), hit)
            }

        network.send(
            ServerboundMovePlayerPacket.Rot(
                RotationManager.unrepeatedYaw(yaw),
                pitch,
                player.onGround(),
                player.horizontalCollision,
            ),
        )
    }

    /**
     * Aims [owner]'s rotation request at [target] from the current eye position, or at [lookYaw] and [lookPitch] when
     * both are given.
     */
    private fun aimAt(
        owner: Any,
        target: PlacementTarget,
        priority: Int,
        speed: Float,
        lookYaw: Float?,
        lookPitch: Float?,
        silent: Boolean,
    ) {
        val player = mc.player ?: return
        val (yaw, pitch) =
            if (lookYaw != null && lookPitch != null) {
                lookYaw to lookPitch
            } else {
                RotationUtil.rotationsTo(Vec3(player.x, player.eyeY, player.z), target.hit)
            }

        if (silent) RotationManager.submit(owner, yaw, pitch, priority, speed, silent = true) else RotationManager.submit(owner, yaw, pitch, priority, speed)
    }

    /**
     * Returns false only for "retry next tick"; true when placed or no longer valid. [retried] when a false result is
     * tried again next tick.
     */
    private fun execute(
        owner: Any,
        target: PlacementTarget,
        hand: InteractionHand,
        strict: Boolean,
        silentSlot: Int?,
        onPlaced: (() -> Unit)?,
        silent: Boolean = false,
        serverSlot: Boolean = silent,
        retried: Boolean = strict,
    ): Boolean {
        val player = mc.player ?: return true
        val world = mc.level ?: return true
        val interaction = mc.gameMode ?: return true

        if (strict) {
            val covered = heldLookCovers(player, target)

            if (!covered) {
                if (!RotationManager.owns(owner)) {
                    // Outranked: give up. Merely not resolved yet: retry.
                    return RotationManager.isOutranked(owner) && dropped(owner, target)
                }

                // NoCheatPlus checks the look against the clicked face, so a settled aim at another target is no use.
                if (AntiCheatConfig.ncp || !RotationManager.isSettled(owner)) return false
            }

            // An aim covers one block; a second one needs its own packet (Grim `MultiPlace` too).
            if (player.tickCount == lastPlaceTick && (!covered || AntiCheatConfig.singleActionPerTick)) return false
        }

        val free = if (target.passable) world.getBlockState(target.pos).canBeReplaced() else canOccupy(world, target.pos)
        if (!free) return dropped(owner, target)
        if (target.air == null && world.getBlockState(target.support).isAir) return dropped(owner, target)
        if (!player.isWithinBlockInteractionRange(target.support, 0.0)) return dropped(owner, target)
        if (AntiCheatConfig.ncp && (target.air != null || !NcpModel.blockVisible(world, player, target.support))) return dropped(owner, target)

        // Over the limiter, or the tick already holds another click or a hit: a strict placement waits, an unaimed one is dropped.
        if (!PacketLedger.mayPlace() || !PacketLedger.canPlace()) return !strict && dropped(owner, target)
        if (swapsHands(target, hand) && !PacketLedger.canSend(PacketLedger.Category.ACTION, 2)) return !strict && dropped(owner, target)
        val sneak = opens(world, target) && !player.isShiftKeyDown
        if (sneak && !PacketLedger.canSend(PacketLedger.Category.ACTION, 2)) return !strict && dropped(owner, target)
        // Grim resends the main-hand slot when it refuses a click from there; a Swap air click goes from the offhand.
        if (target.refusable && hand == InteractionHand.MAIN_HAND && !swapsHands(target, hand)) {
            if (!InventoryManager.settled(owner, silentSlot ?: player.inventory.selectedSlot, retried)) return false
        }

        if (silentSlot != null) {
            val swap =
                when {
                    !serverSlot -> InventoryManager::withSlot
                    AntiCheatConfig.ncp && inScaffoldZone(player, target.pos) -> InventoryManager::withServerSlotForNcpPlace
                    else -> InventoryManager::withServerSlot
                }
            if (!swap(silentSlot) { place(interaction, player, hand, target, silent, sneak) }) return false
        } else {
            place(interaction, player, hand, target, silent, sneak)
        }

        lastPlaceTick = player.tickCount
        // Moved on to a click that needs no settling: a slot still held for an earlier one goes back.
        if (!target.refusable) InventoryManager.releaseSettle(owner)

        onPlaced?.invoke()
        return true
    }

    /**
     * Whether NoCheatPlus may run its Scaffold check on a place at [pos]: 1 to 2 blocks below the feet and under 2 from
     * them, with [SCAFFOLD_SPARE] each way, as the server's feet can be a move behind.
     */
    private fun inScaffoldZone(
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        val below = player.y - pos.y
        if (below < 1.0 - SCAFFOLD_SPARE || below >= 2.0 + SCAFFOLD_SPARE) return false
        return player.position().distanceTo(Vec3(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble())) < 2.0 + SCAFFOLD_SPARE
    }

    /** [target] is given up, so the slot [InventoryManager.settled] held on the server for it goes back. True, as [execute] returns. */
    private fun dropped(
        owner: Any,
        target: PlacementTarget,
    ): Boolean {
        if (target.refusable) InventoryManager.releaseSettle(owner)
        return true
    }

    private fun place(
        interaction: MultiPlayerGameMode,
        player: LocalPlayer,
        hand: InteractionHand,
        target: PlacementTarget,
        silent: Boolean,
        sneak: Boolean,
    ) {
        val hit = BlockHitResult(target.hit, target.face, target.support, false)
        val air = target.air

        when {
            air != null -> clickAir(interaction, player, hand, hit, air, target.refusable)
            sneak -> sneaking(player) { keepingCount(player, hand, target.refusable) { interaction.useItemOn(player, hand, hit) } }
            else -> keepingCount(player, hand, target.refusable) { interaction.useItemOn(player, hand, hit) }
        }
        Interactions.swingUse(player, hand, silent)
    }

    /**
     * Runs [click] from [hand]. A click the server may refuse ([refusable]) leaves the count to the server: whatever
     * the prediction took is put back. Grim's refusal resends a main-hand slot, which [HotbarResync] checks.
     */
    private inline fun keepingCount(
        player: LocalPlayer,
        hand: InteractionHand,
        refusable: Boolean,
        click: () -> InteractionResult,
    ): InteractionResult {
        if (!refusable) return click()
        val stack = player.getItemInHand(hand)
        val count = stack.count
        val result = click()
        if (count > 0 && player.getItemInHand(hand) === stack) stack.count = count
        if (hand == InteractionHand.MAIN_HAND) HotbarResync.watch(player, player.inventory.selectedSlot, player.mainHandItem)
        return result
    }

    /** Sneaks for [click] alone, on both sides: the client's prediction reads the key, and the server the input packet. */
    private fun sneaking(
        player: LocalPlayer,
        click: () -> Unit,
    ) {
        val held = player.input.keyPresses
        val sneak = Input(held.forward(), held.backward(), held.left(), held.right(), held.jump(), true, held.sprint())
        player.connection.send(ServerboundPlayerInputPacket(sneak))
        player.input.keyPresses = sneak
        try {
            click()
        } finally {
            player.input.keyPresses = held
            player.connection.send(ServerboundPlayerInputPacket(held))
        }
    }

    private fun swapsHands(
        target: PlacementTarget,
        hand: InteractionHand,
    ): Boolean = target.air == AirClick.SWAP && hand == InteractionHand.MAIN_HAND

    /** The air click the AntiCheat module's Placements setting, or 2b2t's own rules, call for: Paper needs the offhand swap. */
    fun defaultAirClick(): AirClick = if (AntiCheatConfig.paperPlacements) AirClick.SWAP else AirClick.DIRECT

    /**
     * Clicks the block in [hand] into the empty cell [hit] names, sent the way [click] says; [refusable] when the
     * server hasn't kept a block clicked this way yet.
     */
    fun clickAir(
        interaction: MultiPlayerGameMode,
        player: LocalPlayer,
        hand: InteractionHand,
        hit: BlockHitResult,
        click: AirClick,
        refusable: Boolean = false,
    ): InteractionResult = if (click == AirClick.SWAP && hand == InteractionHand.MAIN_HAND) {
        placeFromOffhand(interaction, player, hit, refusable)
    } else {
        keepingCount(player, hand, refusable) { interaction.useItemOn(player, hand, hit) }
    }

    /** The 2b2t air click: the server gets the held block swapped into the offhand, clicked from there and swapped back. */
    private fun placeFromOffhand(
        interaction: MultiPlayerGameMode,
        player: LocalPlayer,
        hit: BlockHitResult,
        refusable: Boolean,
    ): InteractionResult {
        val level = mc.level ?: return InteractionResult.FAIL
        if (!level.worldBorder.isWithinBounds(hit.blockPos)) return InteractionResult.FAIL

        @Suppress("CAST_NEVER_SUCCEEDS")
        val accessor = interaction as InteractionManagerAccessor

        // The server has to hold the block's slot before it swaps it into the offhand.
        accessor.syncCarriedItem()

        // The prediction takes the block from the main hand, but the server places from its offhand and a refusal
        // resends only that. So for a refusable click the predicted loss is put back; otherwise it stays, so an emptied
        // stack doesn't linger on screen.
        val stack = player.mainHandItem
        val count = stack.count
        var result: InteractionResult = InteractionResult.PASS
        player.connection.send(swapHands())
        accessor.invokeStartPrediction(level) { sequence ->
            result = accessor.invokePerformUseItemOn(player, InteractionHand.MAIN_HAND, hit)
            ServerboundUseItemOnPacket(InteractionHand.OFF_HAND, hit, sequence)
        }
        // The click bypasses useItemOn, so its attack-timer follow is here.
        Interactions.followServerReset(player, result)
        if (refusable && count > 0 && player.mainHandItem === stack) stack.count = count
        player.connection.send(swapHands())
        return result
    }

    private fun swapHands() = ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ZERO, Direction.DOWN)

    private fun sortByEyeDistance(
        count: Int,
        eyeX: Double,
        eyeY: Double,
        eyeZ: Double,
    ) {
        for (i in 1 until count) {
            val current = candidates[i] ?: continue
            val key = distanceSq(current, eyeX, eyeY, eyeZ)

            var j = i - 1
            while (j >= 0) {
                val other = candidates[j] ?: break
                if (distanceSq(other, eyeX, eyeY, eyeZ) <= key) break
                candidates[j + 1] = other
                j--
            }
            candidates[j + 1] = current
        }
    }

    private fun distanceSq(
        target: PlacementTarget,
        x: Double,
        y: Double,
        z: Double,
    ): Double {
        val dx = target.hit.x - x
        val dy = target.hit.y - y
        val dz = target.hit.z - z
        return dx * dx + dy * dy + dz * dz
    }

    private fun hasLineOfSight(
        world: Level,
        player: LocalPlayer,
        target: PlacementTarget,
    ): Boolean {
        val eyes = Vec3(player.x, player.eyeY, player.z)

        val result =
            world.clip(
                ClipContext(
                    eyes,
                    target.hit,
                    ClipContext.Block.OUTLINE,
                    ClipContext.Fluid.NONE,
                    player,
                ),
            )

        if (result.type != HitResult.Type.BLOCK) return true
        return result.blockPos == target.support
    }
}
