package dev.delicate.module.modules.combat

import dev.delicate.command.CommandManager
import dev.delicate.event.events.EntityDeathEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.on
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.KillWatch
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.oneDecimal
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.RespawnAnchorBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/**
 * Places a respawn anchor at the crosshair, charges it and sets it off. With an Activate Key one press runs the combo
 * once; without, it runs while the module is on. Safe first places glowstone where it cuts the blast on you most, and
 * the final click aims past it on the server only. Blatant does it all in one tick. Rests in the Nether, where anchors
 * don't explode.
 */
class AnchorMacro :
    Module(
        name = "AnchorMacro",
        description = "Places, charges and sets off an anchor where you look; one press of Activate Key runs it. Safe + Silent is SilentSafeAnchor",
        category = Category.GHOST,
    ) {
    val page = pages(PAGE_ACTIONS, PAGE_SAFETY, PAGE_TIMING)

    private val activateKey =
        keybind(
            "Activate Key",
            "One press runs the whole combo once on what you look at: place, charge, shield and set off. With none, it runs " +
                "the whole time the module is on",
        ).on(page, PAGE_ACTIONS)
    private val place = bool("Place", "Put an anchor down where you look when there is none", true).on(page, PAGE_ACTIONS)
    private val explodeWith =
        enum(
            "Explode With",
            EXPLODE_ITEMS,
            EXPLODE_TOTEM,
            "What to hold when setting it off. Anything but glowstone does it; a totem leaves one in your hand for the blast",
        ).on(page, PAGE_ACTIONS)
    private val silent =
        bool("Silent", "Swap and swing on the server only: your hotbar and hand stay as they are", true).on(page, PAGE_ACTIONS)
    private val blatant =
        bool(
            "Blatant",
            "Run the whole combo in the one tick of the press: place, charge, shield and set off at once, with no delays and " +
                "no waiting on the aim; a click off the crosshair sends its own look first. Grim flags several clicks in one " +
                "tick (MultiPlace), so this is for servers without it",
            false,
        ).on(page, PAGE_ACTIONS)
    private val pauseEating = bool("Pause Eating", "Do nothing while eating or drinking", true).on(page, PAGE_ACTIONS)
    private val pauseOnKill =
        bool(
            "Pause On Kill",
            "When a player dies near you, drop the combo running and do nothing for Pause Seconds, so no anchor goes off on " +
                "their loot; then carry on by itself. Presses in the pause are ignored",
            true,
        ).on(page, PAGE_ACTIONS)
    private val pauseSeconds =
        float("Pause Seconds", "How long Pause On Kill does nothing for after a kill", 3f, 0.5f, 15f).on(page, PAGE_ACTIONS) { pauseOnKill.value }

    private val safe =
        bool(
            "Safe",
            "Before setting it off, put a glowstone block between you and the anchor where it cuts the blast on you most. " +
                "When the shield hides the anchor from your crosshair, the set-off aims past it on the server only",
            true,
        )
            .on(page, PAGE_SAFETY)
    private val minSaving =
        float("Min Saving", "Only place the shield if it spares you at least this much health", 1f, 0.5f, 10f)
            .on(page, PAGE_SAFETY) { safe.value }
    private val safetyHealth =
        float("Safety Health", "Never set one off if it would leave you below this much health; 0 is off", 4f, 0f, 20f)
            .on(page, PAGE_SAFETY)

    private val placeDelay = int("Place Delay", "Ticks between anchor placements", 2, 0, 20).on(page, PAGE_TIMING)
    private val chargeDelay = int("Charge Delay", "Ticks between charges", 1, 0, 20).on(page, PAGE_TIMING)
    private val detonateDelay = int("Detonate Delay", "Ticks between detonations", 1, 0, 20).on(page, PAGE_TIMING)

    private var placeTimer = 0
    private var chargeTimer = 0
    private var detonateTimer = 0

    /** The anchor being worked on, placed or found in the crosshair, so a shield that hides it doesn't lose it. */
    private var locked: BlockPos? = null

    /** Ticks the current press has left to finish its combo; 0 while waiting for a press. Activate Key only. */
    private var runTicks = 0

    /** The anchor a shield already went up for: one shield an anchor, so the combo isn't stalled building a wall. */
    private var shielded: BlockPos? = null

    /** Shield clicks tried for [shieldTriesFor] so far; the limiter or a refused swap can keep one from going out. */
    private var shieldTries = 0
    private var shieldTriesFor: BlockPos? = null
    private var warnedNether = false
    private var warnedHealth = false

    /** Ticks Pause On Kill has left; 0 when not paused. */
    private var pauseTicks = 0

    /** Blatant sent a look packet of its own this tick, so the look the server had goes back after. */
    private var looked = false

    /** The anchor last set off, and when: shown charged until the server's word it blew up comes back, and not clicked again meanwhile. */
    private var setOff: BlockPos? = null
    private var setOffAt = 0L

    override fun onEnable() {
        placeTimer = 0
        chargeTimer = 0
        detonateTimer = 0
        locked = null
        runTicks = 0
        shielded = null
        shieldTriesFor = null
        warnedNether = false
        warnedHealth = false
        pauseTicks = 0
        setOff = null
        // A press from before it was switched on is not a request.
        activateKey.takePress()

        onEvent<EntityDeathEvent> { event ->
            if (!pauseOnKill.value || !KillWatch.isNearbyKill(mc, event.entity)) return@onEvent
            pauseTicks = KillWatch.pauseTicks(pauseSeconds.value)
            finish()
        }
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            if (placeTimer > 0) placeTimer--
            if (chargeTimer > 0) chargeTimer--
            if (detonateTimer > 0) detonateTimer--
            tick(player)
        }
    }

    override fun onDisable() {
        RotationManager.withdraw(this)
    }

    private fun tick(player: LocalPlayer) {
        val world = mc.level ?: return
        val keyed = activateKey.isBound
        if (pauseTicks > 0) {
            pauseTicks--
            // A press in the pause is not kept for after it.
            activateKey.takePress()
            return
        }
        if (keyed && activateKey.takePress()) {
            runTicks = RUN_TICKS
            locked = null
        }
        if (mc.gui.screen() != null) return
        if (pauseEating.value && player.isUsingItem) return

        if (world.dimension() == Level.NETHER) {
            if (!warnedNether) {
                warnedNether = true
                CommandManager.chat("§5[AnchorMacro] §rAnchors don't explode in the Nether — resting here.")
            }
            return
        }
        warnedNether = false

        if (keyed) {
            if (runTicks == 0) return
            if (--runTicks == 0) {
                finish()
                return
            }
        }

        if (blatant.value) {
            rush(world, player, keyed)
            return
        }
        // One right-click a tick: a second in the same tick is what Grim's MultiPlace and PacketOrderE look for.
        if (PacketLedger.tick.rightClicked) return

        val anchor = target(world, keyed)
        if (anchor != null) {
            work(world, player, anchor)
            return
        }
        // The anchor this press worked on is gone, set off or broken: the press is spent.
        if (keyed && locked != null) {
            finish()
            return
        }
        placeAnchor(world, player, keyed)
    }

    /**
     * The anchor to work on. A press keeps the one it started on; without a key the crosshair's comes first, then the
     * last one, which a shield may now hide.
     */
    private fun target(
        world: Level,
        keyed: Boolean,
    ): BlockPos? {
        val seen = crosshair()?.blockPos?.takeIf { isAnchor(world, it) }
        val held = locked?.takeIf { isAnchor(world, it) }
        val gone = goingOff()
        if (gone != null && (seen == gone || held == gone)) return null
        return if (keyed) held ?: seen.takeIf { locked == null } else seen ?: held
    }

    /** The anchor set off too lately for the server's answer to have come back, or null. */
    private fun goingOff(): BlockPos? = setOff?.takeIf { System.currentTimeMillis() - setOffAt <= NetworkModel.rttMs() + SET_OFF_MARGIN_MS }

    /**
     * Blatant: the whole combo in one tick, each click acting on what the client predicts from the one before. The
     * server's old look is restored at the end.
     */
    private fun rush(
        world: Level,
        player: LocalPlayer,
        keyed: Boolean,
    ) {
        RotationManager.withdraw(this)
        val yaw = PacketLedger.lastYaw
        val pitch = PacketLedger.lastPitch
        looked = false
        try {
            var anchor = target(world, keyed)
            if (anchor == null) {
                if (keyed && locked != null) {
                    finish()
                    return
                }
                anchor = placeAnchor(world, player, keyed)?.takeIf { isAnchor(world, it) } ?: return
            }
            work(world, player, anchor)
        } finally {
            if (looked) BlockPlacer.sendLook(player, yaw, pitch)
        }
    }

    private fun work(
        world: Level,
        player: LocalPlayer,
        anchor: BlockPos,
    ) {
        locked = anchor
        if (chargeOf(world, anchor) == 0) {
            if (chargeTimer > 0 && !blatant.value) return
            if (!charge(world, player, anchor)) return
            chargeTimer = chargeDelay.value
            // Blatant goes on with the charge the client already shows; otherwise it goes off on a later tick.
            if (!blatant.value || chargeOf(world, anchor) == 0) return
        }
        if (detonateTimer > 0 && !blatant.value) return
        // The shield takes this tick's click; the anchor goes off on a later one.
        if (safe.value && shield(world, player, anchor)) return
        if (!survivable(player, anchor)) return
        if (detonate(world, player, anchor)) {
            setOff = anchor.immutable()
            setOffAt = System.currentTimeMillis()
            detonateTimer = detonateDelay.value
            shielded = null
            shieldTriesFor = null
            finish()
        }
    }

    /** Ends the press's combo, or the anchor's round without a key, and lets go of any aim. */
    private fun finish() {
        runTicks = 0
        locked = null
        RotationManager.withdraw(this)
    }

    /** Puts an anchor down where you look; where it went, or null when none did. */
    private fun placeAnchor(
        world: Level,
        player: LocalPlayer,
        keyed: Boolean,
    ): BlockPos? {
        if (!place.value || (placeTimer > 0 && !blatant.value)) return null
        val hit = crosshair() ?: return null
        if (hit.blockPos == goingOff()) return null
        // Grass and the like are replaced; anything else gets the anchor on the face you look at.
        val pos = if (world.getBlockState(hit.blockPos).canBeReplaced()) hit.blockPos else hit.blockPos.relative(hit.direction)
        if (!BlockPlacer.canOccupy(world, pos)) return null
        val slot = InventoryManager.findHotbarSlot(Items.RESPAWN_ANCHOR)
        if (slot == -1) return null
        if (blatant.value) lookAt(player, hit.location, hit.blockPos)
        if (!holding(slot) { click(player, hit) }) return null
        placeTimer = placeDelay.value
        if (keyed) locked = pos
        return pos
    }

    private fun charge(
        world: Level,
        player: LocalPlayer,
        anchor: BlockPos,
    ): Boolean {
        val slot = InventoryManager.findHotbarSlot(Items.GLOWSTONE)
        if (slot == -1) return false
        val hit = clickOn(world, player, anchor) ?: return false
        return holding(slot) { click(player, hit) }
    }

    /** Sets the anchor off. Glowstone would only charge it again, so anything else in hand does it. */
    private fun detonate(
        world: Level,
        player: LocalPlayer,
        anchor: BlockPos,
    ): Boolean {
        val hit = clickOn(world, player, anchor) ?: return false
        if (explodeWith.value == EXPLODE_TOTEM) {
            val totem = InventoryManager.findHotbarSlot(Items.TOTEM_OF_UNDYING)
            if (totem != -1) return holding(totem) { click(player, hit) }
        }

        // What the server holds is what it clicks with, whatever the hotbar shows.
        val held = InventoryManager.sentSlot().takeIf { it in 0..8 }?.let { player.inventory.getItem(it) } ?: player.mainHandItem
        if (!held.`is`(Items.GLOWSTONE)) {
            click(player, hit)
            return true
        }
        val slot = InventoryManager.findHotbarSlot { !it.`is`(Items.GLOWSTONE) }
        if (slot == -1) return false
        return holding(slot) { click(player, hit) }
    }

    /**
     * The click on [anchor]: the crosshair's own when it is on the anchor, otherwise a visible face aimed at on the
     * server only. Null until that aim has gone out.
     */
    private fun clickOn(
        world: Level,
        player: LocalPlayer,
        anchor: BlockPos,
    ): BlockHitResult? {
        val hit = crosshair()?.takeIf { it.blockPos == anchor }
        if (blatant.value) {
            // The crosshair was worked out before this tick's clicks: a shield put up since may now hide its spot.
            val seen = hit?.takeIf { sees(world, player, it.location, anchor) } ?: visibleFace(world, player, anchor, null) ?: return null
            lookAt(player, seen.location, anchor)
            return seen
        }
        // The server judges a click by the last look it was sent: while an aim of ours holds it, bring it to the crosshair.
        if (hit != null && !RotationManager.owns(this)) return hit
        val seen = hit ?: visibleFace(world, player, anchor, null) ?: return null
        return if (aim(player, seen.location)) seen else null
    }

    /**
     * Turns to [point] on the server in one step. Returns whether that look has gone out, so a click now is judged by
     * it.
     */
    private fun aim(
        player: LocalPlayer,
        point: Vec3,
    ): Boolean {
        val (yaw, pitch) = RotationUtil.rotationsTo(player.eyePosition, point)
        RotationManager.submit(this, yaw, pitch, ROTATION_PRIORITY, RotationManager.INSTANT_SPEED, silent = true)
        return RotationManager.isSettled(this)
    }

    /**
     * Blatant's aim: sends a look at [point] now, unless the server's look already meets [pos]. The server judges each
     * click by the last look.
     */
    private fun lookAt(
        player: LocalPlayer,
        point: Vec3,
        pos: BlockPos,
    ) {
        if (Interactions.lookMeets(player, PacketLedger.lastYaw, PacketLedger.lastPitch, AABB(pos), player.blockInteractionRange())) return
        val (yaw, pitch) = RotationUtil.rotationsTo(player.eyePosition, point)
        BlockPlacer.sendLook(player, yaw, pitch)
        looked = true
    }

    /**
     * Places glowstone where it cuts the blast on you most, if that saves at least Min Saving. Tries the cells beside
     * the anchor and above those, skipping any that would hide every face of it. Returns whether the shield holds this
     * tick.
     */
    private fun shield(
        world: Level,
        player: LocalPlayer,
        anchor: BlockPos,
    ): Boolean {
        if (shielded == anchor) return false
        val glowstone = InventoryManager.findHotbarSlot(Items.GLOWSTONE)
        if (glowstone == -1) return false
        val chosen = bestShield(world, player, anchor) ?: return false
        if (blatant.value) {
            // One try, in this tick: the set-off follows it at once, and sees the shield the client already shows.
            shielded = anchor
            lookAt(player, chosen.hit, chosen.support)
            BlockPlacer.placeNow(this, chosen, look = false, silentSlot = glowstone, silent = silent.value, serverSlot = silent.value)
            return false
        }
        if (!aim(player, chosen.hit)) return true
        if (shieldTriesFor != anchor) {
            shieldTriesFor = anchor
            shieldTries = 0
        }
        // Counts as shielded only once the click has gone out. After too many dropped clicks the anchor goes off
        // without it, if still survivable.
        if (shieldTries >= MAX_SHIELD_TRIES) {
            shielded = anchor
            return false
        }
        shieldTries++
        BlockPlacer.placeNow(this, chosen, look = false, silentSlot = glowstone, silent = silent.value, serverSlot = silent.value) {
            shielded = anchor
        }
        return true
    }

    private fun bestShield(
        world: Level,
        player: LocalPlayer,
        anchor: BlockPos,
    ): PlacementTarget? {
        val center = Vec3.atCenterOf(anchor)
        val unshielded = DamageManager.calculateAnchorDamage(center, player)
        if (unshielded < minSaving.value) return null

        var best: PlacementTarget? = null
        // A spot must spare at least Min Saving; among those, the one that spares the most.
        var bestDamage = unshielded - minSaving.value
        for (dir in Direction.Plane.HORIZONTAL) {
            val side = anchor.relative(dir)
            for (spot in arrayOf(side, side.above())) {
                if (!BlockPlacer.canOccupy(world, spot)) continue
                if (visibleFace(world, player, anchor, spot) == null) continue
                val target = shieldTarget(world, player, spot, anchor) ?: continue
                val damage = DamageManager.anchorDamageWithShield(center, player, spot)
                if (damage <= bestDamage) {
                    bestDamage = damage
                    best = target
                }
            }
        }
        return best
    }

    /**
     * How to place a shield at [spot] without clicking the anchor, which glowstone would charge. When the nearest face
     * is the anchor's, the block below is used.
     */
    private fun shieldTarget(
        world: Level,
        player: LocalPlayer,
        spot: BlockPos,
        anchor: BlockPos,
    ): PlacementTarget? {
        val resolved = BlockPlacer.resolve(world, player, spot) ?: return null
        if (resolved.support != anchor) return resolved
        val below = spot.below()
        if (below == anchor) return null
        val state = world.getBlockState(below)
        if (state.isAir || state.canBeReplaced() || !player.isWithinBlockInteractionRange(below, 0.0)) return null
        return PlacementTarget(spot, below, Direction.UP, Vec3.atCenterOf(below).add(0.0, HALF, 0.0))
    }

    /**
     * A point on a face of [pos] the eyes can see and reach, nearest first, counting [extra] as a block. Only faces
     * turned toward the eyes, as strict-direction anticheats require.
     */
    private fun visibleFace(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
        extra: BlockPos?,
    ): BlockHitResult? {
        val eye = player.eyePosition
        val center = Vec3.atCenterOf(pos)
        val blocker = extra?.let { AABB(it) }
        val reach = player.blockInteractionRange()
        for (face in Direction.entries.sortedBy { eye.distanceToSqr(center.relative(it, HALF)) }) {
            val middle = center.relative(face, HALF)
            if ((eye.x - middle.x) * face.stepX < 0 || (eye.y - middle.y) * face.stepY < 0 || (eye.z - middle.z) * face.stepZ < 0) continue
            for (point in facePoints(middle, face)) {
                if (eye.distanceTo(point) > reach) continue
                if (blocker != null && blocker.clip(eye, point).isPresent) continue
                if (sees(world, player, point, pos)) return BlockHitResult(point, face, pos, false)
            }
        }
        return null
    }

    /** Whether nothing but [pos] itself stands between the eyes and [point]. */
    private fun sees(
        world: Level,
        player: LocalPlayer,
        point: Vec3,
        pos: BlockPos,
    ): Boolean {
        val clip = world.clip(ClipContext(player.eyePosition, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
        return clip.type == HitResult.Type.MISS || clip.blockPos == pos
    }

    /** The middle of a face and four points around it, for a face only partly in sight. */
    private fun facePoints(
        middle: Vec3,
        face: Direction,
    ): List<Vec3> {
        val (a, b) =
            when (face.axis) {
                Direction.Axis.X -> Direction.UP to Direction.SOUTH
                Direction.Axis.Y -> Direction.EAST to Direction.SOUTH
                Direction.Axis.Z -> Direction.UP to Direction.EAST
            }
        val points = arrayListOf(middle)
        for (i in SIDES) for (j in SIDES) points += middle.relative(a, i * INSET).relative(b, j * INSET)
        return points
    }

    /** Whether the blast leaves you above Safety Health; says so once when it wouldn't. */
    private fun survivable(
        player: LocalPlayer,
        anchor: BlockPos,
    ): Boolean {
        if (safetyHealth.value <= 0f) return true
        val self = DamageManager.calculateAnchorDamage(Vec3.atCenterOf(anchor), player)
        val left = player.health + player.absorptionAmount - self
        if (left >= safetyHealth.value) {
            warnedHealth = false
            return true
        }
        if (!warnedHealth) {
            warnedHealth = true
            CommandManager.chat("§5[AnchorMacro] §rThat would leave you on §c${oneDecimal(left)}§r — not setting it off.")
        }
        return false
    }

    private fun crosshair(): BlockHitResult? = (mc.hitResult as? BlockHitResult)?.takeIf { it.type == HitResult.Type.BLOCK }

    private fun isAnchor(
        world: Level,
        pos: BlockPos,
    ): Boolean = world.getBlockState(pos).`is`(Blocks.RESPAWN_ANCHOR)

    /** The charge the client shows in the anchor at [pos]. */
    private fun chargeOf(
        world: Level,
        pos: BlockPos,
    ): Int = world.getBlockState(pos).getValue(RespawnAnchorBlock.CHARGE)

    /** Runs [action] with [slot] in hand: on the server only when Silent, else as a visible swap. */
    private fun holding(
        slot: Int,
        action: () -> Unit,
    ): Boolean = if (silent.value) InventoryManager.withServerSlot(slot, action) else InventoryManager.withSlot(slot, action)

    private fun click(
        player: LocalPlayer,
        hit: BlockHitResult,
    ) {
        mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, hit)
        Interactions.swingUse(player, InteractionHand.MAIN_HAND, silent.value)
    }

    private companion object {
        const val PAGE_ACTIONS = "Actions"
        const val PAGE_SAFETY = "Safety"
        const val PAGE_TIMING = "Timing"

        val EXPLODE_ITEMS = listOf("Totem", "Held")
        const val EXPLODE_TOTEM = 0

        /** Time one press has to finish its combo, whatever the delays. */
        const val RUN_TICKS = 40

        /** As AnchorAura: a set-off you asked for outranks the auras' aim. */
        const val ROTATION_PRIORITY = 60

        /** Two ticks over the round trip for the server's answer to a set-off. */
        const val SET_OFF_MARGIN_MS = 100L

        /** Ticks a shield click is tried for before the anchor goes off without it. */
        const val MAX_SHIELD_TRIES = 4

        const val HALF = 0.5
        const val INSET = 0.3
        val SIDES = intArrayOf(-1, 1)
    }
}
