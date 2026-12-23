package dev.delicate.module.modules.combat

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.mixin.accessor.LocalPlayerAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.on
import dev.delicate.util.Timer
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.entity.EntityTracker
import dev.delicate.util.input.Keys
import dev.delicate.util.oneDecimal
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.Registries
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.MaceItem
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/** The mace smash, taken at the moment it is worth the most. */
class AutoMace :
    Module(
        name = "AutoMace",
        description = "Times mace smashes for the fall bonus and the critical",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_TARGETS, PAGE_ATTACK, PAGE_SETUP)

    val players = bool("Players", "Attack players", true).on(page, PAGE_TARGETS)
    val mobs = bool("Mobs", "Attack hostile mobs", false).on(page, PAGE_TARGETS)
    val fakePlayers = bool("Fake Players", "Also attack practice targets", false).on(page, PAGE_TARGETS)
    val range = float("Range", "How far a target may be. Vanilla reach is 3", 3f, 2f, 4.5f).on(page, PAGE_TARGETS)

    val onlySmash = bool("Only Smash", "Swing only when the fall bonus applies", true).on(page, PAGE_ATTACK)
    val minDamage = float("Min Damage", "Skip a swing predicted to do less than this", 0f, 0f, 40f).on(page, PAGE_ATTACK)

    val hold = bool("Hold For Peak", "Keep falling while the hit still lands, for more damage", true).on(page, PAGE_ATTACK)
    val holdUntil =
        float("Hold Until", "Stop waiting once you have fallen this far; past 8 a block is worth 1", 8f, 2f, 30f)
            .on(page, PAGE_ATTACK) { hold.value }

    val stopSprint =
        bool("Stop Sprint", "Release sprint for the swing. Sprinting cancels the 1.5x critical", true).on(page, PAGE_ATTACK)
    val fullCharge =
        bool(
            "Full Charge",
            "Wait for the weapon in hand to charge before swinging. The mace goes in only for the hit, so the hit keeps " +
                "that weapon's charge and damage; off swings as soon as the smash is ready, since the fall bonus is not scaled",
            false,
        ).on(page, PAGE_ATTACK)

    val setup =
        enum(
            "Setup",
            SETUPS,
            SETUP_OFF,
            "How to build a fall when there is none. A wind charge at your feet is the only thing " +
                "that reaches the threshold on level ground",
        ).on(page, PAGE_SETUP)
    val windDelay =
        int("Wind Delay", "Milliseconds between wind charges", 1500, 400, 6000)
            .on(page, PAGE_SETUP) { setup.value == SETUP_WIND }

    val swap = enum("Swap", SWAPS, SWAP_SILENT, "How to get the mace in hand").on(page, PAGE_SETUP)
    val rotate = bool("Rotate", "Aim at the target before swinging", true).on(page, PAGE_SETUP)
    val rotationSpeed =
        float("Rotate Speed", "Degrees per tick while aiming", 180f, 20f, 180f)
            .on(page, PAGE_SETUP) { rotate.value }
    val delay = int("Delay", "Milliseconds between swings", 60, 0, 1000).on(page, PAGE_SETUP)
    val notify = bool("Notify", "Print what each smash was worth", false).on(page, PAGE_SETUP)

    private val timer = Timer()
    private val windTimer = Timer()

    /** Set while a smash is pending, so the sprint suppressor knows to hold sprint off. */
    private var arming = false

    /** Ticks spent waiting for the peak, so a fall that never resolves still swings. */
    private var heldTicks = 0

    /** Where the target will be next tick, from EntityTracker. */
    private val predicted = DoubleArray(3)

    /** True while a smash goes out, so Criticals lets it through: holding a smash for charge lands without it. */
    var striking = false
        private set

    override fun onEnable() {
        timer.reset()
        windTimer.reset()
        arming = false
        heldTicks = 0

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent
            tick(player, world)
        }

        onEvent<MovementInputEvent> { event ->
            if (arming && stopSprint.value) event.sprint = false
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        RotationManager.withdraw(this)
        InventoryManager.releaseSlot(this)
        arming = false
        heldTicks = 0
    }

    private fun tick(
        player: LocalPlayer,
        world: Level,
    ) {
        val maceSlot = maceSlot(player)
        // ElytraTarget flies its own dives and times their hits.
        if (maceSlot == NO_MACE || ModuleManager.get<ElytraTarget>()?.flying == true) {
            release()
            return
        }

        val target =
            TargetManager.query(
                TargetManager.Filter(
                    range = range.value + QUERY_MARGIN,
                    players = players.value,
                    hostile = mobs.value,
                    fakePlayers = fakePlayers.value,
                ),
            ) ?: run {
                release()
                return
            }

        CombatManager.update(target)
        val smash = MaceItem.canSmashAttack(player)

        if (!smash && onlySmash.value) {
            arming = false
            heldTicks = 0
            setUpFall(player, target)
            return
        }

        arming = smash

        if (rotate.value) aim(player, target)

        if (!inReach(player, target)) return
        if (!timer.passed(delay.value.toLong())) return

        val charge = player.getAttackStrengthScale(0.5f)
        if (fullCharge.value && charge <= CRIT_CHARGE) return

        val stack = player.inventory.getItem(maceSlot)
        val damage = predictDamage(player, world, target, stack, charge)
        if (damage < minDamage.value) return

        if (hold.value && smash && !shouldStrikeNow(player, world, target, damage)) {
            heldTicks++
            return
        }

        // A raised shield takes the smash whole: keep the swing for when it comes down.
        if (target is Player && target.isBlocking) return

        if (rotate.value && !Interactions.canHit(player, target)) return

        // A sprint the server still counts denies the critical; the key alone does not end it this tick.
        if (stopSprint.value) dropSprint(player)
        if (strike(player, target, maceSlot)) {
            heldTicks = 0
            arming = false
            if (notify.value) report(damage, player.fallDistance, smash)
            // The server ends the fall with the smash. Without this the client would swing again next tick for a weak
            // hit that resets the weapon's charge.
            if (smash) player.resetFallDistance()
        }
    }

    /**
     * Swings with the mace in hand for the hit alone. A swap and hit in one tick are judged with the previous weapon's
     * charge and damage plus the mace's fall bonus (attribute swapping). Returns whether the attack went out.
     */
    private fun strike(
        player: LocalPlayer,
        target: LivingEntity,
        maceSlot: Int,
    ): Boolean {
        var attacked = false
        striking = true
        val sent =
            try {
                when {
                    maceSlot == player.inventory.selectedSlot -> Interactions.attack(player, target)
                    swap.value == SWAP_SILENT -> InventoryManager.withServerSlot(maceSlot) { attacked = Interactions.attack(player, target) } && attacked
                    else -> InventoryManager.withSlot(maceSlot) { attacked = Interactions.attack(player, target) } && attacked
                }
            } finally {
                striking = false
            }

        if (sent) timer.reset()
        return sent
    }

    /** Whether this is the last tick the hit still lands. */
    private fun shouldStrikeNow(
        player: LocalPlayer,
        world: Level,
        target: LivingEntity,
        damage: Float,
    ): Boolean {
        if (heldTicks >= MAX_HOLD_TICKS) return true

        // Past eight blocks a block is worth a single point; it is not worth the risk.
        if (player.fallDistance >= holdUntil.value) return true

        if (DamageManager.willKill(target, damage)) return true

        val motion = player.deltaMovement
        if (motion.y >= 0.0) return false

        // Along the whole path, not straight down: a slanted fall meets a ledge or a slope sooner.
        if (!world.noCollision(player, player.boundingBox.move(motion.scale(LANDING_LOOKAHEAD)))) return true

        // Falling past the target costs the reach before it costs anything else: next tick, against where it will be.
        EntityTracker.predict(target, 1, predicted)
        val box = target.boundingBox.move(predicted[0] - target.x, predicted[1] - target.y, predicted[2] - target.z)
        return !reaches(player.position().add(motion), player.eyeHeight.toDouble(), box)
    }

    /** Ends a sprint on the server too, as KillAura does; under Grim's experimental checks a mid-tick command flags. */
    private fun dropSprint(player: LocalPlayer) {
        if (!player.isSprinting || AntiCheatConfig.experimental) return
        player.isSprinting = false

        @Suppress("CAST_NEVER_SUCCEEDS")
        val accessor = player as LocalPlayerAccessor
        if (!accessor.getWasSprinting()) return
        player.connection.send(ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.STOP_SPRINTING))
        accessor.setWasSprinting(false)
    }

    /** Jump, or throw yourself up with a wind charge, so there is a fall to cash in. */
    private fun setUpFall(
        player: LocalPlayer,
        target: LivingEntity,
    ) {
        if (setup.value == SETUP_OFF) return
        if (!player.onGround()) return
        if (!inReach(player, target)) return

        windCharge(player)
    }

    private fun windCharge(player: LocalPlayer) {
        if (!windTimer.passed(windDelay.value.toLong())) return

        val slot = InventoryManager.findHotbarSlot(Items.WIND_CHARGE)
        if (slot < 0) return

        // Straight down, so the charge lands under your feet and throws you up.
        RotationManager.submit(this, player.yRot, 90f, priority = ROTATION_PRIORITY, speed = rotationSpeed.value)

        val look = RotationManager.heldLook() ?: return
        if (look.y < WIND_PITCH) return

        val use = {
            mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
            Unit
        }
        if (swap.value == SWAP_SILENT) InventoryManager.withServerSlotUnlessHeld(slot, use) else InventoryManager.withSlot(slot, use)
        windTimer.reset()
    }

    /**
     * The look sent now is judged by the next tick's swing, so aim from where this tick's fall leaves the eye to where
     * the target will be.
     */
    private fun aim(
        player: LocalPlayer,
        target: LivingEntity,
    ) {
        val eye = player.position().add(player.deltaMovement).add(0.0, player.eyeHeight.toDouble(), 0.0)
        EntityTracker.predict(target, 1, predicted)
        val (yaw, pitch) = RotationUtil.rotationsTo(eye, Vec3(predicted[0], predicted[1] + target.bbHeight / 2.0, predicted[2]))
        RotationManager.submit(this, yaw, pitch, priority = ROTATION_PRIORITY, speed = rotationSpeed.value)
    }

    // ---- reach ----

    private fun inReach(
        player: LocalPlayer,
        target: LivingEntity,
    ): Boolean {
        // Where nothing may be hit through a wall (6b6t, NoCheatPlus), only a target in sight, as KillAura does.
        if (AntiCheatConfig.noWallActions && !Interactions.inSight(player, target)) return false
        return reaches(player.position(), player.eyeHeight.toDouble(), target.boundingBox)
    }

    /** Eye to the nearest point of the hitbox, which is the distance the server measures. */
    private fun reaches(
        feet: Vec3,
        eyeHeight: Double,
        box: AABB,
    ): Boolean {
        val eye = Vec3(feet.x, feet.y + eyeHeight, feet.z)

        val dx = maxOf(box.minX - eye.x, 0.0, eye.x - box.maxX)
        val dy = maxOf(box.minY - eye.y, 0.0, eye.y - box.maxY)
        val dz = maxOf(box.minZ - eye.z, 0.0, eye.z - box.maxZ)

        return dx * dx + dy * dy + dz * dz <= (range.value * range.value).toDouble()
    }

    // ---- damage ----

    /** What the swing is worth right now, after the target's armour. */
    private fun predictDamage(
        player: LocalPlayer,
        world: Level,
        target: LivingEntity,
        stack: ItemStack,
        charge: Float,
    ): Float {
        val fall = if (MaceItem.canSmashAttack(player)) player.fallDistance else 0.0

        // Player.baseDamageScaleFactor(), on the weapon in hand: the mace swapped in for the hit lends only its bonus.
        val scaled = player.getAttributeValue(Attributes.ATTACK_DAMAGE).toFloat() * (0.2f + charge * charge * 0.8f)
        val withBonus = scaled + fallBonus(fall) + densityBonus(world, stack, fall)

        val crit = charge > CRIT_CHARGE && wouldCrit(player)
        val raw = if (crit) withBonus * CRIT_MULTIPLIER else withBonus

        return DamageManager.meleeDamage(target, raw)
    }

    /** `canCriticalAttack`, minus the mobility check that is not reachable from here. */
    private fun wouldCrit(player: LocalPlayer): Boolean {
        if (player.fallDistance <= 0.0) return false
        if (player.onGround() || player.onClimbable() || player.isInWater) return false
        if (player.isPassenger) return false
        return !(player.isSprinting && !stopSprint.value)
    }

    /** `MaceItem.getAttackDamageBonus`, exactly. */
    private fun fallBonus(fall: Double): Float = when {
        fall <= 0.0 -> 0f
        fall <= FIRST_STEP -> (FIRST_RATE * fall).toFloat()
        fall <= SECOND_STEP -> (FIRST_TOTAL + SECOND_RATE * (fall - FIRST_STEP)).toFloat()
        else -> (SECOND_TOTAL + (fall - SECOND_STEP)).toFloat()
    }

    private fun densityBonus(
        world: Level,
        stack: ItemStack,
        fall: Double,
    ): Float {
        if (fall <= 0.0) return 0f
        return (DENSITY_PER_LEVEL * densityLevel(world, stack) * fall).toFloat()
    }

    private fun densityLevel(
        world: Level,
        stack: ItemStack,
    ): Int = runCatching {
        val registry = world.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
        val density = registry.get(Enchantments.DENSITY).orElse(null) ?: return 0
        EnchantmentHelper.getItemEnchantmentLevel(density, stack)
    }.getOrDefault(0)

    /** The hotbar slot holding a mace, preferring the one already in hand. */
    private fun maceSlot(player: LocalPlayer): Int {
        if (player.mainHandItem.item is MaceItem) return player.inventory.selectedSlot
        if (swap.value == SWAP_OFF) return NO_MACE
        return InventoryManager.findHotbarSlot { it.item is MaceItem }
    }

    private fun report(
        damage: Float,
        fall: Double,
        smash: Boolean,
    ) {
        val kind = if (smash) "smash" else "hit"
        CommandManager.chat("§5[AutoMace] §r$kind for §f${oneDecimal(damage)} §7after ${oneDecimal(fall.toFloat())} blocks")
    }

    private companion object {
        const val PAGE_TARGETS = "Targets"
        const val PAGE_ATTACK = "Attack"
        const val PAGE_SETUP = "Setup"

        val SWAPS = listOf("Off", "Silent", "Hotbar")
        const val SWAP_OFF = 0
        const val SWAP_SILENT = 1

        val SETUPS = listOf("Off", "Wind Charge")
        const val SETUP_OFF = 0
        const val SETUP_WIND = 1

        const val NO_MACE = -1
        const val ROTATION_PRIORITY = CombatPriority.MACE

        /** `Player.attack` tests the charge with a strict greater-than against this. */
        const val CRIT_CHARGE = 0.9f
        const val CRIT_MULTIPLIER = 1.5f

        /** Targeting measures to the entity position; the slack is filtered on the hitbox. */
        const val QUERY_MARGIN = 1.5f

        /** Pitch the server has to be holding before a wind charge goes at the floor. */
        const val WIND_PITCH = 88f

        /** A fall that never resolves — levitation, a slow-fall potion — still gets a swing. */
        const val MAX_HOLD_TICKS = 40

        /** Ticks of fall to leave in hand, so the hit lands while still airborne. */
        const val LANDING_LOOKAHEAD = 2.0

        // MaceItem.getAttackDamageBonus.
        const val FIRST_STEP = 3.0
        const val SECOND_STEP = 8.0
        const val FIRST_RATE = 4.0
        const val SECOND_RATE = 2.0
        const val FIRST_TOTAL = 12.0
        const val SECOND_TOTAL = 22.0
        const val DENSITY_PER_LEVEL = 0.5
    }
}
