package dev.delicate.module.modules.combat

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.PreMovementEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.movement.ElytraFly
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.combat.ChargeReport
import dev.delicate.util.combat.ChaseView
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.combat.SpearAim
import dev.delicate.util.combat.SpearChase
import dev.delicate.util.combat.SpearCrystals
import dev.delicate.util.combat.SpearPick
import dev.delicate.util.combat.Spears
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.entity.PopTracker
import dev.delicate.util.input.Keys
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Spear combat. Jabs whenever the jab can land (2 to 4.5 blocks along the server's look). Out of reach, a Lunge spear's
 * jab throws you at the target. It can also hold the charge, which hits anything on its ray for 1 + closing speed (m/s)
 * times the spear's multiplier, once per target every 10 ticks.
 */
class SpearGun :
    Module(
        name = "SpearGun",
        description = "Holds a spear's charge while you close in fast on a target, and aims it",
        category = Category.COMBAT,
    ) {
    override val oldNames = listOf("AutoSpear")

    val page = pages(PAGE_TARGETS, PAGE_ATTACK, PAGE_RENDER)

    val players = bool("Players", "Charge at players", true).on(page, PAGE_TARGETS)
    val mobs = bool("Mobs", "Charge at hostile mobs", false).on(page, PAGE_TARGETS)
    val animals = bool("Animals", "Charge at passive mobs", false).on(page, PAGE_TARGETS)
    val fakePlayers = bool("Fake Players", "Also charge at practice targets", false).on(page, PAGE_TARGETS)
    val range = float("Range", "How far away a target is picked up", 10f, 4f, 48f).on(page, PAGE_TARGETS)
    val fov = float("FOV", "How far off your heading a target may be, in degrees", 90f, 10f, 180f).on(page, PAGE_TARGETS)
    val throughWalls =
        bool(
            "Through Walls",
            "Pick targets you cannot see. Off: only ones in view, and one that goes out of sight is followed for 2.5 s, then let go",
            false,
        ).on(page, PAGE_TARGETS)
    val priority =
        enum(
            "Priority",
            PRIORITIES,
            0,
            "Which new target to go for. Smart: low health and close, whoever is fighting you first. A locked target is " +
                "kept until another is 16 blocks nearer",
        ).on(page, PAGE_TARGETS)
    val preferExposed =
        bool(
            "Prefer Exposed",
            "When picking a new target, go first for a player who popped a totem in the last 5 s, then for one in armour " +
                "holding no totem",
            true,
        ).on(page, PAGE_TARGETS)

    val jab = bool("Jab", "Jab the target whenever the jab can land, 2 to 4.5 blocks along your aim", true).on(page, PAGE_ATTACK)
    val lunge =
        bool("Lunge", "With a Lunge spear, jab to throw yourself at a target that is out of reach; needs 7 food", true).on(page, PAGE_ATTACK)
    val charge = bool("Charge", "Hold the spear's charge while you close in fast, for the big hit", true).on(page, PAGE_ATTACK)
    val minSpeed =
        float(
            "Min Speed",
            "How fast you must be closing on the target, in blocks a second, to start. A hit needs 4.6; a sprint is about 5.6",
            5f,
            0f,
            30f,
        ).on(page, PAGE_ATTACK) { charge.value }
    val rotate = bool("Rotate", "Aim at the target; the server aims jabs, lunges and the charge along the look it holds", true).on(page, PAGE_ATTACK)
    val rotateSpeed = float("Rotate Speed", "Degrees per tick while aiming", 180f, 20f, 180f).on(page, PAGE_ATTACK) { rotate.value }
    val minDurability =
        int(
            "Min Durability",
            "Leave a spear with this much durability alone, so it does not break mid-fight; each hit and lunge costs 1",
            5,
            0,
            200,
        ).on(page, PAGE_ATTACK)
    val swap = enum("Swap", SWAPS, SWAP_HOTBAR, "Hotbar: switch to your spear when a target is near. Off: only while you hold one").on(page, PAGE_ATTACK)
    val releaseOnHit =
        bool(
            "Release On Hit",
            "After a hit, start the charge over only if it would stop dealing damage before the next one. Otherwise keep " +
                "holding it: the same charge hits that target again once its 10-tick cooldown is up",
            true,
        ).on(page, PAGE_ATTACK) { charge.value }
    val recharge =
        bool("Recharge", "Start over when the charge stops dealing damage (9 to 15 seconds in, by spear)", true).on(page, PAGE_ATTACK) { charge.value }
    val notify = bool("Notify", "Say in chat when a charge lands, and what it took off them", false).on(page, PAGE_ATTACK)
    val chase =
        bool(
            "Chase",
            "Gliding with ElytraFly in Control or Packet mode: hold forward and it flies the passes at the locked target. " +
                "Let go, or hold back, to fly yourself",
            false,
        ).on(page, PAGE_ATTACK)
    val lockView =
        bool(
            "Lock View",
            "While chasing, your view stays on the target, turning smoothly; the mouse waits until you let go",
            false,
        ).on(page, PAGE_ATTACK) { chase.value }
    val crystals =
        bool(
            "Crystals",
            "On foot, step aside whenever AutoCrystal has a crystal to place: its hits are far bigger, and it needs the look and the hand",
            true,
        ).on(page, PAGE_ATTACK)

    val render =
        bool(
            "Render",
            "Mark the locked target, and the box the spear is aimed at: where the server will have it when your packet lands",
            true,
        ).on(page, PAGE_RENDER)
    val renderColor = color("Color", default = ModColor(175, 110, 255, 220)).on(page, PAGE_RENDER) { render.value }

    private var charging = false

    /** Set when the charge should start at this tick's movement packet; see [startQueued]. */
    private var startWanted = false
    private var lostTicks = 0
    private var releaseTicks = 0
    private var target: LivingEntity? = null
    private val spearAim = SpearAim()
    private val candidates = ArrayList<LivingEntity>()
    private val spearChase = SpearChase()
    private val chaseView = ChaseView()
    private val report = ChargeReport()

    /** Where the spear is aimed at the locked target this tick: its box where the server will have it. */
    private var aimedBox: AABB? = null

    /** Lock View holds the view this tick: Chase is flying a pass. */
    private var viewHeld = false

    /** Chase flew this tick's pass (forward held, ElytraFly steerable). */
    private var chasing = false

    /** A jab went out this tick: the charge's use waits a tick, as a use after an attack is out of order (Grim PacketOrderJ). */
    private var jabbed = false

    /** Ticks a lunge has waited for the charge (see [waitsForCombo]); it goes anyway past [COMBO_WAIT_MAX]. */
    private var comboWait = 0

    /**
     * When the charge last met the locked target, and which one ([contactId]). The server keeps a 10-tick cooldown per
     * target.
     */
    private var contactTick = Int.MIN_VALUE / 2
    private var contactId = -1

    /** When AutoCrystal last had a crystal to place (player ticks): see [SpearCrystals.crystalTurn]. */
    private var crystalShotTick = Int.MIN_VALUE / 2

    /** When the locked target was last in sight (player ticks): with Through Walls off it is kept [SIGHT_GRACE_TICKS] past that. */
    private var seenTick = 0

    /** The last entity event that could be our own charge landing; read on the client thread. */
    private val hitEvent = AtomicReference<ClientboundEntityEventPacket?>()

    /** Who hurt whom since the last tick (cause id to entity id), from the damage events the server sends; client thread drains it. */
    private val hurtEvents = ConcurrentLinkedQueue<Pair<Int, Int>>()

    override fun onEnable() {
        stop()
        report.reset()
        onEvent<PacketReceiveEvent> { event ->
            when (val packet = event.packet) {
                is ClientboundEntityEventPacket -> if (packet.eventId == KINETIC_HIT) hitEvent.set(packet)
                is ClientboundDamageEventPacket -> if (packet.sourceCauseId >= 0) hurtEvents.add(packet.sourceCauseId to packet.entityId)
            }
        }
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            tick(event.mc, player)
            report.tick(target, player.tickCount)?.let { CommandManager.chat("§5[SpearGun] §r$it") }
        }
        // An item use carries a rotation, which has to be the one this tick's movement packet leaves us at (Grim BadPacketsJ).
        onEvent<PreMovementEvent> { Minecraft.getInstance().player?.let { startQueued(it) } }
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            val player = mc.player
            val held = target
            if (render.value && player != null && held != null) mark(event, held)
            if (!viewHeld || player == null || held == null || mc.screen != null) {
                chaseView.release()
                return@onEvent
            }
            chaseView.frame(player, held, mc.deltaTracker.getGameTimeDeltaPartialTick(true))
        }
    }

    /**
     * Marks [held]: a faint box where it is drawn, and the box aimed at, where the server will have it, joined by a
     * line. A glider is drawn several blocks behind its server position.
     */
    private fun mark(
        event: RenderWorldEvent,
        held: LivingEntity,
    ) {
        val aimed = aimedBox ?: return
        val partial = mc.deltaTracker.getGameTimeDeltaPartialTick(true)
        val drawn = held.boundingBox.move(held.getPosition(partial).subtract(held.position()))
        val color = renderColor.value
        val faint = color.copy(a = color.a * FAINT_ALPHA / 255)
        event.ctx.draw {
            outlineBox(drawn, faint, MARK_WIDTH)
            filledBox(aimed, color.copy(a = color.a * FILL_ALPHA / 255))
            outlineBox(aimed, color, MARK_WIDTH)
            val from = drawn.center
            val to = aimed.center
            line(from.x, from.y, from.z, to.x, to.y, to.z, faint, MARK_WIDTH)
        }
    }

    /** Lock View is turning the view, so the mouse must not (MixinEntity). */
    fun holdsView(): Boolean = enabled && viewHeld

    /** Chase is flying the passes, which takes forward held: ElytraAvoid stands down meanwhile, as you are fighting. */
    fun chasing(): Boolean = enabled && chasing

    /** The charge in hand goes to AutoCrystal the moment it has a crystal to place (on foot, Crystals on): it need not pause for it. */
    fun handsOver(player: LocalPlayer): Boolean = enabled && crystals.value && !gliding(player) && player.useItem.has(DataComponents.KINETIC_WEAPON)

    override fun onDisable() = stop()

    override fun onReset(reason: ResetReason) = stop()

    private fun tick(
        mc: Minecraft,
        player: LocalPlayer,
    ) {
        // Released for a fresh charge: vanilla gets a tick with the key up before it goes again. Aim and chase carry on.
        val releasing = releaseTicks > 0
        if (releasing) releaseTicks--
        jabbed = false
        viewHeld = false
        chasing = false

        val slot = spearSlot(player)
        if (slot < 0) {
            stop()
            return
        }

        var restarted = false
        var hurt = false
        var hurtOther = false
        while (true) {
            val (cause, entity) = hurtEvents.poll() ?: break
            if (cause != player.id) continue
            if (entity == target?.id) hurt = true else hurtOther = true
        }
        landed(mc, player)?.let { hit ->
            // A contact that hurt only someone else started their cooldown, not the locked target's. One that hurt
            // nobody may have been a slow touch that still spent it.
            if (hurt || !hurtOther) {
                contactTick = player.tickCount
                contactId = hit.id
            }
            // The server reports any contact above its knockback speed, even one too slow to hurt. Only a contact that
            // hurt counts as a landed charge.
            if (!hurt) return@let
            if (notify.value) report.landed(hit, player.tickCount)
            if (releaseOnHit.value && charging && !outlastsCooldown(player)) {
                restart(mc)
                restarted = true
            }
        }

        val found = pick(player)
        if (found == null) {
            RotationManager.withdraw(this)
            if (++lostTicks > LOST_TICKS) stop()
            return
        }
        lostTicks = 0
        if (found !== target || player.hasLineOfSight(found)) seenTick = player.tickCount
        if (found !== target) {
            spearChase.reset()
            if (found.id != contactId) contactTick = Int.MIN_VALUE / 2
        }
        target = found
        spearAim.update(found, player.tickCount)
        CombatManager.update(found)
        // On foot a crystal hits far harder than the spear and they share the hurt cooldown, so AutoCrystal takes the
        // look and hand while it has a shot.
        if (ModuleManager.get<AutoCrystal>()?.hasShot() == true) crystalShotTick = player.tickCount
        if (crystals.value && SpearCrystals.crystalTurn(!gliding(player), crystalShotTick, player.tickCount)) {
            handOver(mc)
            return
        }
        if (slot != player.inventory.selectedSlot) InventoryManager.requestSlot(this, slot, CombatPriority.SPEAR)

        val spear = player.mainHandItem.takeIf { it.has(DataComponents.PIERCING_WEAPON) }
        // Where the server takes a jab sent now: from where our last move left us, along the look it holds, at the
        // target's predicted server position.
        val eye = player.position().add(0.0, testEyeHeight(player), 0.0)
        val self = player.vehicle ?: player
        val moved = Vec3(self.x - self.xo, self.y - self.yo, self.z - self.zo)
        val box = spearAim.box(found, spearAim.leadTicks(player.tickCount))
        aimedBox = box
        // Out of a jab's reach by distance; the aim's own pitch must not decide it, or a target off level would stall.
        val reach = spear?.get(DataComponents.ATTACK_RANGE)?.let { it.effectiveMaxRange(player) + it.hitboxMargin() } ?: LUNGE_FROM
        val toward = box.center.subtract(eye).normalize()
        val distance = sqrt(box.distanceToSqr(eye))
        val far = spear == null || distance > reach + maxOf(0.0, moved.dot(toward))
        // On foot with a Lunge spear, the charge is held ahead of the lunge that carries it onto the target.
        val combo = spear != null && lungeCombo(player, spear)
        val inCombo = combo && far && distance <= comboReach(player, spear)
        val plan = if (chase.value && spear != null) flyPass(mc, player, found) else null
        chasing = plan != null
        viewHeld = plan != null && lockView.value
        // On foot, a target far to the side and out of reach is left alone: aiming at it silently would turn W into a
        // strafe and lunge you sideways.
        val aside = plan == null && !gliding(player) && far && !inCombo && offCamera(player, box.center) > FOOT_AIM_ANGLE
        if (rotate.value) {
            if (aside) {
                RotationManager.withdraw(this)
            } else {
                aim(player, found, far && !inCombo, plan?.move ?: ownMove(player), plan?.look, plan?.hovering == true, plan?.leadBias ?: 0.0)
            }
        }
        // Over the target between dives a jab is always a tick late (it crosses the look square on), and would only blunt the dive.
        val jabs = plan?.hovering != true && jabLands(player, spear ?: ItemStack.EMPTY, found, box, eye, moved)
        val holdLunge = combo && far && comboWait < COMBO_WAIT_MAX && waitsForCombo(player, spear, found, distance)
        comboWait = if (holdLunge) comboWait + 1 else 0
        if (spear != null && !restarted && !releasing && !holdLunge && !aside) attack(player, spear, found, far, jabs)

        if (!charge.value || restarted || releasing) return
        if (!charging) {
            // Gliding, the charge's delay has to run out before the pass, whichever way the target is heading now.
            val arms = combo && armsForCombo(player, spear, found, distance)
            if (!gliding(player) && !arms && closingSpeed(player, found) < minSpeed.value) return
            start()
        }
        when {
            player.isUsingItem -> holdUse(mc)

            player.mainHandItem.has(DataComponents.KINETIC_WEAPON) -> {
                // With the key down and no use, vanilla would start one under the camera's look rather than this tick's
                // packet's (Grim BadPacketsJ). Ours goes out at the movement packet instead.
                if (!physicallyHeld(mc)) mc.options.keyUse.isDown = false
                startWanted = true
            }
        }

        // Past the damage window the charge does nothing more until it is started again.
        val kinetic = player.useItem.get(DataComponents.KINETIC_WEAPON)
        if (recharge.value && player.isUsingItem && kinetic != null && player.ticksUsingItem > kinetic.computeDamageUseDuration()) restart(mc)
    }

    /**
     * The target to fight: a new one within Range and FOV, or the locked one, kept until it is gone or someone else is
     * far nearer. With Through Walls off a new one must be in sight, and the locked one is dropped after
     * [SIGHT_GRACE_TICKS] out of sight.
     */
    private fun pick(player: LocalPlayer): LivingEntity? {
        val filter =
            TargetManager.Filter(
                range = range.value,
                players = players.value,
                hostile = mobs.value,
                passive = animals.value,
                fakePlayers = fakePlayers.value,
                fov = fov.value,
                wallsRange = if (throughWalls.value) Float.POSITIVE_INFINITY else 0f,
            )
        val lockRange = (range.value * LOCK_STRETCH).coerceAtMost(MAX_LOCK_RANGE)
        val kept = throughWalls.value || player.tickCount - seenTick <= SIGHT_GRACE_TICKS
        val held =
            target?.takeIf {
                kept && TargetManager.accepts(it, filter.copy(range = lockRange, fov = 360f, wallsRange = Float.POSITIVE_INFINITY))
            }
        val best = newTarget(player, filter)
        if (held == null || best == null || best === held) return held ?: best
        return if (player.distanceTo(best) + SWITCH_MARGIN < player.distanceTo(held)) best else held
    }

    /** The best target to take up within [filter], by Priority, and with Prefer Exposed the most exposed first. */
    private fun newTarget(
        player: LocalPlayer,
        filter: TargetManager.Filter,
    ): LivingEntity? {
        TargetManager.queryAll(filter, candidates)
        val sort = TargetManager.Sort.entries[priority.value]
        val best =
            SpearPick.best(
                candidates,
                { if (preferExposed.value) exposure(it) else SpearPick.GUARDED },
                { TargetManager.metric(player, it, sort) },
            )
        candidates.clear()
        return best
    }

    /** How open [entity] is to a finishing charge ([SpearPick.exposure]); anything but a player counts as guarded. */
    private fun exposure(entity: LivingEntity): Int {
        if (entity !is Player) return SpearPick.GUARDED
        val totem = entity.offhandItem.`is`(Items.TOTEM_OF_UNDYING) || entity.mainHandItem.`is`(Items.TOTEM_OF_UNDYING)
        val armoured = ARMOUR_SLOTS.any { !entity.getItemBySlot(it).isEmpty }
        return SpearPick.exposure(PopTracker.sinceLast(entity.uuid), armoured, totem)
    }

    /**
     * While only forward is held, flies this tick's pass at [target] through ElytraFly. Returns the plan, or null when
     * ElytraFly cannot steer.
     */
    private fun flyPass(
        mc: Minecraft,
        player: LocalPlayer,
        target: LivingEntity,
    ): SpearChase.Plan? {
        if (!mc.options.keyUp.isDown || mc.options.keyDown.isDown) return null
        val fly = ModuleManager.get<ElytraFly>() ?: return null
        val (horizontal, vertical) = fly.steerLimits(player) ?: return null
        val kinetic = player.mainHandItem.get(DataComponents.KINETIC_WEAPON)
        val rtt = (NetworkModel.rttMs() / NetworkModel.tickMs()).toInt()
        val cooldown = ((kinetic?.contactCooldownTicks() ?: 0) - (player.tickCount - contactTick) - rtt).coerceAtLeast(0)
        val armed =
            when {
                kinetic == null || !charge.value -> 0

                player.isUsingItem -> (kinetic.delayTicks() - player.ticksUsingItem).coerceAtLeast(0)

                // Released: the ticks left with the key up, one to send the use, then the delay.
                else -> releaseTicks + 1 + kinetic.delayTicks()
            }
        // A contact's damage: 1 + closing speed (m/s) times the spear's multiplier, past armour, capped at their
        // health.
        val base = player.getAttributeBaseValue(Attributes.ATTACK_DAMAGE)
        val multiplier = kinetic?.damageMultiplier()?.toDouble() ?: 1.0
        val standing = (target.health + target.absorptionAmount).toDouble()
        val worth = { closing: Double ->
            val raw = base + floor(closing * TICKS_PER_SECOND * multiplier)
            min(DamageManager.afterHitDefenses(target, raw.toFloat()).toDouble(), standing)
        }
        val plan =
            spearChase.pass(
                player,
                target,
                spearAim,
                spearAim.leadTicks(player.tickCount),
                maxOf(cooldown, armed),
                horizontal,
                vertical,
                fly.speed.value.toDouble(),
                testEyeHeight(player),
                rtt,
                worth,
            )
        fly.steer(plan.move)
        return plan
    }

    /** How far we move this tick: ElytraFly's own command when it steers the glide, otherwise the motion we carry. */
    private fun ownMove(player: LocalPlayer): Vec3 {
        val fly = ModuleManager.get<ElytraFly>()?.takeIf { it.enabled }
        return fly?.pendingMove(player) ?: (player.vehicle ?: player).deltaMovement
    }

    /**
     * The spear to fight with, never one down to Min Durability: the held one, or with Swap the hotbar one whose charge
     * hits hardest at your current speed, then the one ready soonest. Never changes mid-charge.
     */
    private fun spearSlot(player: LocalPlayer): Int {
        val inventory = player.inventory
        val held = inventory.selectedSlot
        if (swap.value == SWAP_OFF) return held.takeIf { fightsWith(inventory.getItem(it)) } ?: -1
        if (player.isUsingItem && player.usedItemHand == InteractionHand.MAIN_HAND && fightsWith(player.mainHandItem)) return held
        val gliding = gliding(player)
        val lunging = lunge.value && Spears.canLunge(player)
        return (0..8)
            .filter { fightsWith(inventory.getItem(it)) }
            .maxWithOrNull(
                compareBy<Int> { slot ->
                    val stack = inventory.getItem(slot)
                    SpearPick.chargeScore(
                        stack.get(DataComponents.KINETIC_WEAPON)?.damageMultiplier() ?: 0f,
                        Spears.sharpnessLevel(player, stack),
                        Spears.lungeLevel(player, stack),
                        gliding,
                        lunging,
                    )
                }.thenBy { -(inventory.getItem(it).get(DataComponents.KINETIC_WEAPON)?.delayTicks() ?: 0) }
                    .thenBy { it == held },
            ) ?: -1
    }

    /** A spear with durability to spare. */
    private fun fightsWith(stack: ItemStack): Boolean = stack.has(DataComponents.KINETIC_WEAPON) && SpearPick.durable(Spears.usesLeft(stack), minDurability.value)

    private fun start() {
        charging = true
        lostTicks = 0
    }

    /**
     * Jabs [target] when it can land; with a Lunge spear and the target out of reach ([far]), jabs anyway to throw you
     * at it. Both wait for full charge and for the server to hold the aim. [meets] is whether the ray meets the target.
     */
    private fun attack(
        player: LocalPlayer,
        spear: ItemStack,
        target: LivingEntity,
        far: Boolean,
        meets: Boolean,
    ) {
        if (player.cannotAttackWithItem(spear, 0)) return
        if (rotate.value && !RotationManager.isSettled(this)) return
        val hits = jab.value && !far && meets
        val lunges = lunge.value && far && Spears.lungeLevel(player, spear) > 0 && Spears.canLunge(player)
        if (!hits && !lunges) return
        if (!PacketLedger.canSend(PacketLedger.Category.ATTACK) || !PacketLedger.mayHit(target.id)) return
        Interactions.sendJab(player, spear)
        jabbed = true
    }

    /**
     * Whether a lunge can carry the charge: on foot with a Lunge spear, and Lunge and Charge both on. The push counts
     * as speed for the charge's next ticks, far outdamaging a jab, but only once the charge is past its delay
     * ([armsForCombo]).
     */
    private fun lungeCombo(
        player: LocalPlayer,
        spear: ItemStack,
    ): Boolean = charge.value &&
        lunge.value &&
        !gliding(player) &&
        Spears.lungeLevel(player, spear) > 0 &&
        Spears.canLunge(player) &&
        spear.has(DataComponents.KINETIC_WEAPON)

    /**
     * How far off a target can be for a lunge sent now to bring the charge onto it: 4.5 blocks plus that tick's move
     * along the look, from where the push left you, so the push counts twice.
     */
    private fun comboReach(
        player: LocalPlayer,
        spear: ItemStack,
    ): Double {
        val range = spear.get(DataComponents.ATTACK_RANGE) ?: return 0.0
        val push = LUNGE_PUSH_PER_LEVEL * Spears.lungeLevel(player, spear)
        return range.effectiveMaxRange(player) + range.hitboxMargin() + 2 * push
    }

    /**
     * Whether to start the charge for a lunge: [target] is in [comboReach], or will be once the charge is past its
     * delay. Not earlier, as a held use swallows your own clicks.
     */
    private fun armsForCombo(
        player: LocalPlayer,
        spear: ItemStack,
        target: LivingEntity,
        distance: Double,
    ): Boolean {
        val kinetic = spear.get(DataComponents.KINETIC_WEAPON) ?: return false
        val rtt = (NetworkModel.rttMs() / NetworkModel.tickMs()).roundToInt()
        val closing = maxOf(0.0, closingSpeed(player, target) / TICKS_PER_SECOND)
        return distance <= comboReach(player, spear) + PRE_ARM_MARGIN + closing * (kinetic.delayTicks() + 2 + rtt)
    }

    /**
     * Whether a lunge at [target], [distance] off, waits for the charge. One sent too early is wasted and the next is
     * over a second away, so it also waits for a target about to come into [comboReach].
     */
    private fun waitsForCombo(
        player: LocalPlayer,
        spear: ItemStack,
        target: LivingEntity,
        distance: Double,
    ): Boolean {
        val kinetic = spear.get(DataComponents.KINETIC_WEAPON) ?: return false
        val ready = player.isUsingItem && player.ticksUsingItem >= kinetic.delayTicks() - 1
        val reach = comboReach(player, spear)
        if (distance <= reach) return !ready
        val closing = closingSpeed(player, target) / TICKS_PER_SECOND
        return closing > 0 && distance - reach <= closing * COMBO_WAIT_TICKS
    }

    /**
     * Whether a jab sent now lands: its ray must meet [box], narrowed for a glider by our prediction error, so it waits
     * out a change of course rather than waste the cooldown.
     */
    private fun jabLands(
        player: LocalPlayer,
        spear: ItemStack,
        target: LivingEntity,
        box: AABB,
        eye: Vec3,
        moved: Vec3,
    ): Boolean {
        // A glider's course changes throw the prediction blocks out; one on foot keeps to it closely enough for its box.
        val doubt = if (target.isFallFlying) spearAim.doubt(spearAim.leadTicks(player.tickCount)) else 0.0
        if (doubt >= minOf(box.xsize, box.ysize, box.zsize) / 2) return false
        return Interactions.spearMeets(player, spear, target, box.inflate(-doubt), eye, moved)
    }

    /**
     * Starts the charge at the movement packet, under the look it carries. Vanilla's own right-click would send it
     * earlier with the camera's look.
     */
    private fun startQueued(player: LocalPlayer) {
        if (!startWanted || jabbed) return
        startWanted = false
        val gameMode = Minecraft.getInstance().gameMode ?: return
        if (!charging || player.isUsingItem || !player.mainHandItem.has(DataComponents.KINETIC_WEAPON)) return
        gameMode.useItem(player, InteractionHand.MAIN_HAND)
        if (player.isUsingItem) holdUse(Minecraft.getInstance())
    }

    /**
     * Whether the charge that just landed is worth keeping. The same target can be hit again after 10 ticks, while
     * starting over costs 12 to 17, so it is kept unless its damage window closes first.
     */
    private fun outlastsCooldown(player: LocalPlayer): Boolean {
        val kinetic = player.useItem.get(DataComponents.KINETIC_WEAPON) ?: return false
        if (!player.isUsingItem) return false
        val left = kinetic.computeDamageUseDuration() - player.ticksUsingItem
        val fresh = 2 + (NetworkModel.rttMs() / NetworkModel.tickMs()).roundToInt() + kinetic.delayTicks()
        return left > kinetic.contactCooldownTicks() + fresh
    }

    /**
     * Lets go so the charge starts over. Waits out the round trip first, or the server's word that the old use ended
     * would end the new one too.
     */
    private fun restart(mc: Minecraft) {
        mc.options.keyUse.isDown = false
        charging = false
        releaseTicks = 1 + (NetworkModel.rttMs() / NetworkModel.tickMs()).roundToInt()
    }

    /** Gives AutoCrystal the hand and the look: lets go of the charge, aims at nothing and holds no slot. */
    private fun handOver(mc: Minecraft) {
        if (charging) mc.options.keyUse.isDown = physicallyHeld(mc)
        charging = false
        startWanted = false
        aimedBox = null
        RotationManager.withdraw(this)
        InventoryManager.releaseSlot(this)
    }

    private fun stop() {
        val mc = Minecraft.getInstance()
        if (charging) mc.options.keyUse.isDown = physicallyHeld(mc)
        charging = false
        crystalShotTick = Int.MIN_VALUE / 2
        startWanted = false
        lostTicks = 0
        releaseTicks = 0
        comboWait = 0
        target = null
        viewHeld = false
        chasing = false
        chaseView.release()
        spearAim.reset()
        spearChase.reset()
        hitEvent.set(null)
        hurtEvents.clear()
        RotationManager.withdraw(this)
        InventoryManager.releaseSlot(this)
    }

    /**
     * Runs just before vanilla reads the keys. With our use key down and no use going, vanilla would start one under
     * the camera's look (Grim BadPacketsJ), so the key goes up and ours restarts at the movement packet.
     */
    fun beforeKeybinds() {
        val mc = Minecraft.getInstance()
        val player = mc.player ?: return
        if (!charging || player.isUsingItem || !mc.options.keyUse.isDown || physicallyHeld(mc)) return
        mc.options.keyUse.isDown = false
        if (player.mainHandItem.has(DataComponents.KINETIC_WEAPON)) startWanted = true
    }

    /** Vanilla starts the use and keeps it going for as long as the key is down. */
    private fun holdUse(mc: Minecraft) {
        if (mc.screen == null) mc.options.keyUse.isDown = true
    }

    /** The entity our charge just landed on, from the event the server sends us when it does. */
    private fun landed(
        mc: Minecraft,
        player: LocalPlayer,
    ): Entity? {
        val packet = hitEvent.getAndSet(null) ?: return null
        val level = mc.level ?: return null
        return if (packet.getEntity(level) === player) target else null
    }

    /**
     * Aims where the server will test the hit: at [target]'s position led to the tick that reads this packet. Out of
     * reach with Lunge on, aims level, as a lunge weakens with pitch. Aims along [away] instead when Chase gives one,
     * to avoid a grazing contact.
     */
    private fun aim(
        player: LocalPlayer,
        target: LivingEntity,
        far: Boolean,
        move: Vec3,
        away: Vec3?,
        hovering: Boolean,
        leadBias: Double,
    ) {
        val eye = player.position().add(move).add(0.0, testEyeHeight(player), 0.0)
        val lead = spearAim.leadTicks(player.tickCount) + leadBias
        val toTarget = spearAim.predict(lead).add(0.0, target.bbHeight / 2.0, 0.0).subtract(eye)
        val off = away ?: if (sparesCharge(player, far || hovering, move, lead, toTarget)) spearChase.offTarget(move, toTarget) else null
        val (yaw, pitch) =
            if (off != null) {
                RotationUtil.rotationsTo(Vec3.ZERO, off)
            } else {
                spearAim.look(eye, move, target.bbHeight.toDouble(), lead)
            }
        val gliding = gliding(player)
        val level = far && lunge.value && !gliding
        // Locked on in flight, the spear outranks ElytraTarget's mace climb, which would hold the look from far out.
        val priority = if (gliding) CombatPriority.SPEAR_CHASE else CombatPriority.SPEAR
        // Silent even with Lock View: this aim jumps about up close, so the view gets its own smooth turn (ChaseView).
        RotationManager.submit(this, yaw, if (level) 0f else pitch, priority, rotateSpeed.value)
    }

    /**
     * Whether to keep the look off the target this tick. A contact too slow to hurt still spends its 10-tick cooldown,
     * so while gliding with the charge ready the look goes on only when [move] closes fast enough to hurt, or for a jab
     * about to be ready (not when [noJab]).
     */
    private fun sparesCharge(
        player: LocalPlayer,
        noJab: Boolean,
        move: Vec3,
        lead: Double,
        toTarget: Vec3,
    ): Boolean {
        if (!gliding(player) || !charge.value || !player.isUsingItem) return false
        val kinetic = player.useItem.get(DataComponents.KINETIC_WEAPON) ?: return false
        if (player.ticksUsingItem < kinetic.delayTicks() - 1) return false
        val reach = player.useItem.get(DataComponents.ATTACK_RANGE)?.effectiveMaxRange(player)?.toDouble() ?: LUNGE_FROM.toDouble()
        val line = toTarget.normalize()
        if (toTarget.length() > reach + maxOf(0.0, move.dot(line)) + SPARE_REACH) return false
        // A jab a tick from ready takes the look this tick (the server casts it along the look it already holds).
        val delay = player.currentItemAttackStrengthDelay
        val jabIn = ceil(delay * (1f - player.getAttackStrengthScale(0f)))
        if (jab.value && !noJab && jabIn <= 1f) return false
        val drift = spearAim.predict(lead + 1).subtract(spearAim.predict(lead))
        val closing = move.subtract(drift).dot(line) * TICKS_PER_SECOND
        val needed = kinetic.damageConditions().map { it.minRelativeSpeed() }.orElse(0f)
        return closing < needed
    }

    /**
     * The eye height the server tests the charge from. Flying on a chestplate, the server has already closed the glide
     * and stands us up, though the client still draws us gliding.
     */
    private fun testEyeHeight(player: LocalPlayer): Double {
        if (ModuleManager.get<ElytraFly>()?.chestFlying(player) != true) return player.eyeHeight.toDouble()
        return player.getEyeHeight(if (player.isShiftKeyDown) Pose.CROUCHING else Pose.STANDING).toDouble()
    }

    /** How far [at] is off the camera's heading, in degrees either way (0 to 180). */
    private fun offCamera(
        player: LocalPlayer,
        at: Vec3,
    ): Float {
        val yaw = RotationUtil.rotationsTo(player.eyePosition, at).first
        return abs(Mth.wrapDegrees(yaw - RotationManager.cameraYaw(player)))
    }

    /** Gliding, or flying on a chestplate between its deploys (ElytraFly), which the charge treats the same. */
    private fun gliding(player: LocalPlayer): Boolean = player.isFallFlying || ModuleManager.get<ElytraFly>()?.chestFlying(player) == true

    /** How fast you and [target] are closing, in blocks a second: your motion toward it less its motion away. */
    private fun closingSpeed(
        player: LocalPlayer,
        target: LivingEntity,
    ): Double {
        val toward = target.boundingBox.center.subtract(player.getEyePosition(1f)).normalize()
        // How far each moved last tick, as the server measures a charge; motion reads low once friction is taken off.
        val self = player.vehicle ?: player
        val mine = Vec3(self.x - self.xo, self.y - self.yo, self.z - self.zo)
        val theirs = Vec3(target.x - target.xo, target.y - target.yo, target.z - target.zo)
        return mine.subtract(theirs).dot(toward) * TICKS_PER_SECOND
    }

    private fun physicallyHeld(mc: Minecraft): Boolean {
        if (mc.screen != null) return false
        val key = KeyBindingHelper.getBoundKeyOf(mc.options.keyUse)
        return when (key.type) {
            InputConstants.Type.MOUSE ->
                when (key.value) {
                    InputConstants.MOUSE_BUTTON_LEFT -> mc.mouseHandler.isLeftPressed
                    InputConstants.MOUSE_BUTTON_RIGHT -> mc.mouseHandler.isRightPressed
                    InputConstants.MOUSE_BUTTON_MIDDLE -> mc.mouseHandler.isMiddlePressed
                    else -> false
                }

            InputConstants.Type.KEYSYM -> Keys.isDown(key.value)

            // GLFW reads keys by key code only; a scancode bind has no code to read.
            InputConstants.Type.SCANCODE -> false
        }
    }

    private companion object {
        const val PAGE_TARGETS = "Targets"
        const val PAGE_ATTACK = "Attack"
        const val PAGE_RENDER = "Render"

        /** The drawn box and the lead line, and the aimed box's fill, as shares of the colour's own alpha (of 255). */
        const val FAINT_ALPHA = 110
        const val FILL_ALPHA = 45
        const val MARK_WIDTH = 1.5f

        /** A jab's longest reach, for a spear without its own range. */
        const val LUNGE_FROM = 4.5f

        /**
         * On foot, an out-of-reach target further off the camera's heading than this is not aimed at: past about 67
         * degrees the move fix turns W into a strafe.
         */
        const val FOOT_AIM_ANGLE = 60f

        val SWAPS = listOf("Hotbar", "Off")
        const val SWAP_HOTBAR = 0
        const val SWAP_OFF = 1

        val PRIORITIES = listOf("Distance", "Health", "Angle", "Smart")
        val ARMOUR_SLOTS = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

        /** The entity event the server sends the charger when a charge hits something. */
        const val KINETIC_HIT: Byte = 2

        /** Ticks a charge waits for a lost target to come back before letting go. */
        const val LOST_TICKS = 20

        /** With Through Walls off, a locked target out of sight this long is let go. */
        const val SIGHT_GRACE_TICKS = 50
        const val TICKS_PER_SECOND = 20.0

        /** A locked target is kept out to this many times Range, at most [MAX_LOCK_RANGE] blocks. */
        const val LOCK_STRETCH = 1.5f
        const val MAX_LOCK_RANGE = 96f

        /** How far past the charge's reach a target may be and still be looked off: it can close that in a tick. */
        const val SPARE_REACH = 2.0

        /** Blocks nearer another target must be to take over from a locked one. */
        const val SWITCH_MARGIN = 16f

        /** Lunge's push per level, in blocks a tick (lunge.json: 0.458 a level). */
        const val LUNGE_PUSH_PER_LEVEL = 0.458

        /** Blocks past [comboReach] a target may be for the charge to start ahead of a lunge, besides what you close. */
        const val PRE_ARM_MARGIN = 1.0

        /** How many ticks a lunge waits for a target coming into [comboReach]. */
        const val COMBO_WAIT_TICKS = 10

        /** The longest a lunge waits in a row: past the slowest spear's delay (15 ticks) and a round trip. */
        const val COMBO_WAIT_MAX = 24
    }
}
