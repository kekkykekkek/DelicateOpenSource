package dev.delicate.util.anticheat

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.PacketReceiveEvent
import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ServerboundPongPacket
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPickItemFromBlockPacket
import net.minecraft.network.protocol.game.ServerboundPickItemFromEntityPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.entity.player.Input
import kotlin.math.abs

/** What the server has actually been sent. */
object PacketLedger : Resettable {
    enum class Category { INTERACT, ATTACK, ACTION, INVENTORY }

    enum class Kind {
        MOVE,
        TICK_END,
        PONG,
        TELEPORT_ACCEPT,
        ATTACK,
        INTERACT,
        USE_ON,
        USE,
        DIG,
        PLAYER_ACTION,
        SWING,
        SLOT,
        CLICK,
        CLOSE,
        COMMAND,
        INPUT,
        PICK,
        OTHER,
    }

    /** Actions since the last tick packet, the way Grim's `PacketOrderProcessor` sees them. */
    class TickActions {
        var attacked = false
        var interacted = false
        var placed = false
        var used = false
        var released = false
        var dug = false
        var sprintChanged = false

        /**
         * A player command Grim's `PacketOrderE` also holds the slot after: a glide start, leaving a bed, a riding jump
         * or the mount's inventory.
         */
        var slotCommand = false
        var swapped = false
        var picked = false
        var clicked = false
        var slotChanged = false

        /** The entity this tick's attack packet hit, or [NO_ENTITY]. */
        var attackedId = NO_ENTITY

        val rightClicked: Boolean get() = placed || used || interacted

        /** Grim `PacketOrderE` flags a slot change after any of these in the same tick. */
        val holdsSlot: Boolean get() = attacked || rightClicked || released || sprintChanged || slotCommand

        fun clear() {
            attacked = false
            interacted = false
            placed = false
            used = false
            released = false
            dug = false
            sprintChanged = false
            slotCommand = false
            swapped = false
            picked = false
            clicked = false
            slotChanged = false
            attackedId = NO_ENTITY
        }
    }

    private val mc
        get() = Minecraft.getInstance()

    val tick = TickActions()

    /** Last values the server holds. Written on the network thread when the server sets a slot, and read on the client's. */
    @Volatile
    var lastSlot = -1
        private set

    /** A slot the server sets counts as sent: Grim tracks those too, even when No Server Slot drops the packet. */
    fun init() {
        EventBus.on<PacketReceiveEvent>(priority = Int.MAX_VALUE) { event ->
            val packet = event.packet
            if (packet is ClientboundSetHeldSlotPacket) {
                if (packet.slot != lastSlot) slotChangedAt = System.nanoTime()
                lastSlot = packet.slot
            }
        }
    }

    /** The slot the server was holding when the last tick packet went out, or -1 before any slot packet. */
    var tickSlot = -1
        private set

    /**
     * When the slot last changed or the ledger was reset. Real time, not ticks: the server takes a new slot only at the
     * start of its next tick.
     */
    @Volatile
    private var slotChangedAt = System.nanoTime()

    /** Milliseconds since the slot changed last, or since a world change or respawn when none has been sent since. */
    fun slotHeldMs(): Long = (System.nanoTime() - slotChangedAt) / NANOS_PER_MS
    var serverSprinting = false
        private set
    var lastInput: Input = Input.EMPTY
        private set
    var lastX = 0.0
        private set
    var lastY = 0.0
        private set
    var lastZ = 0.0
        private set
    var lastYaw = 0f
        private set
    var lastPitch = 0f
        private set

    /** Rotation before the last movement packet. */
    var previousYaw = 0f
        private set
    var previousPitch = 0f
        private set

    /** Movement packets, including rotation-only ones, since the world was joined. */
    var movementPackets = 0L
        private set

    /** Set when a teleport is accepted; the next full movement packet answers it. */
    var awaitingTeleport = false
        private set

    private var movedSinceTickEnd = false

    /** Movement packets since the last tick end, teleport answers excluded. Vanilla sends at most one. */
    var movesThisTick = 0
        private set

    fun isTeleportAnswer(packet: ServerboundMovePlayerPacket): Boolean = awaitingTeleport && packet.hasPosition() && packet.hasRotation()

    // Under experimental checks one kind of action goes out per tick. Actions sent while packets are handled share the
    // tick that follows, so a hit on a crystal as it spawns counts against that tick's click.

    /** Whether a block click may still go out this tick: one a tick (Grim `MultiPlace`), none after an entity hit or use (`PacketOrderJ`, `MultiActionsF`). */
    fun mayPlace(): Boolean = !AntiCheatConfig.singleActionPerTick || !(tick.placed || tick.attacked || tick.interacted)

    /**
     * Whether a hit on [entityId] may still go out this tick: none after a click, use or dig (Grim `MultiActionsF`,
     * `PacketOrderI`), and none on a second entity (`MultiInteractA`). Without an id, any earlier hit rules it out.
     */
    fun mayHit(entityId: Int = NO_ENTITY): Boolean {
        if (!AntiCheatConfig.singleActionPerTick) return true
        if (tick.rightClicked || tick.dug) return false
        return tick.attackedId == NO_ENTITY || tick.attackedId == entityId
    }

    /** Whether a slot change may still go out this tick (Grim `PacketOrderE`). */
    fun maySwapSlot(): Boolean = !AntiCheatConfig.experimental || !tick.holdsSlot

    /** The yaw turn of the last look packet, and whether one went out since the last placement: Grim `DuplicateRotPlace` state. */
    private var lastTurn = 0f
    private var turnedSincePlace = false

    /** The turn Grim holds the next placement's against: the last look packet's before the last placement that followed one. */
    private var placedTurn = Float.NaN

    /** Whether a click now repeats the turn before the last placement, which Grim's experimental `DuplicateRotPlace` flags. */
    fun placementRepeatsTurn(): Boolean = turnedSincePlace && repeatsPlacedTurn(lastTurn, DUPLICATE_TURN_MARGIN)

    /** Whether a look packet turning [turn] degrees, if the last one before a placement, comes within [margin] of the last placement's turn. */
    fun repeatsPlacedTurn(
        turn: Float,
        margin: Float,
    ): Boolean = turn > DUPLICATE_TURN_MIN && abs(turn - placedTurn) < margin

    /** A pong went out since the last tick packet, so Grim's Post check ignores actions until the next one. */
    var pongSinceTick = false
        private set
    private var lastPongMs = 0L
    private val afterPong = ArrayList<Runnable>()

    /** Whether an action sent between ticks passes Post: one followed by a pong flags, one after a pong does not. */
    val betweenTicksClear: Boolean
        get() = pongSinceTick || pingSilent

    /** Whether the server has sent no transaction for a while, as one without Grim never does. */
    val pingSilent: Boolean
        get() = System.currentTimeMillis() - lastPongMs > PING_SILENCE_MS

    /** Pongs sent so far. Grim takes a block change into its world when the client answers the transaction sent with it. */
    var pongs = 0L
        private set

    /** Runs [action] once a pong has gone out, still before the next tick packet; a tick packet first drops it. */
    fun afterPong(action: Runnable) {
        afterPong += action
    }

    private val windows = Category.entries.associateWith { ArrayDeque<Long>() }

    /** A packet is leaving. Netty-thread sends (keep-alive replies) are async to Grim and skipped. */
    fun onSent(packet: Packet<*>) {
        if (!mc.isSameThread) return
        record(packet)
    }

    fun kindOf(packet: Packet<*>): Kind = when (packet) {
        is ServerboundMovePlayerPacket -> Kind.MOVE

        is ServerboundClientTickEndPacket -> Kind.TICK_END

        is ServerboundPongPacket -> Kind.PONG

        is ServerboundAcceptTeleportationPacket -> Kind.TELEPORT_ACCEPT

        is ServerboundAttackPacket -> Kind.ATTACK

        is ServerboundInteractPacket -> Kind.INTERACT

        is ServerboundUseItemOnPacket -> Kind.USE_ON

        is ServerboundUseItemPacket -> Kind.USE

        is ServerboundPlayerActionPacket -> if (isDig(packet.action)) Kind.DIG else Kind.PLAYER_ACTION

        // 26.3's punch is the old swing packet: sent after every attack or dig tick.
        is ServerboundPunchPacket -> Kind.SWING

        is ServerboundSetCarriedItemPacket -> Kind.SLOT

        is ServerboundContainerClickPacket -> Kind.CLICK

        is ServerboundContainerClosePacket -> Kind.CLOSE

        is ServerboundPlayerCommandPacket -> Kind.COMMAND

        is ServerboundPlayerInputPacket -> Kind.INPUT

        is ServerboundPickItemFromBlockPacket, is ServerboundPickItemFromEntityPacket -> Kind.PICK

        else -> Kind.OTHER
    }

    fun isDig(action: ServerboundPlayerActionPacket.Action): Boolean = action == ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK ||
        action == ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK ||
        action == ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK

    private fun record(packet: Packet<*>) {
        val kind = kindOf(packet)

        // Checks read the state from before this packet.
        GrimSelfCheck.onPacket(packet, kind)
        if (AntiCheatConfig.ncp) NcpModel.onPacket(packet, kind)
        FastBreakModel.onPacket(packet)

        when (kind) {
            Kind.MOVE -> onMove(packet as ServerboundMovePlayerPacket)

            Kind.TICK_END -> {
                // Without a movement packet, the tick end is the tick packet.
                if (!movedSinceTickEnd) tickBoundary()
                movedSinceTickEnd = false
                movesThisTick = 0
                GrimSelfCheck.onTickEnd()
            }

            Kind.TELEPORT_ACCEPT -> awaitingTeleport = true

            Kind.PONG -> {
                pongSinceTick = true
                lastPongMs = System.currentTimeMillis()
                pongs++
                if (afterPong.isNotEmpty()) {
                    val actions = afterPong.toList()
                    afterPong.clear()
                    // Queued, so they leave after this pong rather than ahead of it.
                    mc.schedule { if (pongSinceTick) actions.forEach(Runnable::run) }
                }
            }

            Kind.ATTACK -> {
                tick.attacked = true
                tick.attackedId = (packet as ServerboundAttackPacket).entityId()
                stamp(Category.ATTACK)
            }

            Kind.INTERACT -> {
                tick.interacted = true
                stamp(Category.INTERACT)
            }

            Kind.USE_ON -> {
                tick.placed = true
                stamp(Category.INTERACT)
                // Grim takes every block click as a placement here, crystals included, and only one that followed a look packet.
                if (turnedSincePlace) {
                    placedTurn = lastTurn
                    turnedSincePlace = false
                }
            }

            Kind.USE -> {
                tick.used = true
                stamp(Category.INTERACT)
            }

            Kind.DIG -> {
                tick.dug = true
                stamp(Category.ACTION)
            }

            Kind.PLAYER_ACTION -> {
                when ((packet as ServerboundPlayerActionPacket).action) {
                    ServerboundPlayerActionPacket.Action.RELEASE_USE_ITEM -> tick.released = true
                    ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND -> tick.swapped = true
                    ServerboundPlayerActionPacket.Action.STAB -> tick.attacked = true
                    else -> Unit
                }
                stamp(Category.ACTION)
            }

            Kind.SLOT -> {
                val slot = (packet as ServerboundSetCarriedItemPacket).slot
                if (slot != lastSlot) slotChangedAt = System.nanoTime()
                lastSlot = slot
                tick.slotChanged = true
            }

            Kind.CLICK, Kind.CLOSE -> {
                tick.clicked = true
                stamp(Category.INVENTORY)
            }

            Kind.COMMAND -> {
                when ((packet as ServerboundPlayerCommandPacket).action) {
                    ServerboundPlayerCommandPacket.Action.START_SPRINTING -> {
                        serverSprinting = true
                        tick.sprintChanged = true
                    }

                    ServerboundPlayerCommandPacket.Action.STOP_SPRINTING -> {
                        serverSprinting = false
                        tick.sprintChanged = true
                    }

                    ServerboundPlayerCommandPacket.Action.START_FALL_FLYING,
                    ServerboundPlayerCommandPacket.Action.STOP_SLEEPING,
                    ServerboundPlayerCommandPacket.Action.START_RIDING_JUMP,
                    ServerboundPlayerCommandPacket.Action.STOP_RIDING_JUMP,
                    ServerboundPlayerCommandPacket.Action.OPEN_INVENTORY,
                    -> tick.slotCommand = true
                }
            }

            Kind.INPUT -> lastInput = (packet as ServerboundPlayerInputPacket).input()

            Kind.PICK -> tick.picked = true

            else -> Unit
        }
    }

    private fun onMove(packet: ServerboundMovePlayerPacket) {
        movementPackets++

        // A teleport answer is not a tick to Grim (`didSendMovementBeforeTickEnd` stays false).
        val teleport = isTeleportAnswer(packet)
        if (teleport) {
            awaitingTeleport = false
        } else {
            movesThisTick++
            movedSinceTickEnd = true
        }

        if (packet.hasPosition()) {
            lastX = packet.getX(lastX)
            lastY = packet.getY(lastY)
            lastZ = packet.getZ(lastZ)
        }

        // Grim's `lastYaw`/`lastPitch` shift on every movement packet.
        previousYaw = lastYaw
        previousPitch = lastPitch
        if (packet.hasRotation()) {
            lastYaw = packet.getYRot(lastYaw)
            lastPitch = packet.getXRot(lastPitch)
            // Unwrapped, in floats, as Grim's RotationUpdate takes it.
            lastTurn = abs(lastYaw - previousYaw)
            turnedSincePlace = true
        }

        if (!teleport) tickBoundary()
    }

    private fun tickBoundary() {
        // Before the self-check, which reads whether this packet overdrew the balance.
        TimerBalance.onTickPacket()
        GrimSelfCheck.onTickPacket()
        tickSlot = lastSlot
        tick.clear()
        pongSinceTick = false
        afterPong.clear()
    }

    private fun stamp(category: Category) {
        windows.getValue(category).addLast(System.nanoTime())
    }

    private fun limitOf(category: Category): Int = when (category) {
        Category.INTERACT -> AntiCheatConfig.interactLimit
        Category.ATTACK -> AntiCheatConfig.attackLimit
        Category.ACTION -> AntiCheatConfig.actionLimit
        Category.INVENTORY -> AntiCheatConfig.inventoryLimit
    }

    /** Packets of [category] sent inside the limiter window. */
    fun used(category: Category): Int {
        val window = windows.getValue(category)
        val oldest = System.nanoTime() - AntiCheatConfig.limitWindowMs * 1_000_000L
        while (window.isNotEmpty() && window.first() < oldest) window.removeFirst()
        return window.size
    }

    /** Whether [count] more packets of [category] fit under NoCheatPlus's rates and the limiter window. */
    fun canSend(
        category: Category,
        count: Int = 1,
    ): Boolean {
        if (AntiCheatConfig.ncp && !NcpModel.allows(category, count)) return false
        if (!AntiCheatConfig.limiter) return true

        val limit = limitOf(category)
        if (limit <= 0) return true

        return used(category) + count <= limit
    }

    /** [canSend] for block placements, which NoCheatPlus also holds to FastPlace. */
    fun canPlace(count: Int = 1): Boolean = canSend(Category.INTERACT, count) && (!AntiCheatConfig.ncp || NcpModel.allowsPlace(count))

    override fun onReset(reason: ResetReason) {
        tick.clear()
        lastSlot = -1
        tickSlot = -1
        slotChangedAt = System.nanoTime()
        serverSprinting = false
        lastInput = Input.EMPTY
        awaitingTeleport = false
        movedSinceTickEnd = false
        movesThisTick = 0
        movementPackets = 0L
        windows.values.forEach { it.clear() }
        pongSinceTick = false
        lastPongMs = 0L
        afterPong.clear()
        lastTurn = 0f
        turnedSincePlace = false
        placedTurn = Float.NaN
    }

    /** No ping for this long means no transaction anticheat is watching the order. */
    private const val PING_SILENCE_MS = 2000L

    private const val NANOS_PER_MS = 1_000_000L

    /** Grim `DuplicateRotPlace`: turns of this many degrees or fewer are never compared, and closer than the margin they match. */
    private const val DUPLICATE_TURN_MIN = 2f
    const val DUPLICATE_TURN_MARGIN = 1.0E-4f

    /** No entity: entity ids start at 1. */
    const val NO_ENTITY = Int.MIN_VALUE
}
