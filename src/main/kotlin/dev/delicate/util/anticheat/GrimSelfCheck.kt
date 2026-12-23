package dev.delicate.util.anticheat

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket
import net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** Grim's packet checks, run on our own outgoing packets. */
object GrimSelfCheck : Resettable {
    private val mc
        get() = Minecraft.getInstance()

    @Volatile
    var enabled = false

    val flags = LinkedHashMap<String, CheckFlag>()

    /** Called on every flag, for alerts. */
    var listener: ((CheckFlag) -> Unit)? = null

    /** Grim's eye heights for every pose: swimming/gliding, sneaking, standing. */
    private val EYE_HEIGHTS = doubleArrayOf(0.4, 1.27, 1.62)

    private const val THRESHOLD = 0.0002
    private const val REACH_THRESHOLD = 0.0005

    // PacketOrderB
    private var swungSinceAttack = true
    private var attackAwaitingSwing = false

    // Post
    private var sentFlying = false
    private var postAction: String? = null

    // BadPacketsF
    private var lastSprint = false
    private var sprintExempt = true

    // PositionBreakB
    private var abortFace: Direction? = null

    // Aim checks
    private var hasRotation = false
    private var lastDeltaYaw = 0f

    // BadPacketsH
    private var lastSequence = 0

    // ElytraB / ElytraC
    private var glideAwaitingJump = false
    private var glideThisTick = false
    private var glideLastTick = false

    // WrongBreak
    private var lastStart: BlockPos? = null
    private var lastStartInstant = false
    private var lastCancelled: BlockPos? = null

    // PacketOrderO / BadPacketsZ
    private var movedBeforeTickEnd = false
    private var inputThisTick = false

    // Per-tick state for the experimental order checks.
    private var swungThisTick = false
    private var dugThisTick = false
    private var blockThisTick = false
    private var entityThisTick = false

    /** A finish, abort, or start on a block that is not instant: Grim `PacketOrderI` then rejects a place or use. */
    private var digBlocksUse = false
    private var attackedEntity = Int.MIN_VALUE
    private var placeKey: String? = null
    private var breakKey: String? = null

    /** Look checks Grim runs after the next movement packet. */
    private class PendingLook(
        val check: String,
        val experimental: Boolean,
        val x: Double,
        val y: Double,
        val z: Double,
        val box: AABB,
        val range: Double,
        val entity: Boolean,
    )

    private val pendingLooks = ArrayList<PendingLook>(4)

    fun onPacket(
        packet: Packet<*>,
        kind: PacketLedger.Kind,
    ) {
        if (!enabled) return
        val player = mc.player ?: return

        packetOrderB(packet, kind)
        post(kind, player)
        packetOrderO(packet, kind)

        when (kind) {
            PacketLedger.Kind.MOVE -> onMove(packet as ServerboundMovePlayerPacket)
            PacketLedger.Kind.SWING -> swungThisTick = true
            PacketLedger.Kind.SLOT -> onSlot(packet as ServerboundSetCarriedItemPacket)
            PacketLedger.Kind.COMMAND -> onCommand(packet as ServerboundPlayerCommandPacket)
            PacketLedger.Kind.ATTACK -> onAttack(player, AttackPackets.entityId(packet as ServerboundInteractPacket))
            PacketLedger.Kind.USE_ON -> onPlace(player, packet as ServerboundUseItemOnPacket)
            PacketLedger.Kind.USE -> onUse(packet as ServerboundUseItemPacket)
            PacketLedger.Kind.DIG -> onDig(player, packet as ServerboundPlayerActionPacket)
            PacketLedger.Kind.PLAYER_ACTION -> onPlayerAction(packet as ServerboundPlayerActionPacket)
            PacketLedger.Kind.CLICK, PacketLedger.Kind.CLOSE -> onInventory(kind)
            PacketLedger.Kind.INTERACT -> onInteract()
            PacketLedger.Kind.INPUT -> onInput()
            PacketLedger.Kind.PONG -> checkGlideJump()
            else -> Unit
        }
    }

    /** After the ledger has taken a tick packet: rotation-dependent checks, then the new tick. */
    fun onTickPacket() {
        if (!enabled) return

        checkGlideJump()
        resolveLooks()

        if (useRotations > 0 && (useYaw != PacketLedger.lastYaw || usePitch != PacketLedger.lastPitch)) {
            flag("BadPacketsJ", "used at %.2f/%.2f, tick sent %.2f/%.2f".format(useYaw, usePitch, PacketLedger.lastYaw, PacketLedger.lastPitch))
        }
        useRotations = 0

        if (dugThisTick && !swungThisTick) flag("NoSwingBreak", "dug without a swing", true)

        if (TimerBalance.overdrewWhileFast) {
            flag("Timer", "tick packets ran ahead of real time by more than the drift and ping Grim allows")
        }

        glideLastTick = glideThisTick
        glideThisTick = false
        swungThisTick = false
        dugThisTick = false
        blockThisTick = false
        entityThisTick = false
        digBlocksUse = false
        attackedEntity = Int.MIN_VALUE
        placeKey = null
        breakKey = null

        sentFlying = true
        postAction = null
        movedBeforeTickEnd = true
    }

    fun onTickEnd() {
        if (!enabled) return

        checkGlideJump()
        movedBeforeTickEnd = false
        inputThisTick = false
    }

    private fun flag(
        check: String,
        detail: String,
        experimental: Boolean = false,
    ) {
        val entry = flags.getOrPut(check) { CheckFlag(check, experimental) }
        entry.hit(detail)
        listener?.invoke(entry)
    }

    // ---- Order ----

    /** Every attack needs a punch since the last one, and right after it. */
    private fun packetOrderB(
        packet: Packet<*>,
        kind: PacketLedger.Kind,
    ) {
        if (packet is ServerboundSwingPacket) {
            swungSinceAttack = true
            attackAwaitingSwing = false
            return
        }

        // Grim checks a spear jab's swing only for clients older than 26.3; a 26.3 jab is the STAB alone.
        if (packet is ServerboundPlayerActionPacket && packet.action == ServerboundPlayerActionPacket.Action.STAB) return
        if (kind == PacketLedger.Kind.ATTACK) {
            if (!swungSinceAttack) flag("PacketOrderB", "attacked without swinging since the last attack")
            attackAwaitingSwing = true
            swungSinceAttack = false
            return
        }

        if (isAsync(packet)) return
        if (attackAwaitingSwing) flag("PacketOrderB", "attack not followed by a main-hand swing")
        attackAwaitingSwing = false
    }

    /** An action after the tick packet and before the next transaction reply. */
    private fun post(
        kind: PacketLedger.Kind,
        player: LocalPlayer,
    ) {
        if (kind == PacketLedger.Kind.PONG) {
            val action = postAction
            if (sentFlying && action != null) flag("Post", "$action sent after the tick, before a transaction reply")
            postAction = null
            sentFlying = false
            return
        }

        if (!sentFlying || postAction != null) return

        val action =
            when (kind) {
                PacketLedger.Kind.SLOT -> "slot change"
                PacketLedger.Kind.ATTACK -> "attack"
                PacketLedger.Kind.INTERACT -> "interact"
                PacketLedger.Kind.USE_ON -> "place"
                PacketLedger.Kind.USE -> "use"
                PacketLedger.Kind.DIG, PacketLedger.Kind.PLAYER_ACTION -> "dig/action"
                PacketLedger.Kind.COMMAND -> if (player.isPassenger) null else "player command"
                else -> null
            }

        postAction = action
    }

    /** Nothing but async packets between the movement packet and the tick end. */
    private fun packetOrderO(
        packet: Packet<*>,
        kind: PacketLedger.Kind,
    ) {
        if (!movedBeforeTickEnd) return
        if (kind == PacketLedger.Kind.MOVE || kind == PacketLedger.Kind.TICK_END || isAsync(packet)) return

        flag("PacketOrderO", "${kind.name.lowercase()} between the movement packet and the tick end", true)
    }

    // ---- Rotation ----

    private fun onMove(packet: ServerboundMovePlayerPacket) {
        checkGlideJump()

        val teleport = PacketLedger.isTeleportAnswer(packet)

        // Vanilla sends one movement packet per tick. Grim simulates every one as a tick of its own.
        if (!teleport && PacketLedger.movesThisTick >= 1) {
            flag("Timer", "hand-sent movement packet: an extra tick Grim simulates (Simulation) and counts (Timer)")
        }

        if (!packet.hasRotation()) return

        val yaw = packet.getYRot(0f)
        val pitch = packet.getXRot(0f)

        if (abs(pitch) > 90f) flag("BadPacketsD", "pitch $pitch")

        if (hasRotation && !teleport) {
            if (yaw == PacketLedger.lastYaw && pitch == PacketLedger.lastPitch) {
                flag("AimDuplicateLook", "rotation packet without a rotation change")
            }

            val delta = yaw - PacketLedger.lastYaw
            if (abs(yaw) < 360f && abs(delta) > 320f && abs(lastDeltaYaw) < 30f) {
                flag("AimModulo360", "yaw snapped ${"%.0f".format(delta)}°")
            }
            lastDeltaYaw = delta
        }

        hasRotation = true
    }

    // ---- Slots and inventory ----

    private fun onSlot(packet: ServerboundSetCarriedItemPacket) {
        if (packet.slot == PacketLedger.lastSlot) flag("BadPacketsA", "duplicate slot ${packet.slot}")

        if (PacketLedger.tick.holdsSlot || glideThisTick) {
            flag("PacketOrderE", "slot change after an action this tick", true)
        }
    }

    private fun onInventory(kind: PacketLedger.Kind) {
        val input = PacketLedger.lastInput
        val moving = input.forward() || input.backward() || input.left() || input.right()
        if (!PacketLedger.serverSprinting && !input.shift() && !moving) return

        if (kind == PacketLedger.Kind.CLICK) {
            flag("MultiActionsC", "inventory click while sprinting, sneaking or moving")
        } else {
            flag("MultiActionsD", "inventory close while sprinting, sneaking or moving")
        }
    }

    private fun onInput() {
        if (inputThisTick) flag("BadPacketsZ", "two input packets in one tick", true)
        inputThisTick = true
    }

    private fun onCommand(packet: ServerboundPlayerCommandPacket) {
        when (packet.action) {
            ServerboundPlayerCommandPacket.Action.START_SPRINTING -> sprint(true)

            ServerboundPlayerCommandPacket.Action.STOP_SPRINTING -> sprint(false)

            ServerboundPlayerCommandPacket.Action.START_FALL_FLYING -> {
                if (PacketLedger.lastInput.jump()) {
                    flag("ElytraB", "elytra deployed with jump already held")
                } else {
                    glideAwaitingJump = true
                }

                if (glideThisTick || glideLastTick) flag("ElytraC", "elytra deployed on consecutive ticks")
                glideThisTick = true
            }

            else -> Unit
        }
    }

    private fun sprint(state: Boolean) {
        if (lastSprint == state) {
            if (sprintExempt) {
                sprintExempt = false
            } else {
                flag("BadPacketsF", "duplicate ${if (state) "start" else "stop"} sprinting")
            }
        }
        lastSprint = state
    }

    private fun checkGlideJump() {
        if (!glideAwaitingJump) return
        glideAwaitingJump = false
        if (!PacketLedger.lastInput.jump()) flag("ElytraB", "elytra deployed without pressing jump")
    }

    // ---- Combat ----

    private fun onAttack(
        player: LocalPlayer,
        entityId: Int,
    ) {
        val tick = PacketLedger.tick

        if (attackedEntity != Int.MIN_VALUE && attackedEntity != entityId) {
            flag("MultiInteractA", "hit two entities in one tick", true)
        }
        attackedEntity = entityId

        if (tick.rightClicked || tick.picked || tick.released || tick.dug) {
            flag("PacketOrderI", "attack after a place, use or dig this tick", true)
        }
        if (blockThisTick) flag("MultiActionsF", "entity and block interaction in one tick", true)
        entityThisTick = true
        if (tick.sprintChanged) flag("PacketOrderF", "attack after a sprint change this tick", true)
        if (player.isUsingItem) flag("MultiActionsA", "attack while using an item", true)

        val entity = mc.level?.getEntity(entityId) ?: return
        pendingLooks +=
            PendingLook(
                "Reach",
                false,
                PacketLedger.lastX,
                PacketLedger.lastY,
                PacketLedger.lastZ,
                attackBox(entity),
                // The attribute, not entityInteractionRange(): Reach raises that on our side only, and Grim judges by the server's.
                player.getAttributeValue(Attributes.ENTITY_INTERACTION_RANGE),
                true,
            )
    }

    private fun onInteract() {
        val tick = PacketLedger.tick
        if (tick.released || tick.dug) flag("PacketOrderI", "interact after a release or dig this tick", true)
        if (blockThisTick) flag("MultiActionsF", "entity and block interaction in one tick", true)
        entityThisTick = true
    }

    /** Grim hardcodes the crystal box; other entities get their last tick's travel plus Grim's 0.0005 reach threshold, no 0.1 for 1.9+ clients. */
    private fun attackBox(entity: Entity): AABB = if (entity is EndCrystal) {
        AABB(entity.x - 1.0, entity.y, entity.z - 1.0, entity.x + 1.0, entity.y + 2.0, entity.z + 1.0)
    } else {
        val box = entity.boundingBox
        box.minmax(box.move(entity.xo - entity.x, entity.yo - entity.y, entity.zo - entity.z)).inflate(REACH_THRESHOLD + THRESHOLD)
    }

    // ---- Placing ----

    private fun onUse(packet: ServerboundUseItemPacket) {
        sequence(packet.sequence, "use")
        checkRightClickOrder()
        if (useRotations > 0 && (useYaw != packet.yRot || usePitch != packet.xRot)) flag("BadPacketsJ", "two uses in one tick at different rotations")
        useYaw = packet.yRot
        usePitch = packet.xRot
        useRotations++
    }

    /** Grim BadPacketsJ: a use's rotation must be the rotation the next tick packet leaves the player at. */
    private var useYaw = 0f
    private var usePitch = 0f
    private var useRotations = 0

    private fun onPlace(
        player: LocalPlayer,
        packet: ServerboundUseItemOnPacket,
    ) {
        val level = mc.level ?: return
        val hit = packet.hitResult
        val pos = hit.blockPos
        val face = hit.direction

        sequence(packet.sequence, "place")
        checkRightClickOrder()

        if (entityThisTick) flag("MultiActionsF", "entity and block interaction in one tick", true)
        blockThisTick = true
        if (PacketLedger.placementRepeatsTurn()) flag("DuplicateRotPlace", "the turn before this click repeats the last click's", true)

        val key = "${pos.asLong()}:${face.ordinal}:${hit.location}"
        val previous = placeKey
        if (previous != null && previous != key) flag("MultiPlace", "placed twice in one tick", true)
        placeKey = key

        val cursor = hit.location.subtract(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble())
        if (!cursor.x.isFinite() || !cursor.y.isFinite() || !cursor.z.isFinite()) {
            flag("InvalidPlaceCursor", "non-finite cursor")
        } else if (outside(cursor.x) || outside(cursor.y) || outside(cursor.z)) {
            flag("FabricatedPlace", "cursor $cursor outside the block")
        }

        val state = level.getBlockState(pos)
        if (state.isAir || (!state.fluidState.isEmpty && state.getCollisionShape(level, pos).isEmpty)) {
            flag("AirLiquidPlace", "placed against ${if (state.isAir) "air" else "a liquid"}")
        }

        val shape = state.getShape(level, pos)
        val box = if (shape.isEmpty) AABB(pos) else shape.bounds().move(pos)

        if (hiddenFace(box, face)) flag("PositionPlace", "clicked the ${face.name.lowercase()} face, hidden from the eye")

        val range = player.getAttributeValue(Attributes.BLOCK_INTERACTION_RANGE) + hypot(THRESHOLD, THRESHOLD)
        if (closestEyeDistanceSq(AABB(pos)) > range * range) flag("FarPlace", "placed beyond block reach")

        pendingLooks +=
            PendingLook(
                "RotationPlace",
                false,
                PacketLedger.lastX,
                PacketLedger.lastY,
                PacketLedger.lastZ,
                AABB(pos),
                player.getAttributeValue(Attributes.BLOCK_INTERACTION_RANGE),
                false,
            )
    }

    private fun checkRightClickOrder() {
        val tick = PacketLedger.tick
        if (tick.released || digBlocksUse) flag("PacketOrderI", "place or use after releasing or digging this tick", true)
        if (tick.attacked && !tick.interacted) flag("PacketOrderJ", "place or use after an attack this tick", true)
        if (tick.sprintChanged) flag("PacketOrderF", "place or use after a sprint change this tick", true)
    }

    private fun outside(value: Double): Boolean = value < -7.450580596923828E-9 || value > 1.0 + Math.ulp(1.0f)

    // ---- Breaking ----

    private fun onDig(
        player: LocalPlayer,
        packet: ServerboundPlayerActionPacket,
    ) {
        val action = packet.action
        val pos = packet.pos
        val face = packet.direction

        positionBreakB(action, face)

        if (action == ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK) {
            if (packet.sequence != 0) flag("BadPacketsH", "abort with sequence ${packet.sequence}", true)
            if (pos != lastStart && !lastStartInstant && pos == lastCancelled) flag("WrongBreak", "aborted a block that was not being dug")
            lastCancelled = pos
            lastStart = null
            digBlocksUse = true
            return
        }

        sequence(packet.sequence, "dig")
        dugThisTick = true

        val start = action == ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK
        if (start) {
            if (FastBreakModel.delayBalanceAt() > FastBreakModel.FLAG_BALANCE) flag("FastBreak", "started too soon after the last break")
            val level = mc.level
            lastStartInstant = level != null && level.getBlockState(pos).isAir
            lastCancelled = null
            lastStart = pos
            if (!lastStartInstant) digBlocksUse = true
        } else {
            if (FastBreakModel.breakBalanceAt() > FastBreakModel.FLAG_BALANCE) flag("FastBreak", "finished too early")
            if (pos != lastCancelled && !lastStartInstant && pos != lastStart) flag("WrongBreak", "finished a block that was not being dug")
            digBlocksUse = true
        }

        val key = "${pos.asLong()}:${face.ordinal}"
        val previous = breakKey
        if (previous != null && previous != key) flag("MultiBreak", "dug two blocks in one tick", true)
        breakKey = key

        if (entityThisTick) flag("MultiActionsF", "entity and block interaction in one tick", true)
        blockThisTick = true

        if (PacketLedger.tick.sprintChanged) flag("PacketOrderF", "dig after a sprint change this tick", true)

        val level = mc.level ?: return
        val shape = level.getBlockState(pos).getShape(level, pos)
        val box = if (shape.isEmpty) AABB(pos) else shape.bounds().move(pos)
        if (hiddenFace(box, face)) flag("PositionBreakA", "dug the ${face.name.lowercase()} face, hidden from the eye")

        val range = player.getAttributeValue(Attributes.BLOCK_INTERACTION_RANGE) + hypot(THRESHOLD, THRESHOLD)
        if (closestEyeDistanceSq(AABB(pos)) > range * range) flag("FarBreak", "dug beyond block reach", true)

        pendingLooks +=
            PendingLook(
                "RotationBreak",
                true,
                PacketLedger.lastX,
                PacketLedger.lastY,
                PacketLedger.lastZ,
                AABB(pos),
                player.getAttributeValue(Attributes.BLOCK_INTERACTION_RANGE),
                false,
            )
    }

    /** After an abort on any face but DOWN, the next dig must start on that face. */
    private fun positionBreakB(
        action: ServerboundPlayerActionPacket.Action,
        face: Direction,
    ) {
        if (action == ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK && face == abortFace) abortFace = null

        abortFace?.let { flag("PositionBreakB", "abort on the ${it.name.lowercase()} face, then a different dig") }

        if (action == ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK) {
            abortFace = if (face == Direction.DOWN) null else face
        }
    }

    private fun onPlayerAction(packet: ServerboundPlayerActionPacket) {
        if (packet.pos != BlockPos.ZERO || packet.direction != Direction.DOWN || packet.sequence != 0) {
            flag("BadPacketsL", "${packet.action.name.lowercase()} with a position, face or sequence")
        }

        val action = packet.action
        if (action == ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND ||
            action == ServerboundPlayerActionPacket.Action.DROP_ITEM ||
            action == ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS
        ) {
            val tick = PacketLedger.tick
            if (tick.attacked || tick.released || tick.rightClicked || tick.picked || tick.dug) {
                flag("PacketOrderG", "offhand swap or drop after an action this tick", true)
            }
        }
    }

    private fun sequence(
        sequence: Int,
        what: String,
    ) {
        val expected = lastSequence + 1
        lastSequence = sequence
        if (sequence != expected) flag("BadPacketsH", "$what sequence $sequence, expected $expected", true)
    }

    // ---- Geometry ----

    /** Grim's `PositionPlace`/`PositionBreakA` face test against every possible eye height. */
    private fun hiddenFace(
        box: AABB,
        face: Direction,
    ): Boolean {
        val eyes =
            AABB(
                PacketLedger.lastX,
                PacketLedger.lastY + EYE_HEIGHTS.min(),
                PacketLedger.lastZ,
                PacketLedger.lastX,
                PacketLedger.lastY + EYE_HEIGHTS.max(),
                PacketLedger.lastZ,
            ).inflate(THRESHOLD)

        if (eyes.intersects(box)) return false

        return when (face) {
            Direction.NORTH -> eyes.minZ > box.minZ
            Direction.SOUTH -> eyes.maxZ < box.maxZ
            Direction.EAST -> eyes.maxX < box.maxX
            Direction.WEST -> eyes.minX > box.minX
            Direction.UP -> eyes.maxY < box.maxY
            Direction.DOWN -> eyes.minY > box.minY
        }
    }

    private fun closestEyeDistanceSq(box: AABB): Double {
        var best = Double.MAX_VALUE
        for (height in EYE_HEIGHTS) {
            val x = PacketLedger.lastX
            val y = PacketLedger.lastY + height
            val z = PacketLedger.lastZ
            val dx = x - x.coerceIn(box.minX, box.maxX)
            val dy = y - y.coerceIn(box.minY, box.maxY)
            val dz = z - z.coerceIn(box.minZ, box.maxZ)
            best = minOf(best, dx * dx + dy * dy + dz * dz)
        }
        return best
    }

    /** Look checks, against this packet's rotation and the one before, from the position at action time. */
    private fun resolveLooks() {
        if (pendingLooks.isEmpty()) return

        val player = mc.player
        val looks =
            arrayOf(
                floatArrayOf(PacketLedger.lastYaw, PacketLedger.lastPitch),
                floatArrayOf(PacketLedger.previousYaw, PacketLedger.lastPitch),
                floatArrayOf(PacketLedger.previousYaw, PacketLedger.previousPitch),
            )

        for (pending in pendingLooks) {
            var inside = false
            var nearest = Double.MAX_VALUE
            val length = if (pending.entity) pending.range + 3.0 else pending.range

            for (height in EYE_HEIGHTS) {
                val eye = Vec3(pending.x, pending.y + height, pending.z)
                if (pending.box.contains(eye)) {
                    inside = true
                    break
                }

                for (look in looks) {
                    if (player == null) continue
                    val direction = dev.delicate.util.rotation.viewVector(look[1], look[0])
                    val hit = pending.box.clip(eye, eye.add(direction.scale(length)))
                    if (hit.isPresent) nearest = minOf(nearest, eye.distanceTo(hit.get()))
                }
            }

            if (inside) continue

            when {
                nearest == Double.MAX_VALUE && pending.entity -> flag("Hitboxes", "attack ray missed the target")
                nearest == Double.MAX_VALUE -> flag(pending.check, "look ray missed the block", pending.experimental)
                pending.entity && nearest > pending.range + THRESHOLD -> flag("Reach", "hit from ${"%.2f".format(nearest)} blocks")
            }
        }

        pendingLooks.clear()
    }

    private fun isAsync(packet: Packet<*>): Boolean = packet is ServerboundChunkBatchReceivedPacket || packet is ServerboundResourcePackPacket

    fun clearFlags() {
        flags.clear()
    }

    override fun onReset(reason: ResetReason) {
        swungSinceAttack = true
        attackAwaitingSwing = false
        sentFlying = false
        postAction = null
        sprintExempt = true
        abortFace = null
        hasRotation = false
        lastDeltaYaw = 0f
        lastSequence = 0
        glideAwaitingJump = false
        glideThisTick = false
        glideLastTick = false
        lastStart = null
        lastCancelled = null
        movedBeforeTickEnd = false
        inputThisTick = false
        swungThisTick = false
        dugThisTick = false
        blockThisTick = false
        entityThisTick = false
        digBlocksUse = false
        attackedEntity = Int.MIN_VALUE
        placeKey = null
        breakKey = null
        pendingLooks.clear()
    }
}
