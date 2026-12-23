package dev.delicate.util.anticheat

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.enderdragon.EnderDragon
import net.minecraft.world.entity.monster.Giant
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** NoCheatPlus's limits (Updated-NoCheatPlus defaults), mirrored for our own packets so modules stay under them. */
object NcpModel : Resettable {
    private val mc
        get() = Minecraft.getInstance()

    /** Packets bunch up on the way to the server, so windows are stretched by this when deciding what to send. */
    private const val JITTER_MS = 100L

    /** `net.attackfrequency`: every attack packet, crystal hits included. */
    private val attacks = RateMeter("AttackFrequency", longArrayOf(500, 1000, 2000, 4000, 8000), intArrayOf(8, 15, 30, 60, 95), JITTER_MS)

    /** `blockplace.fastplace`: six per ten server ticks, fifteen per two seconds. Crystals are not block places. */
    private val places = RateMeter("FastPlace", longArrayOf(500, 2000), intArrayOf(6, 15), JITTER_MS)

    /**
     * `blockinteract.speed` counts every PlayerInteractEvent: right-clicks on blocks and air, dig starts, and swings
     * that hit no block, which Paper turns into left-clicks on air.
     */
    private val blockClicks = RateMeter("BlockInteractSpeed", longArrayOf(2000), intArrayOf(55), JITTER_MS)

    /** `inventory.fastclick`. */
    private val clicks = RateMeter("FastClick", longArrayOf(200, 1000), intArrayOf(4, 15), JITTER_MS)

    /** `net.togglefrequency`: sprint and the other player commands. */
    private val commands = RateMeter("ToggleFrequency", longArrayOf(1000), intArrayOf(25), JITTER_MS)

    /** `moving.morepackets`: a burst of 15 per half second sets back, as does over 22 a second for six seconds. */
    private val moves = RateMeter("MorePackets", longArrayOf(500, 6000), intArrayOf(15, 132), JITTER_MS)

    private val meters = listOf(attacks, places, blockClicks, clicks, commands, moves)

    private const val SURVIVAL_REACH = 4.02
    private const val CREATIVE_REACH = 6.0
    private const val REDUCE_DISTANCE = 0.8
    private const val REDUCE_STEP = 0.14

    /** Kept off NCP's reach so a target moving between our view and the server's still lands. */
    private const val REACH_MARGIN = 0.12

    /** `blockinteract.reach`: eye to the clicked block's centre. */
    private const val BLOCK_REACH = 5.2

    /** `fight.direction` precisions: the strict check for players, the classic one for anything else. */
    private const val LOOP_PRECISION = 0.5
    private const val ANGLE_PRECISION = 80.0
    private const val CLASSIC_PRECISION = 2.6

    /** `blockplace.speed`: a second projectile within this many ms is noted, a third is cancelled. */
    private const val THROW_MS = 35L

    /** `inventory.fastclick` `min-interact-time`: ms from opening a container to its first click. */
    private const val CONTAINER_MS = 155L

    /** NCP's `reachMod`, as far as we can tell: hits past 3.22 blocks shrink the reach it allows, closer hits restore it. */
    var reachMod = 1.0
        private set

    @Volatile
    var selfCheck = false

    val flags = LinkedHashMap<String, CheckFlag>()

    var listener: ((CheckFlag) -> Unit)? = null

    private var lastThrow = 0L
    private var throwNoted = false

    @Volatile
    private var containerOpenedAt = 0L

    // `fight.noswing` and `blockplace.noswing`: one action without a swing passes, the second flags.
    private var attacksWithoutSwing = 0
    private var placesWithoutSwing = 0

    fun init() {
        EventBus.on<PacketReceiveEvent> { event ->
            if (event.packet is ClientboundOpenScreenPacket) containerOpenedAt = System.currentTimeMillis()
        }
    }

    /** Whether [count] more packets of [category] stay under NCP's rate checks. */
    fun allows(
        category: PacketLedger.Category,
        count: Int,
    ): Boolean {
        val now = System.currentTimeMillis()
        return when (category) {
            PacketLedger.Category.ATTACK -> attacks.overfilled(now, count, JITTER_MS) < 0
            PacketLedger.Category.INTERACT -> blockClicks.overfilled(now, count, JITTER_MS) < 0
            PacketLedger.Category.INVENTORY -> clicks.overfilled(now, count, JITTER_MS) < 0
            PacketLedger.Category.ACTION -> true
        }
    }

    /** Whether [count] more block placements stay under `blockplace.fastplace`. */
    fun allowsPlace(count: Int): Boolean {
        val now = System.currentTimeMillis()
        places.windows[0] = shortTermMs()
        return places.overfilled(now, count, JITTER_MS) < 0
    }

    /** Ms a container must have been open before the first click, measured on our side. */
    fun containerClickDelay(): Long = (CONTAINER_MS + JITTER_MS - NetworkModel.rttMs().toLong()).coerceAtLeast(0L)

    /** Reach, sight and, for [look], the held look's direction: what `fight` checks on an attack sent now. */
    fun canAttack(
        player: LocalPlayer,
        target: Entity,
        look: Boolean = true,
    ): Boolean {
        if (reachDistance(player, target) > reachLimit(player, target) - REACH_MARGIN) return false
        val level = mc.level ?: return false
        if (!entityVisible(level, player, target)) return false
        if (!look) return true
        val held = RotationManager.heldLook() ?: return true
        return directionOff(player, target, held.x, held.y) <= 0.0
    }

    /** NCP's reach metric: eye to the target's centre line at eye height, less the half-width toward us. */
    fun reachDistance(
        player: LocalPlayer,
        target: Entity,
    ): Double {
        val eyeY = player.y + player.eyeHeight
        val height = target.bbHeight.toDouble()
        val y =
            when {
                eyeY <= target.y -> target.y
                eyeY >= target.y + height -> target.y + height
                else -> eyeY
            }
        val dx = target.x - player.x
        val dy = y - eyeY
        val dz = target.z - player.z
        val diffY = if (target is Player) dy else 0.0
        return sqrt(dx * dx + dy * dy + dz * dz) - inset(player.x - target.x, diffY, player.z - target.z, target.bbWidth / 2.0)
    }

    /** The reach NCP allows on [target] now. */
    fun reachLimit(
        player: LocalPlayer,
        target: Entity,
    ): Double = baseReach(player, target) * reachMod

    private fun baseReach(
        player: LocalPlayer,
        target: Entity,
    ): Double {
        if (player.isCreative) return CREATIVE_REACH
        return SURVIVAL_REACH +
            when (target) {
                is EnderDragon -> 6.5
                is Giant -> 1.5
                else -> 0.0
            }
    }

    /** `Reach.getinset`: how far the box edge stands from its centre along the line to the eye. */
    private fun inset(
        dx: Double,
        dy: Double,
        dz: Double,
        half: Double,
    ): Double {
        if (dx == 0.0 && dz == 0.0) return 0.0
        val length = sqrt(dx * dx + dy * dy + dz * dz)
        if (length < half * sqrt(2.0)) return 0.0
        // The face NCP measures against: its z side unless the line runs straight along x.
        val (nx, nz) = if (dz != 0.0) 0.0 to (if (dz > 0.0) half else -half) else (if (dx > 0.0) half else -half) to 0.0
        var angle = acos(((dx * nx + dz * nz) / (length * half)).coerceIn(-1.0, 1.0))
        if (angle > Math.PI / 4) angle = Math.PI / 2 - angle
        return if (angle >= 0.0 && angle <= Math.PI / 4) half / cos(angle) else 0.0
    }

    /** `fight.direction` with the look [yaw]/[pitch]: 0 or less passes. */
    fun directionOff(
        player: LocalPlayer,
        target: Entity,
        yaw: Float,
        pitch: Float,
    ): Double {
        val eye = Vec3(player.x, player.y + player.eyeHeight, player.z)
        val box = target.boundingBox
        if (box.contains(eye)) return 0.0

        val dir = dev.delicate.util.rotation.viewVector(pitch, yaw)
        val width = target.bbWidth.toDouble()
        val height = target.bbHeight.toDouble()
        val dX = target.x - eye.x
        val dY = target.y + height / 2.0 - eye.y
        val dZ = target.z - eye.z
        val distance = sqrt(dX * dX + dY * dY + dZ * dZ)
        val strict = target is Player
        val precision = if (strict) LOOP_PRECISION else CLASSIC_PRECISION

        if (strict) {
            val minDist = max(height, width) / 2.0
            if (distance > minDist && distance > 0.0) {
                val cosine = ((dir.x * dX + dir.y * dY + dir.z * dZ) / distance).coerceIn(-1.0, 1.0)
                if (Math.toDegrees(acos(cosine)) > ANGLE_PRECISION) return distance - minDist
            }
        }

        var off = 0.0
        off += max(abs(dX - distance * dir.x) - (width / 2 + precision), 0.0)
        off += max(abs(dY - distance * dir.y) - (height / 2 + precision), 0.0)
        off += max(abs(dZ - distance * dir.z) - (width / 2 + precision), 0.0)
        if (off > 1) off = sqrt(off)
        return off - if (strict) 0.11 else 0.1
    }

    /** `blockinteract.visible`: a clear line from the eye to the block or one of the faces turned to it. */
    fun blockVisible(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
        /** A cell the client has already filled ahead of the server, which therefore cannot block the view. */
        placed: BlockPos? = null,
    ): Boolean {
        val eye = player.eyePosition
        if (BlockPos.containing(eye) == pos) return true
        if (clear(level, player, eye, Vec3.atCenterOf(pos), pos, placed)) return true
        for (face in Direction.entries) {
            if (!faces(eye, pos, face)) continue
            val point = Vec3.atCenterOf(pos).add(face.stepX * 0.5, face.stepY * 0.5, face.stepZ * 0.5)
            if (clear(level, player, eye, point, pos, placed)) return true
        }
        return false
    }

    /** `fight.visible`: a clear line from the eye to the target's feet, middle or top. */
    fun entityVisible(
        level: Level,
        player: LocalPlayer,
        target: Entity,
    ): Boolean {
        val eye = player.eyePosition
        val box = target.boundingBox
        if (box.contains(eye)) return true
        val x = target.x
        val z = target.z
        for (y in doubleArrayOf(box.minY + 0.1, (box.minY + box.maxY) / 2, box.maxY - 0.1)) {
            if (clear(level, player, eye, Vec3(x, y, z), null)) return true
        }
        return false
    }

    private fun faces(
        eye: Vec3,
        pos: BlockPos,
        face: Direction,
    ): Boolean = when (face) {
        Direction.UP -> eye.y > pos.y + 1.0
        Direction.DOWN -> eye.y < pos.y
        Direction.NORTH -> eye.z < pos.z
        Direction.SOUTH -> eye.z > pos.z + 1.0
        Direction.WEST -> eye.x < pos.x
        Direction.EAST -> eye.x > pos.x + 1.0
    }

    private fun clear(
        level: Level,
        player: LocalPlayer,
        from: Vec3,
        to: Vec3,
        target: BlockPos?,
        placed: BlockPos? = null,
    ): Boolean {
        val hit = level.clip(ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
        return hit.type == HitResult.Type.MISS || (target != null && hit.blockPos == target) || (placed != null && hit.blockPos == placed)
    }

    private fun shortTermMs(): Long = (10 * NetworkModel.tickMs()).toLong()

    /** A packet is leaving: count it, and flag what NCP would cancel when the self-check is on. */
    fun onPacket(
        packet: Packet<*>,
        kind: PacketLedger.Kind,
    ) {
        val player = mc.player ?: return
        val now = System.currentTimeMillis()

        when (kind) {
            PacketLedger.Kind.ATTACK -> onAttack(player, AttackPackets.entityId(packet as ServerboundInteractPacket), now)
            PacketLedger.Kind.USE_ON -> onUseOn(player, packet as ServerboundUseItemOnPacket, now)
            PacketLedger.Kind.USE -> onUse(player, (packet as ServerboundUseItemPacket).hand, now)
            PacketLedger.Kind.DIG -> onDig(packet as ServerboundPlayerActionPacket, now)
            PacketLedger.Kind.CLICK -> onClick(now)
            PacketLedger.Kind.COMMAND -> meter(commands, now)
            PacketLedger.Kind.MOVE -> onMove(packet as ServerboundMovePlayerPacket, now)
            PacketLedger.Kind.SWING -> onSwing(player, now)
            else -> Unit
        }
    }

    private fun meter(
        meter: RateMeter,
        now: Long,
    ) {
        meter.record(now)
        val full = meter.overfilled(now, 0, 0L)
        if (full >= 0) flag(meter.check, meter.describe(full, now))
    }

    private fun onAttack(
        player: LocalPlayer,
        id: Int,
        now: Long,
    ) {
        meter(attacks, now)

        if (++attacksWithoutSwing > 1) {
            flag("NoSwing", "attacked twice without a swing")
            attacksWithoutSwing = 0
        }

        val level = mc.level ?: return
        val target = level.getEntity(id) ?: return
        val distance = reachDistance(player, target)
        val base = baseReach(player, target)
        if (distance > base) {
            flag("Reach", "%.2f past %.2f".format(distance, base))
        } else if (distance > base * reachMod) {
            flag("Reach", "%.2f past the reduced %.2f".format(distance, base * reachMod))
        }
        val step = REDUCE_STEP / SURVIVAL_REACH
        reachMod =
            if (distance > base - REDUCE_DISTANCE) {
                max((base - REDUCE_DISTANCE) / base, reachMod - step)
            } else {
                min(1.0, reachMod + step)
            }

        if (!entityVisible(level, player, target)) flag("Visible", "hit ${target.type.description.string} through a wall")
        if (directionOff(player, target, PacketLedger.lastYaw, PacketLedger.lastPitch) > 0.0) {
            flag("Direction", "hit ${target.type.description.string} outside the look")
        }
    }

    private fun onUseOn(
        player: LocalPlayer,
        packet: ServerboundUseItemOnPacket,
        now: Long,
    ) {
        meter(blockClicks, now)

        val level = mc.level ?: return
        val pos = packet.hitResult.blockPos
        val stack = heldStack(player, packet.hand)
        if (stack.item is BlockItem) {
            places.windows[0] = shortTermMs()
            meter(places, now)
            if (++placesWithoutSwing > 1) {
                flag("NoSwing", "placed twice without a swing")
                placesWithoutSwing = 0
            }
            val state = level.getBlockState(pos)
            if (state.isAir || (!state.fluidState.isEmpty && state.getCollisionShape(level, pos).isEmpty)) {
                flag("Against", "placed against ${if (state.isAir) "air" else "a liquid"}")
            }
            scaffoldAngle(player, pos, packet.hitResult.direction)
        }

        if (!blockVisible(level, player, pos, pos.relative(packet.hitResult.direction))) flag("Visible", "clicked a block through a wall")
        val eye = Vec3(player.x, player.y + player.eyeHeight, player.z)
        if (eye.distanceTo(Vec3.atCenterOf(pos)) > BLOCK_REACH) flag("Reach", "clicked a block past $BLOCK_REACH")
    }

    private fun onDig(
        packet: ServerboundPlayerActionPacket,
        now: Long,
    ) {
        if (packet.action == ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK) meter(blockClicks, now)
    }

    /** `blockplace.scaffold` Angle, for a side click 1-2 below the feet within 2 blocks: the look must point into the clicked face. */
    private fun scaffoldAngle(
        player: LocalPlayer,
        support: BlockPos,
        face: Direction,
    ) {
        if (face.axis == Direction.Axis.Y) return
        val placed = support.relative(face)
        val below = PacketLedger.lastY - placed.y
        if (below < 1.0 || below >= 2.0) return
        val dx = PacketLedger.lastX - placed.x
        val dz = PacketLedger.lastZ - placed.z
        if (dx * dx + below * below + dz * dz >= 4.0) return
        val look = dev.delicate.util.rotation.viewVector(PacketLedger.lastPitch, PacketLedger.lastYaw)
        if (look.x * face.stepX + look.z * face.stepZ > 0.0) {
            flag("Scaffold", "Angle: look %.0f/%.0f clicking the %s face".format(PacketLedger.lastYaw, PacketLedger.lastPitch, face.name.lowercase()))
        }
    }

    private fun onUse(
        player: LocalPlayer,
        hand: InteractionHand,
        now: Long,
    ) {
        meter(blockClicks, now)
        if (!isThrowable(heldStack(player, hand))) return
        val close = lastThrow != 0L && now - lastThrow < THROW_MS
        if (close && throwNoted) flag("Speed", "third projectile inside $THROW_MS ms")
        throwNoted = close
        lastThrow = now
    }

    private fun onClick(now: Long) {
        meter(clicks, now)
        val menu = mc.player?.containerMenu ?: return
        val sinceOpen = now - containerOpenedAt + NetworkModel.rttMs().toLong()
        if (menu.containerId != 0 && sinceOpen < CONTAINER_MS) {
            flag("FastClick", "clicked $sinceOpen ms after the container opened")
        }
    }

    private fun onMove(
        packet: ServerboundMovePlayerPacket,
        now: Long,
    ) {
        meter(moves, now)
        if (packet.hasRotation() && abs(packet.getXRot(0f)) > 90f) flag("WrongTurn", "pitch ${packet.getXRot(0f)}")
    }

    private fun onSwing(
        player: LocalPlayer,
        now: Long,
    ) {
        attacksWithoutSwing = 0
        placesWithoutSwing = 0
        if (!swingMeetsBlock(player)) meter(blockClicks, now)
    }

    /** Whether the server's look ray from the eye meets a block within reach, which keeps a swing from being a click. */
    private fun swingMeetsBlock(player: LocalPlayer): Boolean {
        val level = mc.level ?: return true
        val eye = Vec3(PacketLedger.lastX, PacketLedger.lastY + player.eyeHeight, PacketLedger.lastZ)
        val end = eye.add(dev.delicate.util.rotation.viewVector(PacketLedger.lastPitch, PacketLedger.lastYaw).scale(player.blockInteractionRange()))
        return level.clip(ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player)).type == HitResult.Type.BLOCK
    }

    private fun heldStack(
        player: LocalPlayer,
        hand: InteractionHand,
    ): ItemStack {
        if (hand == InteractionHand.OFF_HAND) return player.offhandItem
        val slot = PacketLedger.lastSlot
        return if (slot in 0..8) player.inventory.getItem(slot) else player.mainHandItem
    }

    private fun isThrowable(stack: ItemStack): Boolean = stack.`is`(Items.ENDER_PEARL) ||
        stack.`is`(Items.SNOWBALL) ||
        stack.`is`(Items.EGG) ||
        stack.`is`(Items.BLUE_EGG) ||
        stack.`is`(Items.BROWN_EGG) ||
        stack.`is`(Items.ENDER_EYE) ||
        stack.`is`(Items.EXPERIENCE_BOTTLE) ||
        stack.`is`(Items.SPLASH_POTION)

    private fun flag(
        check: String,
        detail: String,
    ) {
        if (!selfCheck) return
        val entry = flags.getOrPut(check) { CheckFlag(check, false) }
        entry.hit(detail)
        listener?.invoke(entry)
    }

    fun clearFlags() = flags.clear()

    override fun onReset(reason: ResetReason) {
        meters.forEach { it.clear() }
        reachMod = 1.0
        lastThrow = 0L
        throwNoted = false
        containerOpenedAt = 0L
        attacksWithoutSwing = 0
        placesWithoutSwing = 0
    }
}
