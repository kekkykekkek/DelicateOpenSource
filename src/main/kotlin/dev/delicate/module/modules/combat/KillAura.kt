package dev.delicate.module.modules.combat

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.mixin.accessor.LivingEntityAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.GeometrySink
import dev.delicate.render.Render2D
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.render.effect.EntityMask
import dev.delicate.render.effect.SilhouetteRenderer
import dev.delicate.render.effect.SilhouetteStyle
import dev.delicate.util.ActionScheduler
import dev.delicate.util.ServerStats
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.entity.EntityTracker
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MoveKeys
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.tags.ItemTags
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.AttackRange
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

/** Hits whatever is in reach, on the tick the hit counts for most. */
class KillAura :
    Module(
        name = "KillAura",
        description = "Attacks entities in reach, timed to the weapon's full charge",
        category = Category.COMBAT,
    ) {
    val page = pages(PAGE_TARGETS, PAGE_ROTATE, PAGE_TIMING, PAGE_MISC, PAGE_RENDER)

    val range = float("Range", "Distance at which a target is picked up", 4.5f, 1f, 6f).on(page, PAGE_TARGETS)

    val wallsRange = float("Walls Range", "How far a target you cannot see may be", 3.5f, 0f, 6f).on(page, PAGE_TARGETS)

    // ---- targets ----
    private val players = bool("Players", "Attack players", true).on(page, PAGE_TARGETS)
    private val hostiles = bool("Hostiles", "Attack hostile mobs", false).on(page, PAGE_TARGETS)
    private val neutrals = bool("Neutrals", "Attack mobs that only fight back: endermen, piglins, wolves, bees", false).on(page, PAGE_TARGETS)
    private val passives = bool("Passives", "Attack animals and other passive mobs", false).on(page, PAGE_TARGETS)
    val fakePlayers = bool("Fake Players", "Also target Delicate FakePlayer entities", false).on(page, PAGE_TARGETS)
    private val ignoreNamed = bool("Ignore Named", "Leave mobs with a name tag alone", true).on(page, PAGE_TARGETS)
    private val ignoreTamed = bool("Ignore Tamed", "Leave tamed animals alone", true).on(page, PAGE_TARGETS)
    private val ignoreCreative = bool("Ignore Creative", "Skip players in creative mode, who cannot be hurt", true).on(page, PAGE_TARGETS)
    private val ignoreInvisible = bool("Ignore Invisible", "Skip invisible entities", false).on(page, PAGE_TARGETS)
    private val ignoreShields =
        bool("Ignore Shields", "Leave a player holding up a shield alone, unless Axe Swap has an axe to bring it down", false).on(page, PAGE_TARGETS)
    private val priority = enum("Priority", listOf("Distance", "Health", "Angle", "Smart"), 0, "Which target to pick. Smart: low health and close, whoever is fighting you first").on(page, PAGE_TARGETS)

    // ---- aim ----
    val rotate =
        enum(
            "Rotate",
            listOf("Free", "On Attack", "Lock", "Silent", "Strafe"),
            ROTATE_SILENT,
            "Free: never turns, hits what you aim at.\n" +
                "On Attack: turns for the hit, then gives your view back.\n" +
                "Lock: keeps your view on the target.\n" +
                "Silent: turns for the server only, your camera stays yours.\n" +
                "Strafe: Silent, and your keys move relative to the target. W in, S out, A/D around",
        ).on(page, PAGE_ROTATE)

    val fov =
        float("FOV", "How far off your crosshair a target may be. Smaller looks more legit", 360f, 10f, 360f).on(page, PAGE_ROTATE)

    val rotationSpeed =
        float("Rotate Speed", "Max degrees turned per tick. 180 snaps, lower turns smoother and flags less", 180f, 5f, 180f)
            .alias("RotateSpeed")
            .on(page, PAGE_ROTATE) { rotate.value != ROTATE_FREE }

    private val preAim =
        int("Pre Aim", "Ticks before the weapon is charged to start turning, so the hit lands on time", 2, 0, 5)
            .on(page, PAGE_ROTATE) { rotate.value == ROTATE_ON_ATTACK }

    // ---- timing ----
    private val timing =
        enum(
            "Timing",
            listOf("Cooldown", "TPS Sync"),
            TIMING_COOLDOWN,
            "Cooldown: hit when the weapon recharges. TPS Sync: also wait for a lagging server's slower clock. " +
                "Swords and axes always wait for 90%, below that crits and sweeps fail",
        ).on(page, PAGE_TIMING)
    private val charge =
        float("Charge", "Weapon charge needed to hit, 1 is full. Swords and axes never go below 0.9", 1f, 0.5f, 1f)
            .on(page, PAGE_TIMING)

    // ---- weapon ----
    private val weaponOnly = bool("Weapon Only", "Only attack while holding a sword, axe, mace, trident or spear", false).on(page, PAGE_MISC)
    private val autoWeapon =
        bool(
            "Auto Weapon",
            "Switch to the hotbar weapon with the most damage a second (damage and Sharpness times attack speed) when a target is found, and hold it",
            false,
        ).on(page, PAGE_MISC)
    val axeSwap = bool("Axe Swap", "Switch to an axe when the target raises a shield", true).alias("AxeSwap").on(page, PAGE_MISC)
    private val spearReach =
        bool(
            "Spear Reach",
            "A target past your weapon's reach but within a spear's (4.5 blocks) is jabbed by swapping to a hotbar spear for that one hit: " +
                "your weapon's damage at the spear's reach. Spears with Lunge are skipped; set Range to 4.5",
            false,
        ).on(page, PAGE_MISC)

    // ---- pauses ----
    private val pauseUsing = bool("Pause Using", "Hold off while you eat, drink or draw a bow", false).on(page, PAGE_MISC)
    private val pauseMining = bool("Pause Mining", "Hold off while you are breaking a block", true).on(page, PAGE_MISC)
    private val pauseOnLag =
        bool("Pause On Lag", "Hold off while the server has stopped ticking, so hits are not spent on a frozen world", true).on(page, PAGE_MISC)
    private val lagbackPause =
        int(
            "Lagback Pause",
            "Milliseconds to hold off after the server moves you back, while you and it disagree on where you are; 0 never holds",
            350,
            0,
            2000,
        ).on(page, PAGE_MISC)
    private val disableOnDeath = bool("Disable On Death", "Switch off when you die", true).on(page, PAGE_MISC)

    private val render = enum("Render", RENDERS, RENDER_RING, "How the target is marked: a sliding ring, a shader glow, or a box").on(page, PAGE_RENDER)
    private val renderColor = color("Color", default = ModColor(255, 90, 160, 255)).on(page, PAGE_RENDER) { render.value != RENDER_OFF }
    private val ringSpeed = float("Ring Speed", "Trips up and down the target per second", 0.7f, 0.1f, 3f).on(page, PAGE_RENDER) { render.value == RENDER_RING }
    private val ringRadius = float("Ring Radius", "Ring size as a share of the target's width", 0.85f, 0.4f, 2f).on(page, PAGE_RENDER) { render.value == RENDER_RING }
    private val ringWidth = float("Ring Width", "Width of the ring's line, in pixels", 2f, 0.5f, 6f).on(page, PAGE_RENDER) { render.value == RENDER_RING }
    private val trail = float("Trail", "Height of the fading trail behind the ring, in blocks", 0.45f, 0f, 1.5f).on(page, PAGE_RENDER) { render.value == RENDER_RING }
    private val glowRadius =
        float("Glow Radius", "How far the shader glow reaches, in pixels", 10f, 1f, SilhouetteRenderer.MAX_RADIUS.toFloat()).on(page, PAGE_RENDER) {
            render.value == RENDER_SHADER
        }
    private val fillOpacity = int("Fill Opacity", "How strongly the shader tints the target", 50, 0, 255).on(page, PAGE_RENDER) { render.value == RENDER_SHADER }

    private val shaderStyle = SilhouetteStyle()

    private var shownTarget: LivingEntity? = null
    private var shownStrength = 0f
    private var lastRenderNanos = 0L

    private var currentTarget: LivingEntity? = null
    private var lastSwap = 0L

    /** The tick a hit last waited for the weapon to be back in the server's hand ([InventoryManager.heldAtTickEnd]), and ticks in a row. */
    private var toolWaitTick = Int.MIN_VALUE / 2
    private var toolWaits = 0

    /** Ticks in a row the Priority pick could be hit, while a fallback was being hit instead. */
    private var pickHittableTicks = 0
    private val candidates = ArrayList<LivingEntity>()

    /** Ticks the aim leads both the target and our own move by: a hit is judged against a look sent before it. */
    private var aimLead = AIM_LEAD
    private val predicted = DoubleArray(3)

    override fun onEnable() {
        registerRender()

        onEvent<MovementInputEvent> { event -> strafe(event) }

        onEvent<TickEvent> { event ->
            val mc = event.mc
            val player = mc.player ?: return@onEvent
            val gameMode = mc.gameMode ?: return@onEvent

            if (player.isDeadOrDying) {
                clearTarget()
                if (disableOnDeath.value) disable()
                return@onEvent
            }

            val target =
                pickTarget(
                    player,
                    TargetManager.Filter(
                        range = range.value,
                        players = players.value,
                        hostile = hostiles.value,
                        passive = passives.value,
                        neutral = neutrals.value,
                        fakePlayers = fakePlayers.value,
                        fov = fov.value,
                        sort = TargetManager.Sort.entries[priority.value],
                        ignoreNamed = ignoreNamed.value,
                        ignoreTamed = ignoreTamed.value,
                        ignoreCreative = ignoreCreative.value,
                        ignoreInvisible = ignoreInvisible.value,
                        wallsRange = wallsRange.value,
                        ignoreBlocking = ignoreShields.value && !(axeSwap.value && axeSlot() != -1),
                    ),
                )

            if (target == null) {
                clearTarget()
                return@onEvent
            }

            currentTarget = target
            CombatManager.update(target)

            pickWeapon(player, target)

            val paused =
                (pauseUsing.value && player.isUsingItem) ||
                    (pauseMining.value && gameMode.isDestroying) ||
                    laggedBack() ||
                    serverFrozen() ||
                    (weaponOnly.value && !isWeapon(player.mainHandItem))

            // Criticals' Jump hops ahead of the charge so the fall is under way in time. Not while another module holds
            // the aim, as KillAura cannot swing then.
            val aimFree = rotate.value == ROTATE_FREE || !RotationManager.isOutranked(this)
            if (!paused && aimFree && inReach(player, target)) ModuleManager.get<Criticals>()?.swingIn(player, ticksUntilReady(player))

            if (paused || !ready(player) || !inReach(player, target)) {
                // On Attack starts turning a little early, so the aim has landed by the tick the weapon is charged.
                val early = rotate.value == ROTATE_ON_ATTACK && !paused && inReach(player, target) && ticksUntilReady(player) <= preAim.value
                // Silent stays on the target between hits, so the server sees one steady look and the next hit needs no turn.
                val tracking = silentAim() && !paused
                if (rotate.value == ROTATE_LOCK || early || tracking) aimAt(player, target) else RotationManager.withdraw(this)
                return@onEvent
            }

            aimAt(player, target)

            if (ActionScheduler.hasPending(this)) return@onEvent

            ActionScheduler.submit(this) {
                if (rotate.value != ROTATE_FREE && !RotationManager.isSettled(this)) return@submit

                val self = mc.player ?: return@submit

                // The charge can have restarted since this tick's choice, as for a dig's punch at the tick's end.
                if (!ready(self)) return@submit
                // The server judges the hit with the item held at its last tick, so the hit waits while another
                // module's tool is still there. TOOL_WAIT_TICKS at most, so a tool kept for good doesn't stop every
                // hit.
                val heldBefore = InventoryManager.heldAtTickEnd()
                if (heldBefore >= 0 && heldBefore != self.inventory.selectedSlot) {
                    toolWaits = if (toolWaitTick == self.tickCount - 1) toolWaits + 1 else 1
                    toolWaitTick = self.tickCount
                    if (toolWaits <= TOOL_WAIT_TICKS) return@submit
                }
                if (!target.isAlive) return@submit
                if (laggedBack()) return@submit
                if (!inReach(self, target)) return@submit
                val spearSlot = reachSpear(self, target)
                if (spearSlot < 0 && !Interactions.canHit(self, target)) return@submit

                val hit = if (spearSlot >= 0) Interactions.swapJab(self, target, spearSlot) else Interactions.attack(self, target)
                if (!hit) return@submit

                if (rotate.value == ROTATE_ON_ATTACK) RotationManager.withdraw(this)
            }
        }
    }

    private fun registerRender() {
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            val target = fadeTarget() ?: return@onEvent
            if (render.value == RENDER_SHADER) return@onEvent
            val partial = mc.deltaTracker.getGameTimeDeltaPartialTick(true)
            val position = target.getPosition(partial)
            when (render.value) {
                RENDER_RING -> event.ctx.draw { drawRing(this, target, position) }

                RENDER_BOX -> {
                    val box = target.boundingBox.move(position.subtract(target.position()))
                    val colour = colorAt()
                    event.ctx.draw { BoxStyle.draw(this, box, colour and 0xFFFFFF, (colour ushr 24) / 255f * shownStrength) }
                }
            }
        }
    }

    private fun fadeTarget(): LivingEntity? {
        val now = System.nanoTime()
        val dt = if (lastRenderNanos == 0L) 0f else ((now - lastRenderNanos) / 1.0e9f).coerceAtMost(0.1f)
        lastRenderNanos = now

        val wanted = currentTarget.takeIf { render.value != RENDER_OFF && it?.isAlive == true }
        if (wanted != null && wanted === shownTarget) {
            shownStrength = (shownStrength + dt / FADE_SECONDS).coerceAtMost(1f)
        } else {
            shownStrength -= dt / FADE_SECONDS
            if (shownStrength <= 0f || shownTarget?.isAlive != true) {
                shownTarget = wanted
                shownStrength = 0f
            }
        }
        return shownTarget.takeIf { shownStrength > 0f }
    }

    private fun drawRing(
        scope: GeometrySink,
        target: LivingEntity,
        position: Vec3,
    ) {
        val time = System.nanoTime() / 1.0e9
        val height = target.bbHeight.toDouble()
        val radius = target.bbWidth * ringRadius.value.toDouble()

        // Eased bounce from feet to head and back; the trail hangs on the side the ring came from.
        val phase = time * ringSpeed.value * PI
        val y = position.y + height * (0.5 - 0.5 * cos(phase))
        val direction = if (sin(phase) >= 0.0) -1.0 else 1.0
        val trailHeight = trail.value * (0.35 + 0.65 * abs(sin(phase)))
        val trailY = y + direction * trailHeight

        val alpha = shownStrength
        for (i in 0 until RING_SEGMENTS) {
            val a0 = i * TAU / RING_SEGMENTS
            val a1 = (i + 1) * TAU / RING_SEGMENTS
            val x0 = position.x + cos(a0) * radius
            val z0 = position.z + sin(a0) * radius
            val x1 = position.x + cos(a1) * radius
            val z1 = position.z + sin(a1) * radius
            val c0 = Render2D.scaleAlpha(colorAt(), alpha)
            val c1 = Render2D.scaleAlpha(colorAt(), alpha)

            if (trailHeight > 0.01) {
                scope.quad(
                    x0, y, z0, Render2D.scaleAlpha(c0, TRAIL_ALPHA),
                    x1, y, z1, Render2D.scaleAlpha(c1, TRAIL_ALPHA),
                    x1, trailY, z1, c1 and 0xFFFFFF,
                    x0, trailY, z0, c0 and 0xFFFFFF,
                )
            }
            scope.line(x0, y, z0, c0, x1, y, z1, c1, ringWidth.value)
        }
    }

    private fun colorAt(): Int = renderColor.value.let { (it.a shl 24) or it.rgb }

    /** Whether it has a target in reach: the server must hold the weapon through its ticks for the hit (SpeedMine's armed tool waits). */
    fun hasTarget(): Boolean = enabled && currentTarget != null

    fun targetMaskColor(entity: Entity): Int? {
        if (!enabled || render.value != RENDER_SHADER || entity !== shownTarget || shownStrength <= 0f) return null
        return colorAt() or (0xFF shl 24)
    }

    fun compositeTarget() {
        if (!enabled || render.value != RENDER_SHADER) return
        val style = shaderStyle
        style.fill = SilhouetteStyle.Fill.FLAT
        style.fillAlpha = fillOpacity.value / 255f * shownStrength
        style.outlineWidth = 1.5f
        style.outlineAlpha = shownStrength
        style.glowRadius = glowRadius.value
        style.glowStrength = 0.8f * shownStrength
        style.innerRadius = 4f
        style.innerStrength = 0.5f * shownStrength
        style.colorMode = SilhouetteStyle.ColorMode.STATIC
        style.visibleOnly = false
        SilhouetteRenderer.composite(style, EntityMask.TARGET)
    }

    /**
     * Inside Lagback Pause after a setback: until the client has taken the correction, hits from the old spot flag
     * reach checks.
     */
    private fun laggedBack(): Boolean {
        val pause = lagbackPause.value
        return pause > 0 && System.currentTimeMillis() - NetworkModel.lastCorrectionMs < pause
    }

    /** The server has not ticked for a while: a hit now would be judged against a world that has moved on. */
    private fun serverFrozen(): Boolean = pauseOnLag.value && ServerStats.hasData && ServerStats.secondsSinceLastTick > LAG_SECONDS

    private fun axeSlot(): Int = InventoryManager.findHotbarSlot { it.`is`(ItemTags.AXES) }

    /** Ticks until [ready] passes; 0 or less when it already does. */
    private fun ticksUntilReady(player: Player): Int = max(ticksByTiming(player), ticksUntilFullHit(player))

    /** Ticks until the chosen clock alone allows a hit. */
    private fun ticksByTiming(player: Player): Int {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val ticker = (player as LivingEntityAccessor).delicateAttackStrengthTicker()
        val tps = if (timing.value == TIMING_TPS_SYNC && ServerStats.hasData) ServerStats.tps.coerceIn(1f, 20f) else 20f
        val needed = (charge.value * player.currentItemAttackStrengthDelay - 0.5f) * 20f / tps
        return ceil(needed - ticker).toInt()
    }

    override fun onDisable() {
        clearTarget()
        ActionScheduler.cancel(this)
    }

    private fun clearTarget() {
        pickHittableTicks = 0
        currentTarget = null
        InventoryManager.releaseSlot(this)
        RotationManager.withdraw(this)
    }

    /**
     * The target by Priority, unless only another can be hit right now. A fallback stays until the pick has been
     * hittable for a moment, to avoid flicking back and forth.
     */
    private fun pickTarget(
        player: LocalPlayer,
        filter: TargetManager.Filter,
    ): LivingEntity? {
        val pick = TargetManager.query(filter, current = currentTarget, stickyMargin = TARGET_STICKINESS) ?: return null
        val pickHittable = hittable(player, pick)
        pickHittableTicks = if (pickHittable) pickHittableTicks + 1 else 0
        val fallback = currentTarget?.takeIf { it !== pick && it.isAlive && TargetManager.accepts(it, filter) && hittable(player, it) }
        if (fallback != null && pickHittableTicks < SWITCH_BACK_TICKS) return fallback
        if (pickHittable) return pick
        TargetManager.queryAll(filter, candidates)
        return candidates.filter { it !== pick && hittable(player, it) }.minByOrNull { rank(player, it) } ?: pick
    }

    /** In reach, and in Free, which never turns to aim, under the crosshair already. */
    private fun hittable(
        player: LocalPlayer,
        target: LivingEntity,
    ): Boolean = inReach(player, target) && (rotate.value != ROTATE_FREE || Interactions.canHit(player, target))

    /** Priority's order among targets that can be hit: nearest, lowest health, or nearest the crosshair. */
    private fun rank(
        player: Player,
        target: LivingEntity,
    ): Double = when (priority.value) {
        1 -> (target.health + target.absorptionAmount).toDouble()
        2 -> abs(Mth.wrapDegrees(player.yRot - RotationUtil.yawTo(player.x, player.z, target.x, target.z))).toDouble()
        3 -> TargetManager.smartScore(player, target)
        else -> player.distanceToSqr(target)
    }

    /** Whether the weapon has recharged enough, by the chosen clock and past [ticksUntilFullHit]. */
    private fun ready(player: Player): Boolean = ticksUntilReady(player) <= 0

    /**
     * Ticks until the held sword or axe passes vanilla's 0.9 charge; 0 when it has or something else is held. Below
     * that a swing can neither crit nor sweep.
     */
    private fun ticksUntilFullHit(player: Player): Int {
        val held = player.mainHandItem
        if (!held.`is`(ItemTags.SWORDS) && !held.`is`(ItemTags.AXES)) return 0

        @Suppress("CAST_NEVER_SUCCEEDS")
        val ticker = (player as LivingEntityAccessor).delicateAttackStrengthTicker()
        val needed = FULL_HIT_CHARGE * player.currentItemAttackStrengthDelay - 0.5f
        return if (ticker > needed) 0 else floor(needed - ticker).toInt() + 1
    }

    private fun aimAt(
        player: Player,
        target: LivingEntity,
    ) {
        val mode = rotate.value
        if (mode == ROTATE_FREE) {
            RotationManager.withdraw(this)
            return
        }

        // From where our eye will be to the middle of where they will be, when the look this aims is judged.
        val lead = aimLead
        val eye = player.position().add(player.deltaMovement.scale(lead.toDouble())).add(0.0, player.eyeHeight.toDouble(), 0.0)
        EntityTracker.predict(target, lead, predicted)
        val (yaw, pitch) = RotationUtil.rotationsTo(eye, aimPoint(player, eye, target))

        val silent = silentAim()
        RotationManager.submit(
            this,
            yaw,
            pitch,
            priority = ROTATION_PRIORITY,
            speed = rotationSpeed.value,
            silent = silent,
            restore = mode == ROTATE_ON_ATTACK,
        )
    }

    private fun aimPoint(
        player: Player,
        eye: Vec3,
        target: LivingEntity,
    ): Vec3 {
        val halfWidth = target.bbWidth / 2.0 - AIM_INSET
        val minY = predicted[1] + AIM_INSET
        val maxY = predicted[1] + target.bbHeight - AIM_INSET
        val middle = Vec3(predicted[0], predicted[1] + target.bbHeight / 2.0, predicted[2])
        val t = player.tickCount.toDouble()
        val drift = if (silentAim()) 1.0 else 0.0
        val nearest =
            Vec3(
                (eye.x + drift * DRIFT_WIDTH * sin(t * 0.13)).coerceIn(predicted[0] - halfWidth, predicted[0] + halfWidth),
                (eye.y + drift * DRIFT_HEIGHT * sin(t * 0.07 + 1.3)).coerceIn(minY, maxY),
                (eye.z + drift * DRIFT_WIDTH * cos(t * 0.11)).coerceIn(predicted[2] - halfWidth, predicted[2] + halfWidth),
            )
        return listOf(nearest, middle, Vec3(middle.x, maxY, middle.z), Vec3(middle.x, minY, middle.z))
            .firstOrNull { visible(player, eye, it) } ?: middle
    }

    private fun visible(
        player: Player,
        eye: Vec3,
        point: Vec3,
    ): Boolean = player.level().clip(ClipContext(eye, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)).type == HitResult.Type.MISS

    private fun silentAim(): Boolean = rotate.value == ROTATE_SILENT || rotate.value == ROTATE_STRAFE

    private fun strafe(event: MovementInputEvent) {
        if (rotate.value != ROTATE_STRAFE || !event.hasInput) return
        val player = mc.player ?: return
        val target = currentTarget ?: return
        if (player.distanceToSqr(target) < 1.0e-4) return
        val rad = Math.toRadians(RotationUtil.yawTo(player.x, player.z, target.x, target.z).toDouble())
        val f = event.forward.toDouble()
        val side = event.sideways.toDouble()
        val dir = Vec3(side * cos(rad) - f * sin(rad), 0.0, f * cos(rad) + side * sin(rad))
        val (forward, sideways) = MoveKeys.toward(RotationManager.cameraYaw(player), dir)
        event.forward = forward
        event.sideways = sideways
    }

    private fun inReach(
        player: Player,
        target: LivingEntity,
    ): Boolean {
        // Where nothing may be hit through a wall (6b6t, NoCheatPlus) the wall range is 0, as AutoCrystal's is.
        val walls = if (AntiCheatConfig.noWallActions) 0f else wallsRange.value
        if (player.distanceToSqr(target) > walls * walls && !Interactions.inSight(player, target)) return false
        // A spear's jab has its own reach (2 to 4.5 blocks), held or, with Spear Reach, waiting in the hotbar.
        if (spearRange(player)?.isInRange(player, target.boundingBox, 0.0) == true) return true
        return player.isWithinEntityInteractionRange(target, 0.0)
    }

    /** Spear Reach: the hotbar spear that would reach [target] when the held weapon can't, or -1. */
    private fun reachSpear(
        player: LocalPlayer,
        target: LivingEntity,
    ): Int {
        if (!spearReach.value || player.mainHandItem.has(DataComponents.PIERCING_WEAPON)) return -1
        if (Interactions.canHit(player, target) && player.isWithinEntityInteractionRange(target, 0.0)) return -1
        val slot = Interactions.plainSpearSlot(player)
        if (slot < 0 || !Interactions.spearMeets(player, player.inventory.getItem(slot), target)) return -1
        return slot
    }

    /** The reach of the spear a hit would use: the one in hand, or the hotbar one Spear Reach would swap to. */
    private fun spearRange(player: Player): AttackRange? {
        player.mainHandItem.get(DataComponents.ATTACK_RANGE)?.let { return it }
        if (!spearReach.value || player !is LocalPlayer) return null
        val slot = Interactions.plainSpearSlot(player)
        return if (slot < 0) null else player.inventory.getItem(slot).get(DataComponents.ATTACK_RANGE)
    }

    /** An axe against a raised shield first, then the strongest weapon if asked. */
    private fun pickWeapon(
        player: Player,
        target: LivingEntity,
    ) {
        if (axeSwap.value && target is Player && target.isBlocking) {
            val now = System.currentTimeMillis()
            if (now - lastSwap <= 150) return
            val axeSlot = axeSlot()
            if (axeSlot != -1) {
                InventoryManager.requestSlot(this, axeSlot, SLOT_PRIORITY)
                lastSwap = now
                return
            }
        }

        if (!autoWeapon.value) {
            InventoryManager.releaseSlot(this)
            return
        }
        val best = bestWeaponSlot(player)
        if (best == -1) InventoryManager.releaseSlot(this) else InventoryManager.requestSlot(this, best, SLOT_PRIORITY)
    }

    private fun bestWeaponSlot(player: Player): Int {
        var bestSlot = -1
        var bestScore = 0.0
        for (i in 0..8) {
            val stack = player.inventory.getItem(i)
            if (!isWeapon(stack)) continue
            val score = weaponScore(player, stack)
            if (score > bestScore) {
                bestScore = score
                bestSlot = i
            }
        }
        return bestSlot
    }

    /** Damage per second at full charge: (attack damage + Sharpness) x attack speed. */
    private fun weaponScore(
        player: Player,
        stack: ItemStack,
    ): Double {
        val modifiers = stack.get(DataComponents.ATTRIBUTE_MODIFIERS) ?: return 0.0
        val damage = modifiers.compute(Attributes.ATTACK_DAMAGE, BASE_DAMAGE, EquipmentSlot.MAINHAND) + sharpnessBonus(player, stack)
        return damage * modifiers.compute(Attributes.ATTACK_SPEED, BASE_ATTACK_SPEED, EquipmentSlot.MAINHAND)
    }

    /** Sharpness adds 1 at level I and half a point a level after. */
    private fun sharpnessBonus(
        player: Player,
        stack: ItemStack,
    ): Double {
        val sharpness = player.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).get(Enchantments.SHARPNESS).orElse(null) ?: return 0.0
        val level = EnchantmentHelper.getItemEnchantmentLevel(sharpness, stack)
        return if (level > 0) 0.5 * level + 0.5 else 0.0
    }

    private fun isWeapon(stack: ItemStack): Boolean = stack.`is`(ItemTags.SWORDS) ||
        stack.`is`(ItemTags.AXES) ||
        stack.`is`(ItemTags.SPEARS) ||
        stack.`is`(Items.MACE) ||
        stack.`is`(Items.TRIDENT)

    private companion object {
        const val PAGE_TARGETS = "Targets"
        const val PAGE_ROTATE = "Rotate"
        const val PAGE_TIMING = "Timing"
        const val PAGE_MISC = "Misc"
        const val PAGE_RENDER = "Render"

        const val TIMING_COOLDOWN = 0
        const val TIMING_TPS_SYNC = 1

        const val ROTATE_FREE = 0
        const val ROTATE_ON_ATTACK = 1
        const val ROTATE_LOCK = 2
        const val ROTATE_SILENT = 3
        const val ROTATE_STRAFE = 4

        val RENDERS = listOf("Off", "Ring", "Shader", "Box")
        const val RENDER_OFF = 0
        const val RENDER_RING = 1
        const val RENDER_SHADER = 2
        const val RENDER_BOX = 3

        const val FADE_SECONDS = 0.18f
        const val RING_SEGMENTS = 48
        const val TRAIL_ALPHA = 0.8f
        const val TAU = PI * 2.0

        const val SLOT_PRIORITY = 10
        const val ROTATION_PRIORITY = CombatPriority.AURA
        const val TARGET_STICKINESS = 1.5
        const val LAG_SECONDS = 1.5f

        /** Ticks the Priority pick must stay hittable before a fallback target is dropped for it. */
        const val SWITCH_BACK_TICKS = 3

        /** Ticks in a row a hit waits for the weapon to be back in the server's hand: SpeedMine's tool comes in 3 before its finish. */
        const val TOOL_WAIT_TICKS = 5
        const val AIM_LEAD = 1

        const val AIM_INSET = 0.1

        const val DRIFT_WIDTH = 0.25
        const val DRIFT_HEIGHT = 0.5

        /** Vanilla's charge for a full hit: past it a swing can crit, sweep and knock back. */
        const val FULL_HIT_CHARGE = 0.9f

        /** A player's own attack damage and attack speed before the weapon's modifiers. */
        const val BASE_DAMAGE = 1.0
        const val BASE_ATTACK_SPEED = 4.0
    }
}
