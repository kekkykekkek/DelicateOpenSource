package dev.delicate.module.modules.player

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.mixin.accessor.PlayerMoveC2SPacketAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ActionScheduler
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.ElytraHelper
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.tags.BlockTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.attribute.EnvironmentAttributes
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.material.Fluids
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/** Fall damage prevention. */
class NoFall :
    Module(
        name = "NoFall",
        description = "Prevents fall damage: a bucket catch, a placed cobweb or slime, an elytra flare, or an on-ground spoof",
        category = Category.PLAYER,
        key = Keys.UNKNOWN,
    ) {
    private val mode =
        enum(
            "Mode",
            listOf(MODE_BUCKET, MODE_PLACE, MODE_ELYTRA, MODE_PACKET),
            0,
            "Bucket catches the fall in water from your hotbar. Place puts a cobweb, twisting vines, powder snow " +
                "or a slime block where you land, which also works in the Nether. Elytra opens a glider before you land: " +
                "the server cuts the fall to one block for every tick you glide. All three are real and pass Grim. " +
                "Packet spoofs being on the ground, which any movement-simulating anticheat sets back",
        )

    private val minFall = float("Min Fall", "Blocks fallen before it acts", 3f, 0f, 10f).alias("MinFall")

    private val pickUp =
        bool("Pick Up", "Scoop the water back up once you have landed in it", true)
            .visibleWhen { mode.current == MODE_BUCKET }

    private val powderSnow =
        bool("Powder Snow", "Use a powder snow bucket when there is no water bucket or water would evaporate", true)
            .visibleWhen { mode.current == MODE_BUCKET }

    private val flare =
        bool("Flare", "Pitch the glider's nose up to bleed off speed before you land", true).visibleWhen { mode.current == MODE_ELYTRA }
    private val flarePitch =
        float("Flare Pitch", "Pitch held while the glider is open. Slightly nose up sheds a fall fastest", -10f, -45f, 0f)
            .visibleWhen { mode.current == MODE_ELYTRA && flare.value }
    private val spin =
        bool("Spin", "Circle while gliding so you come down close to where you fell, not far down range", true)
            .visibleWhen { mode.current == MODE_ELYTRA && flare.value }
    private val chestplate =
        bool("Chestplate", "Wearing a chestplate, swap a hotbar elytra on for the fall and the chestplate back after landing", true)
            .visibleWhen { mode.current == MODE_ELYTRA }

    private val takeoff = ElytraHelper.Takeoff()

    /** The hotbar slot our chestplate went to when the elytra was put on, or -1. */
    private var swappedSlot = -1

    /** The glide's held look, and whether it has already slowed under the server's cap. */
    private var glideYaw = Float.NaN
    private var glidePitch = 0f
    private var slowed = false

    /** Our placed water or powder snow, until collected or abandoned. */
    private var placedAt: BlockPos? = null
    private var placedTick = 0

    override fun onEnable() {
        placedAt = null

        takeoff.cancel()
        swappedSlot = -1

        onEvent<PacketSendEvent> { event ->
            if (mode.current == MODE_PACKET) spoofGround(event)
        }

        onEvent<MovementInputEvent> { event ->
            if (mode.current != MODE_ELYTRA) return@onEvent
            val player = mc.player ?: return@onEvent
            takeoff.onInput(event, player)
        }

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            if (mode.current == MODE_ELYTRA) return@onEvent elytraCatch(player)
            if (mode.current == MODE_PLACE) return@onEvent placeCatch(player, PLACE_ITEMS)
            if (mode.current != MODE_BUCKET) return@onEvent

            if (pickUp.value && collect(player)) return@onEvent
            if (snowInstead(player)) placeCatch(player, SNOW_ITEMS) else catchFall(player)
        }
    }

    override fun onDisable() {
        placedAt = null
        takeoff.cancel()
        swappedSlot = -1
        RotationManager.withdraw(this)
        ActionScheduler.cancel(this)
    }

    /** Bucket mode with no usable water: water would evaporate here, or there is none. */
    private fun snowInstead(player: LocalPlayer): Boolean {
        if (!powderSnow.value) return false
        val evaporates = mc.level?.environmentAttributes()?.getDimensionValue(EnvironmentAttributes.WATER_EVAPORATES) == true
        return evaporates || handWith(player, Items.WATER_BUCKET) == null
    }

    /**
     * Opens a glider early enough to slow the fall under half a block a tick. From then on the server holds the fall
     * distance at one block (`checkFallDistanceAccumulation`), so landing does no damage.
     */
    private fun elytraCatch(player: LocalPlayer) {
        if (player.isFallFlying) {
            if (flare.value) steerGlide(player)
            return
        }
        glideYaw = Float.NaN
        RotationManager.withdraw(this)
        if (player.onGround() || player.isInWater || player.isInLava) {
            takeoff.cancel()
            swapBack(player)
            return
        }
        val groundTop = if (falling(player)) groundBelow(player) else null
        if (groundTop == null) {
            takeoff.cancel()
            return
        }
        if (player.y - groundTop > abs(player.deltaMovement.y) * DEPLOY_PER_SPEED + DEPLOY_MARGIN) return
        if (ElytraHelper.isWearing(player)) {
            takeoff.request()
            return
        }
        // Use packets must carry the rotation the tick's movement packet does (Grim BadPacketsJ).
        if (!chestplate.value || swappedSlot >= 0 || RotationManager.spoofing) return
        val slot = (0..8).firstOrNull { isGlider(player.inventory.getItem(it)) } ?: return
        // Using an equippable swaps it with what is worn; the takeoff follows next tick.
        InventoryManager.swap(slot) { mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND) }
        swappedSlot = slot
    }

    /**
     * Pitches up until the fall is under half a block a tick, then holds it just under that. Spin turns the look each
     * tick so the glide circles in place.
     */
    private fun steerGlide(player: LocalPlayer) {
        if (glideYaw.isNaN()) {
            glideYaw = RotationManager.cameraYaw(player)
            glidePitch = flarePitch.value
            slowed = false
        }
        val vy = player.deltaMovement.y
        if (!slowed && vy > SLOW_ENOUGH) slowed = true
        if (slowed) {
            if (vy > DESCENT_FAST) glidePitch = (glidePitch + PITCH_STEP).coerceAtMost(MAX_DIVE)
            if (vy < DESCENT_SLOW) glidePitch = (glidePitch - PITCH_STEP).coerceAtLeast(flarePitch.value)
        }
        if (spin.value) glideYaw += SPIN_DEGREES
        val silent = RotationManager.moveFix != RotationManager.MoveFix.OFF
        RotationManager.submit(this, glideYaw, glidePitch, ROTATION_PRIORITY, RotationManager.INSTANT_SPEED, silent)
    }

    /** Puts the chestplate back where the elytra came from once we are down. */
    private fun swapBack(player: LocalPlayer) {
        val slot = swappedSlot
        if (slot < 0 || RotationManager.spoofing) return
        swappedSlot = -1
        if (!isGlider(player.getItemBySlot(EquipmentSlot.CHEST))) return
        val stack = player.inventory.getItem(slot)
        if (stack.get(DataComponents.EQUIPPABLE)?.slot() != EquipmentSlot.CHEST) return
        InventoryManager.swap(slot) { mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND) }
    }

    private fun isGlider(stack: ItemStack): Boolean = !stack.isEmpty &&
        stack.has(DataComponents.GLIDER) &&
        !stack.nextDamageWillBreak() &&
        stack.get(DataComponents.EQUIPPABLE)?.slot() == EquipmentSlot.CHEST

    /** Places the first of [items] above the landing spot on the first tick the ground is in reach, looking down early. */
    private fun placeCatch(
        player: LocalPlayer,
        items: Array<Item>,
    ) {
        val level = mc.level ?: return
        val groundTop = if (falling(player)) groundBelow(player) else null
        val item = items.firstOrNull { InventoryManager.findHotbarSlot(it) != -1 }
        val cell = groundTop?.let { BlockPos.containing(player.x, it + CELL_EPSILON, player.z) }
        if (groundTop == null || item == null || cell == null || breaksFall(level, cell)) {
            RotationManager.withdraw(this)
            ActionScheduler.cancel(this)
            return
        }

        val eyeDistance = player.eyeY - groundTop
        if (eyeDistance > player.blockInteractionRange() + abs(player.deltaMovement.y) * PREPARE_TICKS + PREPARE_MARGIN) {
            RotationManager.withdraw(this)
            return
        }
        RotationManager.submit(this, player.yRot, 90f, ROTATION_PRIORITY, RotationManager.INSTANT_SPEED)
        if (ActionScheduler.hasPending(this)) return

        val target = BlockPlacer.resolve(level, player, cell, passable = item != Items.SLIME_BLOCK) ?: return
        BlockPlacer.submit(
            owner = this,
            target = target,
            hand = InteractionHand.MAIN_HAND,
            mode = PlaceMode.STRICT,
            priority = ROTATION_PRIORITY,
            silentSlot = InventoryManager.findHotbarSlot(item),
            onPlaced = {
                if (item == Items.POWDER_SNOW_BUCKET) {
                    placedAt = cell
                    placedTick = player.tickCount
                }
            },
        )
    }

    /** A block at [cell] that already resets or cancels the fall. */
    private fun breaksFall(
        level: Level,
        cell: BlockPos,
    ): Boolean {
        val state = level.getBlockState(cell)
        if (state.`is`(BlockTags.FALL_DAMAGE_RESETTING) || !state.fluidState.isEmpty || state.`is`(Blocks.POWDER_SNOW)) return true
        return state.`is`(Blocks.SLIME_BLOCK) || level.getBlockState(cell.below()).`is`(Blocks.SLIME_BLOCK)
    }

    /** Aims down and places water once the ground is in reach. */
    private fun catchFall(player: LocalPlayer) {
        val level = mc.level ?: return

        if (!falling(player)) {
            RotationManager.withdraw(this)
            return
        }

        val evaporates = level.environmentAttributes().getDimensionValue(EnvironmentAttributes.WATER_EVAPORATES)
        val hand = if (evaporates) null else handWith(player, Items.WATER_BUCKET)
        if (hand == null) {
            RotationManager.withdraw(this)
            return
        }

        val groundTop = groundBelow(player)
        if (groundTop == null) {
            RotationManager.withdraw(this)
            return
        }

        // Start aiming a few ticks early so the look is settled when the ground is in reach.
        val eyeDistance = player.eyeY - groundTop
        val fallPerTick = abs(player.deltaMovement.y)
        if (eyeDistance > player.blockInteractionRange() + fallPerTick * PREPARE_TICKS + PREPARE_MARGIN) {
            RotationManager.withdraw(this)
            return
        }

        // In pre-tick, player.yRot is the server yaw; only pitch changes.
        RotationManager.submit(this, player.yRot, 90f, ROTATION_PRIORITY, RotationManager.INSTANT_SPEED)

        if (!RotationManager.isSettled(this)) return
        if (eyeDistance > player.blockInteractionRange() - REACH_MARGIN) return

        use(player, hand)
        placedAt = BlockPos.containing(player.x, groundTop + 0.5, player.z)
        placedTick = player.tickCount
    }

    /** Picks the water back up after landing. */
    private fun collect(player: LocalPlayer): Boolean {
        val pos = placedAt ?: return false
        val level = mc.level ?: return false

        val ours = level.getFluidState(pos).isSourceOfType(Fluids.WATER) || level.getBlockState(pos).`is`(Blocks.POWDER_SNOW)
        if (player.tickCount - placedTick > COLLECT_TIMEOUT_TICKS || !ours) {
            placedAt = null
            RotationManager.withdraw(this)
            return false
        }

        if (!player.onGround()) return player.isInWater || player.isInPowderSnow || aboveWater(player, pos)

        val hand = handWith(player, Items.BUCKET)
        if (hand == null) {
            placedAt = null
            return false
        }

        RotationManager.submit(this, player.yRot, 90f, ROTATION_PRIORITY, RotationManager.INSTANT_SPEED)
        if (!RotationManager.isSettled(this)) return true

        use(player, hand)
        placedAt = null
        RotationManager.withdraw(this)
        return true
    }

    /** Straight above [pos] and within [NEAR_WATER] blocks of it: this landing is ours. */
    private fun aboveWater(
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        if (player.blockX != pos.x || player.blockZ != pos.z) return false
        val height = player.y - pos.y
        return height >= 0.0 && height <= NEAR_WATER
    }

    private fun falling(player: LocalPlayer): Boolean {
        if (player.onGround() || player.isFallFlying || player.isPassenger) return false
        if (player.abilities.flying || player.abilities.instabuild) return false
        if (player.isInWater || player.isInLava) return false
        return player.deltaMovement.y < 0.0 && player.fallDistance >= minFall.value
    }

    /** Y of the first surface below the player, or null. */
    private fun groundBelow(player: LocalPlayer): Double? {
        val level = mc.level ?: return null
        val from = player.position()
        val to = from.subtract(0.0, GROUND_SEARCH, 0.0)

        val hit = level.clip(ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
        if (hit.type != HitResult.Type.BLOCK) return null
        return hit.location.y
    }

    /** Offhand, or main hand with a hotbar slot, holding [item]. */
    private fun handWith(
        player: LocalPlayer,
        item: Item,
    ): Pair<InteractionHand, Int>? {
        if (player.offhandItem.item == item) return InteractionHand.OFF_HAND to -1

        val slot = InventoryManager.findHotbarSlot(item)
        return if (slot == -1) null else InteractionHand.MAIN_HAND to slot
    }

    private fun use(
        player: LocalPlayer,
        hand: Pair<InteractionHand, Int>,
    ) {
        val gameMode = mc.gameMode ?: return

        if (hand.first == InteractionHand.OFF_HAND) {
            gameMode.useItem(player, InteractionHand.OFF_HAND)
        } else {
            InventoryManager.swap(hand.second) { gameMode.useItem(player, InteractionHand.MAIN_HAND) }
        }
    }

    private fun spoofGround(event: PacketSendEvent) {
        val packet = event.packet
        if (packet !is ServerboundMovePlayerPacket) return

        val player = mc.player ?: return

        if (player.onGround()) return
        if (player.isFallFlying) return // don't fight ElytraFly
        if (player.deltaMovement.y >= 0.0) return // only spoof while descending
        if (player.fallDistance < minFall.value) return

        @Suppress("CAST_NEVER_SUCCEEDS")
        val acc = packet as PlayerMoveC2SPacketAccessor
        if (acc.isOnGround()) return

        val horizontalCollision = acc.isHorizontalCollision()

        event.replacement =
            when (packet) {
                is ServerboundMovePlayerPacket.PosRot ->
                    ServerboundMovePlayerPacket.PosRot(
                        acc.getX(),
                        acc.getY(),
                        acc.getZ(),
                        acc.getYaw(),
                        acc.getPitch(),
                        true,
                        horizontalCollision,
                    )

                is ServerboundMovePlayerPacket.Pos ->
                    ServerboundMovePlayerPacket.Pos(acc.getX(), acc.getY(), acc.getZ(), true, horizontalCollision)

                is ServerboundMovePlayerPacket.Rot ->
                    ServerboundMovePlayerPacket.Rot(acc.getYaw(), acc.getPitch(), true, horizontalCollision)

                is ServerboundMovePlayerPacket.StatusOnly ->
                    ServerboundMovePlayerPacket.StatusOnly(true, horizontalCollision)

                else -> null
            }
    }

    private companion object {
        const val MODE_BUCKET = "Bucket"
        const val MODE_PLACE = "Place"
        const val MODE_PACKET = "Packet"
        const val MODE_ELYTRA = "Elytra"

        /** Blocks of glide per block-a-tick of fall needed to get under half a block a tick (vanilla glide, 10 degrees nose up). */
        const val DEPLOY_PER_SPEED = 8.0
        const val DEPLOY_MARGIN = 3.0

        /** The server only holds the fall at one block while its own vertical speed is above -0.5. */
        const val SLOW_ENOUGH = -0.4
        const val DESCENT_FAST = -0.32
        const val DESCENT_SLOW = -0.42
        const val PITCH_STEP = 4f
        const val MAX_DIVE = 60f
        const val SPIN_DEGREES = 30f

        /** In order of preference: webs and vines reset the fall, powder snow and slime cancel its damage. */
        val PLACE_ITEMS = arrayOf(Items.COBWEB, Items.TWISTING_VINES, Items.POWDER_SNOW_BUCKET, Items.SLIME_BLOCK)
        val SNOW_ITEMS = arrayOf(Items.POWDER_SNOW_BUCKET)

        const val CELL_EPSILON = 0.01

        /** Above AutoPot and AutoXP. */
        const val ROTATION_PRIORITY = 60

        const val PREPARE_TICKS = 3.0
        const val PREPARE_MARGIN = 2.0

        const val REACH_MARGIN = 0.25

        const val GROUND_SEARCH = 64.0
        const val COLLECT_TIMEOUT_TICKS = 100

        /** Blocks above the placed water within which the landing is treated as ours. */
        const val NEAR_WATER = 2.0
    }
}
