package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.ItemTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.attribute.EnvironmentAttributes
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.BedBlock
import net.minecraft.world.level.block.state.properties.BedPart
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3

/** Beds as bombs, where beds are bombs. */
class BedAura :
    Module(
        name = "BedAura",
        description = "Places and detonates beds on targets where beds explode",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val place = bool("Place", "Put beds down next to the target", true)
    val detonate = bool("Detonate", "Set beds off", true)
    val existing = bool("Existing Beds", "Also set off beds you did not place", true).visibleWhen { detonate.value }

    val range = float("Range", "How far a target may be", 5f, 2f, 6f)
    val placeRange = float("Place Range", "How far a bed may be placed", 4.5f, 2f, 6f).visibleWhen { place.value }
    val minDamage = float("Min Damage", "Least damage worth a bed", 7f, 1f, 36f)
    val maxSelf = float("Max Self", "Most damage you will take from your own bed", 6f, 0f, 36f)
    val facePlace = bool("Face Place", "Allow beds against the target's face, closer but riskier", true)
    val mobs = bool("Mobs", "Also bomb hostile mobs", false)

    val mode = enum("Mode", MODES, 0, "Strict waits for the turn, Packet does not")
    val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 175f, 20f, 180f)
    val delay = int("Delay", "Milliseconds between actions", 120, 0, 1000)

    private val extrapolation =
        int("Extrapolation", "Ticks ahead to aim at a moving target, from how it moved last tick. 0 aims where it is", 0, 0, 10)
    private val airPlace =
        bool(
            "Air Place",
            "Allow a bed with no floor under it: against any block beside it, or in mid-air on servers that allow it (2b2t)",
            false,
        )
    private val instant = bool("Instant", "Set off your own bed the moment it is placed, without waiting out Delay", true)
    private val pauseEating = bool("Pause Eating", "Hold off while you eat or drink", true)
    private val pauseMining = bool("Pause Mining", "Hold off while you mine", false)
    private val pauseHealth = float("Pause Health", "Hold off at or under this much health, absorption included. 0 never", 0f, 0f, 36f)
    private val render = bool("Render", "Show the bed spot being used", true)
    private val renderColor = color("Color", default = ModColor(255, 90, 120, 160)).visibleWhen { render.value }

    private val refill = bool("Refill", "With no bed in the hotbar, swap one in from the rest of your inventory", true)
    private val refillSlot = int("Refill Slot", "Hotbar slot beds are swapped into", 9, 1, 9).visibleWhen { refill.value }

    private val timer = Timer()
    private val refillTimer = Timer()

    /** Our last bed, set off at once by Instant. */
    private var instantPending = false
    private var shown: AABB? = null

    override fun onEnable() {
        timer.reset()
        instantPending = false
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !render.value) return@onEvent
            val box = shown ?: return@onEvent
            event.ctx.draw { BoxStyle.draw(this, box, renderColor.value.rgb, renderColor.value.a / 255f) }
        }

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent
            tick(player, world)
        }
    }

    override fun onDisable() {
        release()
        ours.clear()
    }

    override fun onReset(reason: ResetReason) {
        release()
        ours.clear()
    }

    /** Lets go of the turn and the pending action; [ours] is kept so a lost target does not forget our beds. */
    private fun release() {
        RotationManager.withdraw(this)
        ActionScheduler.cancel(this)
        shown = null
    }

    private fun paused(player: LocalPlayer): Boolean {
        if (pauseEating.value && player.isUsingItem) return true
        if (pauseMining.value && mc.gameMode?.isDestroying == true) return true
        val health = pauseHealth.value
        return health > 0f && player.health + player.absorptionAmount <= health
    }

    /** Where [target] will be after Extrapolation ticks, if it keeps moving as it did last tick. */
    private fun predictedBox(target: LivingEntity): AABB {
        val ticks = extrapolation.value
        if (ticks <= 0) return target.boundingBox
        val dx = (target.x - target.xo) * ticks
        val dy = if (target.onGround()) 0.0 else (target.y - target.yo) * ticks
        val dz = (target.z - target.zo) * ticks
        return target.boundingBox.move(dx, dy, dz)
    }

    private fun tick(
        player: LocalPlayer,
        world: Level,
    ) {
        if (!bedsExplode(world, player.blockPosition())) {
            release()
            return
        }

        val target =
            TargetManager.query(
                TargetManager.Filter(
                    range = range.value + REACH_SLACK,
                    players = true,
                    hostile = mobs.value,
                    fakePlayers = true,
                ),
            ) ?: run {
                release()
                return
            }

        CombatManager.update(target)

        if (paused(player)) {
            release()
            return
        }
        val instantNow = instant.value && instantPending
        if (!instantNow && !timer.passed(delay.value.toLong())) return
        instantPending = false

        // A bed already on the ground is free damage; spending another one is not.
        if (detonate.value && detonateNearby(player, world, target)) return
        if (place.value) placeNear(player, world, target)
    }

    // ---- detonating ----

    private fun detonateNearby(
        player: LocalPlayer,
        world: Level,
        target: LivingEntity,
    ): Boolean {
        val best = bestBed(player, world, target) ?: return false
        val (pos, _) = best

        val hit = BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false)

        if (mode.value == MODE_PACKET) {
            aimAt(player, Vec3.atCenterOf(pos))
            mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, hit)
            timer.reset()
            return true
        }

        aimAt(player, Vec3.atCenterOf(pos))
        if (!RotationManager.isSettled(this)) return true

        mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, hit)
        timer.reset()
        return true
    }

    /** The bed within reach whose blast is worth setting off, best damage first. */
    private fun bestBed(
        player: LocalPlayer,
        world: Level,
        target: LivingEntity,
    ): Pair<BlockPos, Float>? {
        val reach = range.value.toDouble()
        val origin = player.blockPosition()
        val radius = reach.toInt() + 1

        var bestPos: BlockPos? = null
        var bestDamage = 0f

        for (x in -radius..radius) {
            for (y in -radius..radius) {
                for (z in -radius..radius) {
                    val pos = origin.offset(x, y, z)
                    val state = world.getBlockState(pos)
                    if (state.block !is BedBlock) continue
                    // One half is enough to set it off; the head is where it goes bang.
                    if (state.getValue(BedBlock.PART) != BedPart.HEAD) continue
                    if (!existing.value && pos !in ours) continue
                    if (!player.isWithinBlockInteractionRange(pos, 0.0)) continue

                    val damage = DamageManager.bedDamageAt(Vec3.atCenterOf(pos), target, box = predictedBox(target))
                    if (damage < minDamage.value) continue

                    val self = DamageManager.bedDamageAt(Vec3.atCenterOf(pos), player)
                    if (self > maxSelf.value) continue
                    if (DamageManager.willKill(player, self)) continue

                    if (damage > bestDamage) {
                        bestDamage = damage
                        bestPos = pos
                    }
                }
            }
        }

        return bestPos?.let { it to bestDamage }
    }

    // ---- placing ----

    /** One number-key swap of a bed from the main inventory into [refillSlot], as pressing that key over it would. */
    private fun refillBed(player: LocalPlayer) {
        val gameMode = mc.gameMode ?: return
        // A click while a container is open would land in the wrong menu.
        val screen = mc.gui.screen()
        if (screen != null && screen !is InventoryScreen) return
        if (!refillTimer.passed(REFILL_DELAY_MS)) return

        val hotbar = refillSlot.value - 1
        if (InventoryManager.blocked(hotbar)) return
        val from = (MAIN_START until MAIN_END).firstOrNull { player.inventory.getItem(it).isBed() } ?: return
        if (!PacketLedger.canSend(PacketLedger.Category.INVENTORY)) return
        if (!InventoryManager.isInventoryQuiet(player)) {
            InventoryManager.requestQuiet(player)
            return
        }

        gameMode.handleContainerInput(player.inventoryMenu.containerId, from, hotbar, ContainerInput.SWAP, player)
        refillTimer.reset()
    }

    private fun placeNear(
        player: LocalPlayer,
        world: Level,
        target: LivingEntity,
    ) {
        val slot = InventoryManager.findHotbarSlot { it.isBed() }
        if (slot < 0) {
            if (refill.value) refillBed(player)
            return
        }

        val spot = bestSpot(player, world, target)
        if (spot == null) {
            shown = null
            return
        }
        shown = AABB(spot.foot).minmax(AABB(spot.head))

        val placement =
            BlockPlacer.resolve(world, player, spot.foot)
                ?: if (airPlace.value) BlockPlacer.resolveAir(world, player, spot.foot, BlockPlacer.defaultAirClick()) else null
        if (placement == null) return

        if (mode.value == MODE_PACKET) {
            InventoryManager.swap(slot) {
                BlockPlacer.submit(
                    owner = this,
                    target = placement,
                    mode = PlaceMode.PACKET,
                    priority = ROTATION_PRIORITY,
                    speed = rotationSpeed.value,
                    yaw = spot.yaw,
                    pitch = PLACE_PITCH,
                )
                BlockPlacer.restoreLook()
            }
            ours.add(spot.head)
            timer.reset()
            return
        }

        if (ActionScheduler.hasPending(this)) return

        // Aimed at the scored yaw rather than the clicked face, for the same reason as above.
        BlockPlacer.submit(
            owner = this,
            target = placement,
            hand = InteractionHand.MAIN_HAND,
            mode = PlaceMode.STRICT,
            priority = ROTATION_PRIORITY,
            speed = rotationSpeed.value,
            silentSlot = slot,
            onPlaced = {
                ours.add(spot.head)
                timer.reset()
                instantPending = true
            },
            yaw = spot.yaw,
            pitch = PLACE_PITCH,
        )
    }

    private class Spot(
        val foot: BlockPos,
        val head: BlockPos,
        val yaw: Float,
        val damage: Float,
    )

    /** Where a bed would do the most damage. */
    private fun bestSpot(
        player: LocalPlayer,
        world: Level,
        target: LivingEntity,
    ): Spot? {
        val centre = target.blockPosition()
        val radius = SEARCH_RADIUS

        var best: Spot? = null
        var bestDamage = minDamage.value

        for (x in -radius..radius) {
            for (y in -1..radius) {
                for (z in -radius..radius) {
                    val foot = centre.offset(x, y, z)
                    if (!facePlace.value && foot.distToCenterSqr(target.x, target.y, target.z) < FACE_PLACE_RADIUS_SQ) continue
                    if (!player.isWithinBlockInteractionRange(foot, 0.0)) continue
                    if (foot.distToCenterSqr(player.x, player.y, player.z) > placeRange.value * placeRange.value) continue
                    if (!BlockPlacer.canOccupy(world, foot)) continue
                    if (!airPlace.value && !world.getBlockState(foot.below()).isSolidRender) continue

                    for (facing in Direction.Plane.HORIZONTAL) {
                        val head = foot.relative(facing)
                        if (!BlockPlacer.canOccupy(world, head)) continue

                        val damage = DamageManager.bedDamageAt(Vec3.atCenterOf(head), target, box = predictedBox(target))
                        if (damage <= bestDamage) continue

                        val self = DamageManager.bedDamageAt(Vec3.atCenterOf(head), player)
                        if (self > maxSelf.value || DamageManager.willKill(player, self)) continue

                        bestDamage = damage
                        best = Spot(foot, head, facing.toYRot(), damage)
                    }
                }
            }
        }

        return best
    }

    // ---- helpers ----

    /** 26.x keeps this on the level's environment attributes rather than the dimension id. */
    private fun bedsExplode(
        world: Level,
        pos: BlockPos,
    ): Boolean = runCatching {
        world.environmentAttributes().getValue(EnvironmentAttributes.BED_RULE, pos).destroyOnUse()
    }.getOrDefault(false)

    private fun aimAt(
        player: LocalPlayer,
        point: Vec3,
    ) {
        val (yaw, pitch) = RotationUtil.rotationsTo(Vec3(player.x, player.eyeY, player.z), point)
        RotationManager.submit(this, yaw, pitch, priority = ROTATION_PRIORITY, speed = rotationSpeed.value)
    }

    /** Beds this module placed, so "Existing Beds" off still lets it finish its own. */
    private val ours = HashSet<BlockPos>()

    /** Items are data-driven now; the bed tag is what remains of `BedItem`. */
    private fun ItemStack.isBed(): Boolean = typeHolder().`is`(ItemTags.BEDS)

    private companion object {
        val MODES = listOf("Strict", "Packet")
        const val MODE_PACKET = 1

        /** Main inventory slots, as the player's inventory menu numbers them. */
        const val MAIN_START = 9
        const val MAIN_END = 36

        /** Lets the server's slot update land before another swap is tried. */
        const val REFILL_DELAY_MS = 250L

        const val ROTATION_PRIORITY = CombatPriority.BED
        const val REACH_SLACK = 1.5f
        const val SEARCH_RADIUS = 3
        const val FACE_PLACE_RADIUS_SQ = 2.25
        const val PLACE_PITCH = 60f
    }
}
