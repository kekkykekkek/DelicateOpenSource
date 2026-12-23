package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.HotbarResync
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.RespawnAnchorBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil

/** Respawn anchor aura. */
class AnchorAura :
    Module(
        name = "AnchorAura",
        description = "Ratio-gated respawn anchor aura with split place, charge and detonate timing",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_TARGETS, PAGE_PLACE, PAGE_DAMAGE, PAGE_TIMING, PAGE_RENDER)

    private val range = float("Range", "Interaction range for placing, charging and detonating", 4.5f, 1f, 6f).on(page, PAGE_TARGETS)

    private val wallRange =
        float("Wall Range", "Range for anchors you cannot see any face of", 3.5f, 0f, 6f).on(page, PAGE_TARGETS)

    private val extrapolation =
        int("Extrapolation", "Ticks ahead to aim at a moving target, from how it moved last tick. 0 aims where it is", 0, 0, 10)
            .on(page, PAGE_TARGETS)

    private val targetRange = float("Target Range", "Only consider players within this distance", 12f, 4f, 32f).on(page, PAGE_TARGETS)

    private val stickiness = float("Stickiness", "Health a new target must beat the current one by", 2f, 0f, 10f).on(page, PAGE_TARGETS)

    private val fakePlayers = bool("Fake Players", "Also target Delicate FakePlayer entities", false).on(page, PAGE_TARGETS)

    private val place = bool("Place", "Place anchors, not just use ones already there", true).on(page, PAGE_PLACE)

    private val airPlace =
        bool("Air Place", "Place anchors with nothing to place against, on servers that allow it (2b2t)", false).on(page, PAGE_PLACE)

    private val rotate = bool("Rotate", "Face the anchor before placing, charging or setting it off", true).on(page, PAGE_PLACE)

    private val silent =
        bool(
            "Silent",
            "Swap, swing and turn on the server only: your hotbar, hand and camera stay where they are. With experimental " +
                "Grim checks the server gets your own slot back on the next tick, as a slot change right after a click flags PacketOrderE",
            true,
        ).on(page, PAGE_PLACE)

    private val rotateSpeed =
        float("Rotate Speed", "Degrees per tick while aiming", 180f, 20f, 180f).on(page, PAGE_PLACE) { rotate.value }

    private val minDamage = float("Min Damage", "Minimum damage to the target for a detonation to be worth it", 6f, 0f, 20f).on(page, PAGE_DAMAGE)

    private val maxSelfDamage = float("Max Self Damage", "Hard ceiling on damage to yourself", 6f, 0f, 20f).on(page, PAGE_DAMAGE)

    private val minRatio = float("Min Ratio", "Target damage must be at least this many times your own", 2f, 0.1f, 10f).on(page, PAGE_DAMAGE)

    private val safetyHealth = float("Safety Health", "Never detonate if it would leave you below this much health", 6f, 0f, 20f).on(page, PAGE_DAMAGE)

    private val lethalOverride = bool("Lethal Override", "Accept an unsafe trade when the blast actually kills them", true).on(page, PAGE_DAMAGE)

    private val placeDelay = int("Place Delay", "Ticks between anchor placements", 3, 0, 20).on(page, PAGE_TIMING)

    private val chargeDelay = int("Charge Delay", "Ticks between glowstone charges", 2, 0, 20).on(page, PAGE_TIMING)

    private val detonateDelay = int("Detonate Delay", "Ticks between detonations", 2, 0, 20).on(page, PAGE_TIMING)

    private val sequential =
        bool(
            "Sequential",
            "Charge and set off an anchor in the same tick instead of waiting out Detonate Delay. The slot change between " +
                "the two clicks trips Grim's experimental PacketOrderE; with experimental checks on it falls back to two ticks",
            false,
        )
            .on(page, PAGE_TIMING)

    private val pauseEating = bool("Pause Eating", "Hold off while you eat or drink", true).on(page, PAGE_TIMING)

    private val pauseMining = bool("Pause Mining", "Hold off while you mine", false).on(page, PAGE_TIMING)

    private val pauseHealth =
        float("Pause Health", "Hold off at or under this much health, absorption included. 0 never", 0f, 0f, 36f).on(page, PAGE_TIMING)

    private val render = bool("Render", "Show the anchor spot being used", true).on(page, PAGE_RENDER)

    private val renderColor = color("Color", default = ModColor(255, 170, 40, 150)).on(page, PAGE_RENDER) { render.value }

    private var placeTimer = 0
    private var chargeTimer = 0
    private var detonateTimer = 0

    private var target: LivingEntity? = null
    private var warnedNether = false
    private var shown: BlockPos? = null
    private var shownDamage = 0f

    /**
     * Anchors set off, and when. The client shows one charged until the server confirms the explosion, and clicking it
     * again meanwhile would hit air.
     */
    private val setOff = HashMap<BlockPos, Long>()

    /** What the anchor it is working on deals its target, for AutoCrystal to step aside when this beats its own hit. */
    val bestDamage: Float get() = if (shown == null) 0f else shownDamage

    override fun onEnable() {
        resetState()
        onEvent<PreTickEvent> { event -> onTick(event.mc) }
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !render.value) return@onEvent
            val pos = shown ?: return@onEvent
            event.ctx.draw { BoxStyle.draw(this, AABB(pos), renderColor.value.rgb, renderColor.value.a / 255f) }
        }
    }

    override fun onDisable() {
        resetState()
    }

    override fun onReset(reason: ResetReason) {
        resetState()
    }

    private fun resetState() {
        placeTimer = 0
        chargeTimer = 0
        detonateTimer = 0
        target = null
        warnedNether = false
        shown = null
        setOff.clear()
        RotationManager.withdraw(this)
    }

    /** Whether [pos] was set off too lately for the server's answer to have come back. */
    private fun goingOff(pos: BlockPos): Boolean {
        val at = setOff[pos] ?: return false
        return System.currentTimeMillis() - at <= NetworkModel.rttMs() + SET_OFF_MARGIN_MS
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

    /** The face of [pos] nearest the eyes that they can see, or the nearest face at all within Wall Range. */
    private fun faceHit(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): BlockHitResult? {
        val eyes = player.eyePosition
        val center = Vec3.atCenterOf(pos)
        var blind: BlockHitResult? = null
        for (face in Direction.entries.sortedBy { eyes.distanceToSqr(center.relative(it, HALF)) }) {
            val point = center.relative(face, HALF)
            if ((eyes.y - point.y) * face.stepY < 0 || (eyes.x - point.x) * face.stepX < 0 || (eyes.z - point.z) * face.stepZ < 0) continue
            val hit = BlockHitResult(point, face, pos, false)
            val clip = world.clip(ClipContext(eyes, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
            if (clip.type == HitResult.Type.MISS || clip.blockPos == pos) return hit
            if (blind == null) blind = hit
        }
        val fallback = blind ?: return null
        return if (eyes.distanceTo(fallback.location) <= wallRange.value) fallback else null
    }

    private fun onTick(mc: Minecraft) {
        val player = mc.player ?: return
        val world = mc.level ?: return
        mc.gameMode ?: return

        val screen = mc.screen
        if (screen != null && screen !is ChatScreen) return

        if (paused(player)) {
            shown = null
            RotationManager.withdraw(this)
            return
        }

        if (world.dimension() == Level.NETHER) {
            if (!warnedNether) {
                warnedNether = true
                announce("Respawn anchors don't explode in the Nether — nothing to do here.")
            }
            return
        }
        warnedNether = false

        if (placeTimer > 0) placeTimer--
        if (chargeTimer > 0) chargeTimer--
        if (detonateTimer > 0) detonateTimer--

        val current =
            TargetManager.query(
                TargetManager.Filter(
                    range = targetRange.value,
                    players = true,
                    fakePlayers = fakePlayers.value,
                    sort = TargetManager.Sort.HEALTH,
                ),
                target,
                stickiness.value.toDouble(),
            )

        target = current
        if (current == null) {
            shown = null
            RotationManager.withdraw(this)
            return
        }

        CombatManager.update(current)
        scanAndAct(mc, player, current)
    }

    private fun scanAndAct(
        mc: Minecraft,
        player: LocalPlayer,
        target: LivingEntity,
    ) {
        val world = mc.level ?: return

        val scan = ceil(range.value.toDouble()).toInt()
        val origin = player.blockPosition()
        val rangeSq = (range.value * range.value).toDouble()
        val eyes = player.eyePosition
        setOff.keys.removeIf { !goingOff(it) }

        var chargedAnchor: BlockPos? = null
        var emptyAnchor: BlockPos? = null
        var bestPlacement: BlockPos? = null
        var bestPlacementDamage = 0f

        for (x in -scan..scan) {
            for (y in -scan..scan) {
                for (z in -scan..scan) {
                    val pos = origin.offset(x, y, z)
                    if (eyes.distanceToSqr(Vec3.atCenterOf(pos)) > rangeSq) continue

                    val state = world.getBlockState(pos)

                    if (state.`is`(Blocks.RESPAWN_ANCHOR)) {
                        if (pos in setOff || faceHit(world, player, pos) == null) continue
                        if (state.getValue(RespawnAnchorBlock.CHARGE) > 0) {
                            if (chargedAnchor == null && worthIt(player, target, pos)) chargedAnchor = pos
                        } else if (emptyAnchor == null && worthIt(player, target, pos)) {
                            emptyAnchor = pos
                        }
                        continue
                    }

                    if (!place.value) continue
                    if (!state.canBeReplaced()) continue

                    val dealt = DamageManager.anchorDamageAt(Vec3.atCenterOf(pos), target, predictedBox(target))
                    if (dealt <= bestPlacementDamage) continue
                    if (!BlockPlacer.canOccupy(world, pos)) continue
                    if (!airPlace.value && !hasSupport(world, pos)) continue
                    if (eyes.distanceTo(Vec3.atCenterOf(pos)) > wallRange.value && faceHit(world, player, pos) == null) continue
                    if (!worthIt(player, target, pos)) continue

                    bestPlacementDamage = dealt
                    bestPlacement = pos
                }
            }
        }

        val working = chargedAnchor ?: emptyAnchor ?: bestPlacement
        shown = working
        shownDamage =
            when {
                working == null -> 0f
                working == bestPlacement -> bestPlacementDamage
                else -> DamageManager.anchorDamageAt(Vec3.atCenterOf(working), target, predictedBox(target))
            }
        if (working == null) RotationManager.withdraw(this)
        // One click a tick: a placement flushed this tick already used it (Grim MultiPlace, PacketOrderE).
        if (PacketLedger.tick.rightClicked) return

        if (chargedAnchor != null && detonateTimer == 0) {
            if (detonate(mc, player, chargedAnchor)) detonateTimer = detonateDelay.value
            return
        }

        if (emptyAnchor != null && chargeTimer == 0) {
            if (!charge(mc, player, emptyAnchor)) return
            chargeTimer = chargeDelay.value
            if (sequential.value && detonate(mc, player, emptyAnchor)) detonateTimer = detonateDelay.value
            return
        }

        if (bestPlacement != null && placeTimer == 0) {
            if (placeAnchor(mc, player, bestPlacement)) placeTimer = placeDelay.value
        }
    }

    private fun hasSupport(
        world: Level,
        pos: BlockPos,
    ): Boolean = Direction.entries.any { !world.getBlockState(pos.relative(it)).canBeReplaced() }

    /** The trade gate. */
    private fun worthIt(
        player: LocalPlayer,
        target: LivingEntity,
        pos: BlockPos,
    ): Boolean {
        val center = Vec3.atCenterOf(pos)
        val dealt = DamageManager.anchorDamageAt(center, target, predictedBox(target))
        val self = DamageManager.calculateAnchorDamage(center, player)

        if (lethalOverride.value && DamageManager.willKill(target, dealt)) {
            return player.health + player.absorptionAmount - self > 0.5f
        }

        if (dealt < minDamage.value) return false
        if (self > maxSelfDamage.value) return false

        val health = player.health + player.absorptionAmount
        if (health - self < safetyHealth.value) return false

        if (self <= 0.01f) return true
        return dealt / self >= minRatio.value
    }

    private fun placeAnchor(
        mc: Minecraft,
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        val world = mc.level ?: return false

        val slot = InventoryManager.findHotbarSlot(Items.RESPAWN_ANCHOR)
        if (slot == -1) return false

        val placement =
            BlockPlacer.resolve(world, player, pos)
                ?: if (airPlace.value) BlockPlacer.resolveAir(world, player, pos, BlockPlacer.defaultAirClick()) else null
        if (placement == null) return false

        // Rotate off: no look at all, the click goes out on the one the server holds (AutoCrystal does the same).
        if (!rotate.value) {
            BlockPlacer.placeNow(this, placement, look = false, silentSlot = slot, silent = silent.value, serverSlot = silent.value)
            return true
        }

        BlockPlacer.submit(
            owner = this,
            target = placement,
            hand = InteractionHand.MAIN_HAND,
            mode = PlaceMode.PACKET,
            silentSlot = slot,
            silent = silent.value,
            serverSlot = silent.value,
        )

        return true
    }

    private fun charge(
        mc: Minecraft,
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        val slot = InventoryManager.findHotbarSlot(Items.GLOWSTONE)
        if (slot == -1) return false

        val hit = aim(mc, player, pos) ?: return false
        return holding(slot) { interact(mc, player, hit) }
    }

    /** Runs [action] with [slot] in hand: on the server only when Silent, else as a visible swap. */
    private fun holding(
        slot: Int,
        action: () -> Unit,
    ): Boolean = if (silent.value) InventoryManager.withServerSlot(slot, action) else InventoryManager.withSlot(slot, action)

    /** Detonating means using the anchor with something that is *not* glowstone. */
    private fun detonate(
        mc: Minecraft,
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        val hit = aim(mc, player, pos) ?: return false
        // What the server holds is what it clicks with, whatever the hotbar shows.
        val held = InventoryManager.sentSlot().takeIf { it in 0..8 }?.let { player.inventory.getItem(it) } ?: player.mainHandItem
        if (!held.`is`(Items.GLOWSTONE)) {
            interact(mc, player, hit)
            setOff[pos.immutable()] = System.currentTimeMillis()
            return true
        }

        val slot = InventoryManager.findHotbarSlot { !it.`is`(Items.GLOWSTONE) }
        if (slot == -1) {
            announce("Every hotbar slot is glowstone — can't detonate.")
            return false
        }

        if (!holding(slot) { interact(mc, player, hit) }) return false
        setOff[pos.immutable()] = System.currentTimeMillis()
        return true
    }

    /** The click on [pos]; with Rotate, null until the aim at it has gone out. */
    private fun aim(
        mc: Minecraft,
        player: LocalPlayer,
        pos: BlockPos,
    ): BlockHitResult? {
        val world = mc.level ?: return null
        val hit = faceHit(world, player, pos) ?: return null
        if (!rotate.value) return hit
        val (yaw, pitch) = RotationUtil.rotationsTo(player.eyePosition, hit.location)
        if (silent.value) {
            RotationManager.submit(this, yaw, pitch, ROTATION_PRIORITY, rotateSpeed.value, silent = true)
        } else {
            RotationManager.submit(this, yaw, pitch, ROTATION_PRIORITY, rotateSpeed.value)
        }
        return if (RotationManager.isSettled(this)) hit else null
    }

    private fun interact(
        mc: Minecraft,
        player: LocalPlayer,
        hit: BlockHitResult,
    ) {
        val interaction = mc.gameMode ?: return

        interaction.useItemOn(player, InteractionHand.MAIN_HAND, hit)
        // As BlockPlacer does: a charge or detonate click the server refuses at full speed must not leave the hotbar wrong.
        HotbarResync.watch(player, player.inventory.selectedSlot, player.mainHandItem)
        Interactions.swingUse(player, InteractionHand.MAIN_HAND, silent.value)
    }

    private fun announce(message: String) {
        mc.player?.displayClientMessage(Component.literal("AnchorAura: $message"), false)
    }

    private companion object {
        const val PAGE_TARGETS = "Targets"
        const val PAGE_PLACE = "Place"
        const val PAGE_DAMAGE = "Damage"
        const val PAGE_TIMING = "Timing"
        const val PAGE_RENDER = "Render"

        const val HALF = 0.5
        const val ROTATION_PRIORITY = 60

        /** Two ticks over the round trip for the server's answer to a set-off. */
        const val SET_OFF_MARGIN_MS = 100L
    }
}
