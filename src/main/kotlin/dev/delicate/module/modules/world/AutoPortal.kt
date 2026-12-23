package dev.delicate.module.modules.world

import dev.delicate.event.ResetReason
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.DrawScope
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.ActionScheduler
import dev.delicate.util.input.Keys
import dev.delicate.util.player.AirClick
import dev.delicate.util.player.AirTrial
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.MiningDriver
import dev.delicate.util.player.MovementFix
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.world.portal.PortalBuilder
import dev.delicate.util.world.portal.PortalHost
import dev.delicate.util.world.portal.PortalHotbar
import dev.delicate.util.world.portal.PortalHotbar.Companion.OFFHAND
import dev.delicate.util.world.portal.PortalJob
import dev.delicate.util.world.portal.PortalPlan
import dev.delicate.util.world.portal.PortalReach
import dev.delicate.util.world.portal.PortalSettings
import dev.delicate.util.world.portal.PortalSettings.Companion.AXIS_X
import dev.delicate.util.world.portal.PortalSettings.Companion.AXIS_Z
import dev.delicate.util.world.portal.PortalSettings.Companion.MODE_PACKET
import dev.delicate.util.world.portal.PortalSite
import dev.delicate.util.world.portal.PortalSupplies
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.tags.BlockTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.BlockItem
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin

/** Builds a Nether portal in front of you and lights it. */
class AutoPortal :
    Module(
        name = "AutoPortal",
        description = "Builds an obsidian portal frame in front of you and lights it",
        category = Category.WORLD,
        key = Keys.UNKNOWN,
    ) {
    val cfg = PortalSettings(this)

    private val driver = MiningDriver(this)

    /** The build under way. */
    private var job = PortalJob()

    /** What this server makes of blocks clicked into mid-air. */
    private val airTrial = AirTrial()

    /** The job, messages, digging and placing, as the helpers reach them. */
    private val host =
        object : PortalHost {
            override val job: PortalJob get() = this@AutoPortal.job

            override fun waitFor(reason: String) = this@AutoPortal.waitFor(reason)

            override fun windDown(message: String) = this@AutoPortal.windDown(message)

            override fun stop(message: String) = this@AutoPortal.stop(message)

            override fun mine(
                level: Level,
                player: LocalPlayer,
                pos: BlockPos,
            ) = this@AutoPortal.mine(level, player, pos)

            override fun stopDigging() = this@AutoPortal.stopDigging()

            override fun place(
                target: PlacementTarget,
                slot: Int?,
                remember: Boolean,
                mode: PlaceMode?,
                then: (() -> Unit)?,
            ) = this@AutoPortal.place(target, slot, remember, mode ?: placeModeFor(), then)
        }

    private val hotbar = PortalHotbar(cfg, host)
    private val builder = PortalBuilder(this, cfg, host, hotbar, airTrial, ROTATION_PRIORITY)

    override val info: String?
        get() = job.stage.ifEmpty { null }

    override fun onEnable() {
        forget()
        driver.reset()
        driver.rotationPriority = ROTATION_PRIORITY
        driver.slotPriority = SLOT_PRIORITY
        driver.stableFace = true

        val player = mc.player
        val level = mc.level
        if (player != null && level != null) {
            job.plan = start(level, player)
            job.level = level
            job.player = player
        }

        onEvent<PreTickEvent> { event -> onTick(event) }
        onEvent<MovementInputEvent> { event -> onInput(event) }
        onEvent<RenderWorldEvent> { event -> onRender(event) }
    }

    override fun onDisable() {
        driver.stop()
        forget()
    }

    override fun onReset(reason: ResetReason) {
        // The next server hasn't said yet whether it takes blocks in mid-air.
        if (reason == ResetReason.DISCONNECT) airTrial.forgetServer()

        // The plan belongs to the world it was made in, and going through the portal is the end of the job.
        if (enabled) disable() else forget()
    }

    private fun forget() {
        job = PortalJob()
        airTrial.forgetCells()
    }

    /** Picks the spot and checks the obsidian. Null, with the reason said in chat, when it can't start. */
    private fun start(
        level: Level,
        player: LocalPlayer,
    ): PortalPlan? {
        if (player.isSpectator || !player.abilities.mayBuild) {
            say("You can't build here.")
            return null
        }

        val why = arrayOfNulls<String>(1)
        val chosen = choose(level, player, why)
        if (chosen == null) {
            say(why[0] ?: "There's no room for a portal here.")
            return null
        }

        val needed = chosen.frame.count { !level.getBlockState(it).`is`(Blocks.OBSIDIAN) }
        val have = PortalSupplies.count(player, PortalSupplies::isObsidian)
        if (!player.hasInfiniteMaterials() && have < needed) {
            say("It needs $needed obsidian and you have $have.")
            return null
        }

        val corner = chosen.base
        say("Building a ${chosen.inner}×${chosen.tall} portal at ${corner.x}, ${corner.y}, ${corner.z} with $needed obsidian.")

        if (cfg.light.value && PortalSupplies.count(player, hotbar::isIgniter) == 0) {
            say("You have nothing to light it with, so it will only build the frame.")
        }
        if (level.dimension() == Level.END) say("Portals don't normally open in the End, but it will build the frame and try.")
        return chosen
    }

    private fun onTick(event: PreTickEvent) {
        val player = event.mc.player ?: return
        val level = event.mc.level ?: return

        job.holdStill = false
        job.jumpNow = false
        job.walkTarget = null
        job.waitReason = null
        if (job.placeCooldown > 0) job.placeCooldown--

        val plan = job.plan
        if (plan == null || job.handingBack) {
            // It couldn't start and said why, or the job is done and the camera is on its way back.
            disable()
            return
        }

        // Respawned, reconnected or through the portal: the plan belongs to the old world, so end quietly rather than
        // report you too far away.
        if (level !== job.level || player !== job.player) {
            disable()
            return
        }

        if (!player.isAlive || player.isSpectator) return

        // An open container has its own slots, and a click in the world would close it.
        if (player.containerMenu !== player.inventoryMenu) return

        if (cfg.pauseOnUse.value && player.isUsingItem && job.climbCell == null) {
            driver.idle()
            return
        }

        if (player.distanceToSqr(plan.centre) > LEASH_SQ) {
            if (cfg.autoDisable.value) {
                stop("You moved away from the portal, so it stopped.")
            } else {
                stopDigging()
                job.stage = "Too far"
            }
            return
        }

        driver.rotationSpeed = cfg.rotationSpeed.value
        driver.autoTool = cfg.autoTool.value

        work(level, player, plan)
        if (enabled && !job.handingBack) sayWhenStuck()
    }

    private fun work(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
    ) {
        job.stage = ""
        airTrial.judge(level, player) { say("The server won't take blocks placed in mid-air, so it's building against other blocks instead.") }

        if (PortalSite.portalOpen(level, plan)) {
            finishUp(level, player, plan)
            return
        }

        // Never strand you on the tower: it comes down even when Clean Up is off.
        if (job.windingDown) {
            if (!tidy(level, player, towerOnly = !cfg.cleanUp.value)) finish()
            return
        }

        if (job.lit) {
            // Something put it out while it kept watch.
            job.lit = false
            job.lightsSent = 0
            job.lightWait = 0
            job.walkTicks = 0
            job.portalTicks = 0
            say("The portal went out, rebuilding it.")
        }

        // Mid-jump, the climb step comes first.
        if (job.climbCell != null) {
            builder.climbStep(level, player, plan)
            return
        }

        if (builder.clearWay(level, player, plan)) return
        if (builder.build(level, player, plan)) return
        ignite(level, player, plan)
    }

    private fun ignite(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
    ) {
        // Only once the frame is whole and the inside open. Until then the other steps say what they wait on.
        if (plan.frame.any { !level.getBlockState(it).`is`(Blocks.OBSIDIAN) }) return
        if (plan.interior.any { !PortalSite.isOpen(level.getBlockState(it)) }) return

        // Hear back about a block sent into mid-air first: fire lit around one the server takes back opens nothing.
        if (airTrial.onTrial()) return

        if (!cfg.light.value) {
            if (cfg.autoDisable.value) {
                windDown("Frame built.")
            } else if (!tidy(level, player, towerOnly = !cfg.cleanUp.value)) {
                job.stage = "Built"
                handBackView()
            }
            return
        }

        job.stage = "Lighting"

        if (job.lightWait > 0) {
            if (--job.lightWait == 0) judgeLight(level, plan)
            return
        }

        if (job.placeCooldown > 0 || ActionScheduler.hasPending(this)) return

        val empty = plan.floor.filter { level.getBlockState(it).isAir }
        if (empty.isEmpty()) {
            // Fire that was there before the frame closed never opens it: put it out and light it fresh.
            val fire = plan.floor.firstOrNull { BlockBreaker.canBreak(level, player, it) }
            if (fire != null) {
                mine(level, player, fire)
            } else {
                waitFor("Move closer to light the portal.")
            }
            return
        }

        stopDigging()

        val slot = hotbar.igniterSlot(player)

        // Just after a Swap click the held slot and the offhand can show each other's items for a moment, so an igniter
        // seen there may really be obsidian.
        if (hotbar.handsUnsettled(player) && (slot == null || slot == OFFHAND || slot == player.inventory.selectedSlot)) return

        if (slot == null) {
            if (PortalSupplies.count(player, hotbar::isIgniter) == 0) {
                windDown("The frame is built, but there's nothing to light it with.")
            } else {
                hotbar.fetch(player, hotbar::isIgniter, "flint and steel or a fire charge")
            }
            return
        }

        val target = PortalReach.fireTarget(level, player, plan, empty, cfg.raytrace.value)
        if (target == null) {
            // Throwaway blocks in front of the doorway can hide the bottom of the frame: dig those out first.
            if (tidy(level, player, towerOnly = false, looseOnly = true)) return

            // Up on the tower the bottom can be out of reach: come down and light it from the ground.
            if (job.tower.isNotEmpty() && tidy(level, player, towerOnly = true)) return

            waitFor("Move closer, or to where you can see the bottom of the frame, to light it.")
            return
        }

        job.turnedHead = false
        BlockPlacer.submit(
            owner = this,
            target = target,
            hand = handFor(slot),
            mode = placeModeFor(),
            priority = ROTATION_PRIORITY,
            speed = cfg.rotationSpeed.value,
            silentSlot = slot.takeIf { it != OFFHAND },
            onPlaced = {
                job.lightsSent++
                job.lightWait = LIGHT_WAIT
            },
        )
        job.placeCooldown = cfg.placeDelay.value
    }

    /** The light went out without a portal: say why when it's clear, or let the next tick try again. */
    private fun judgeLight(
        level: Level,
        plan: PortalPlan,
    ) {
        val burning = plan.interior.any { level.getBlockState(it).`is`(BlockTags.FIRE) }

        when {
            burning && level.dimension() == Level.END -> windDown("The fire caught, but portals don't open in the End.")
            burning -> windDown("The fire caught but no portal opened. The server may not allow portals here.")
            job.lightsSent >= MAX_LIGHTS -> windDown("The server put the fire out $MAX_LIGHTS times. The area may be protected.")
        }
    }

    /** The portal is open: tidy up, walk in if asked, and finish. */
    private fun finishUp(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
    ) {
        if (!job.lit) {
            job.lit = true
            job.windingDown = false
            job.lightWait = 0
            job.lightsSent = 0
            job.climbCell = null
            job.attempts.clear()
            job.walkTicks = 0
            job.portalTicks = 0
            say("Portal lit.")
        }

        // The tower always comes down, so you're never left standing on it; Clean Up decides the rest.
        if (tidy(level, player, towerOnly = !cfg.cleanUp.value)) return

        if (cfg.walkIn.value) {
            enter(level, player, plan)
            return
        }

        stopDigging()
        if (cfg.autoDisable.value) {
            finish()
        } else {
            job.stage = "Lit"
            handBackView()
        }
    }

    /** Digs out one of its own throwaway blocks. True while any are left in reach. */
    private fun tidy(
        level: Level,
        player: LocalPlayer,
        towerOnly: Boolean,
        looseOnly: Boolean = false,
    ): Boolean {
        job.placed.entries.removeIf { (pos, block) -> !level.getBlockState(pos).`is`(block) }
        job.tower.retainAll { job.placed.containsKey(it) }
        if (job.placed.isEmpty()) return false

        // Loose blocks first, while you're still up high; then the tower, from the top down.
        var next: BlockPos? = null
        if (!towerOnly) {
            for (pos in job.placed.keys) {
                if (pos in job.tower || !BlockBreaker.canBreak(level, player, pos)) continue

                val current = next
                if (current == null || pos.y > current.y) next = pos
            }
        }
        if (looseOnly) {
            val loose = next ?: return false
            job.stage = "Clearing the view"
            mine(level, player, loose)
            return true
        }

        if (next == null) next = job.tower.lastOrNull()?.takeIf { BlockBreaker.canBreak(level, player, it) }

        if (next == null) {
            val left = if (towerOnly) job.tower.size else job.placed.size
            if (left > 0) say("Left $left throwaway ${if (left == 1) "block" else "blocks"} it couldn't reach.")
            job.placed.clear()
            job.tower.clear()
            return false
        }

        job.stage = "Cleaning up"
        mine(level, player, next)
        return true
    }

    private fun enter(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
    ) {
        stopDigging()

        if (PortalSite.inPortal(level, player)) {
            job.stage = "Going through"
            job.holdStill = true
            if (++job.portalTicks > PORTAL_WAIT) {
                say("You're in the portal, but it isn't taking you through.")
                finish()
            }
            return
        }

        if (++job.walkTicks > WALK_LIMIT) {
            stop("It couldn't walk into the portal. Something may be in the way.")
            return
        }

        job.stage = "Walking in"
        val door = plan.floor.minBy { it.distToCenterSqr(player.position()) }
        job.walkTarget = Vec3.atBottomCenterOf(door)
    }

    private fun mine(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        if (job.digTarget != pos) {
            job.digTarget = pos
            job.digTicks = 0
        }

        if (++job.digTicks > DIG_LIMIT) {
            stop("It couldn't dig out the ${level.getBlockState(pos).block.name.string} at ${pos.x}, ${pos.y}, ${pos.z}.")
            return
        }

        // Digging a block out isn't the server taking it back.
        airTrial.dug(pos)

        job.turnedHead = true
        driver.setTarget(pos)
        driver.tick(level, player)
    }

    private fun stopDigging() {
        job.digTarget = null
        job.digTicks = 0
        driver.stop()

        // Done digging: let the camera go back to where you mean to look.
        handBackView()
    }

    private fun place(
        target: PlacementTarget,
        slot: Int?,
        remember: Boolean,
        mode: PlaceMode = placeModeFor(),
        then: (() -> Unit)? = null,
    ) {
        val player = mc.player ?: return
        val hand = handFor(slot)
        val stack = if (slot != null && slot != OFFHAND) player.inventory.getItem(slot) else player.getItemInHand(hand)
        job.turnedHead = false
        val block = (stack.item as? BlockItem)?.block

        BlockPlacer.submit(
            owner = this,
            target = target,
            hand = hand,
            mode = mode,
            priority = ROTATION_PRIORITY,
            speed = cfg.rotationSpeed.value,
            silentSlot = slot.takeIf { it != OFFHAND },
            onPlaced = {
                job.attempts.merge(target.pos, 1) { a, b -> a + b }
                if (remember && block != null) job.placed[target.pos] = block

                // Only a block the client shows can be seen to go again.
                val air = target.air
                if (air != null) airTrial.sent(target.pos, air, player.tickCount, shown = mc.level?.getBlockState(target.pos)?.canBeReplaced() == false)
                if (air == AirClick.SWAP && hand == InteractionHand.MAIN_HAND) job.swapSettlesAt = player.tickCount + SWAP_SETTLE + AirTrial.pingTicks(player)
                then?.invoke()
            },
        )
        job.placeCooldown = cfg.placeDelay.value
    }

    private fun placeModeFor(): PlaceMode = if (cfg.placeMode.current == MODE_PACKET) PlaceMode.PACKET else PlaceMode.STRICT

    /** The hand a slot from [PortalHotbar] is used from: [OFFHAND] is the offhand, anything else the main hand. */
    private fun handFor(slot: Int?): InteractionHand = if (slot == OFFHAND) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND

    private fun choose(
        level: Level,
        player: LocalPlayer,
        why: Array<String?>,
    ): PortalPlan? {
        val yaw = RotationManager.cameraYaw(player).toDouble()
        val radians = Math.toRadians(yaw)

        // The way you'd walk through the portal.
        val ahead =
            when (cfg.axis.current) {
                AXIS_X -> if (cos(radians) >= 0.0) Direction.SOUTH else Direction.NORTH
                AXIS_Z -> if (-sin(radians) >= 0.0) Direction.EAST else Direction.WEST
                else -> Direction.fromYRot(yaw)
            }
        val wanted =
            PortalSite.Wanted(cfg.width.value, cfg.height.value, cfg.corners.value, cfg.flush.value, cfg.distance.value, cfg.findSpot.value, cfg.clear.value, airPlace = builder.airClick() != null)
        return PortalSite.choose(level, player, ahead, wanted, why)
    }

    private fun onInput(event: MovementInputEvent) {
        val player = mc.player ?: return

        if (job.holdStill) {
            event.forward = 0f
            event.sideways = 0f
            event.sprint = false
            event.sneak = false
            event.jump = job.jumpNow
            return
        }

        val target = job.walkTarget ?: return

        // Modules steer in the camera frame; the move fix turns it for the server.
        val yaw = Math.toRadians(RotationManager.cameraYaw(player).toDouble())
        val dx = target.x - player.x
        val dz = target.z - player.z
        val forward = (dz * cos(yaw) - dx * sin(yaw)).toFloat()
        val strafe = (dx * cos(yaw) + dz * sin(yaw)).toFloat()

        // Only real key combinations, which is all an anticheat's simulation accepts.
        val keys = MovementFix.remap(strafe, forward, 0f, 0f) ?: return
        val move = Vec2(keys.strafe.toFloat(), keys.forward.toFloat()).normalized()

        event.forward = move.y
        event.sideways = move.x
        event.sprint = false
        event.sneak = false
        // Step up onto a frame that sits on the ground.
        event.jump = player.onGround() && player.horizontalCollision
    }

    private fun onRender(event: RenderWorldEvent) {
        if (event.phase != RenderPhase.AFTER_ENTITIES || !cfg.render.value) return

        val plan = job.plan ?: return
        val level = mc.level ?: return
        val shape = BoxStyle.shapeFor(cfg.shapeOverride.value)
        val put = cfg.frameColor.value
        val dig = cfg.digColor.value

        event.ctx.draw {
            if (!job.lit) {
                for (pos in plan.frame) {
                    val state = level.getBlockState(pos)
                    if (state.`is`(Blocks.OBSIDIAN)) continue
                    mark(this, pos, if (state.canBeReplaced()) put else dig, shape)
                }

                for (pos in plan.interior) {
                    if (!PortalSite.isOpen(level.getBlockState(pos))) mark(this, pos, dig, shape)
                }
            } else if (cfg.cleanUp.value) {
                for (pos in job.placed.keys) mark(this, pos, dig, shape)
            }
        }
    }

    private fun mark(
        scope: DrawScope,
        pos: BlockPos,
        color: ModColor,
        shape: BoxStyle.Shape,
    ) {
        BoxStyle.draw(scope, AABB(pos), color.rgb, color.a / 255f, shape)
    }

    private fun waitFor(reason: String) {
        if (job.waitReason == null) job.waitReason = reason
    }

    /** Says what it's waiting on once that has lasted a couple of seconds, then now and again. */
    private fun sayWhenStuck() {
        val reason = job.waitReason
        if (reason != job.waitingFor) {
            job.waitingFor = reason
            job.waitTicks = 0
        }
        if (reason == null) return

        if (job.stage.isEmpty()) job.stage = "Waiting"
        if (job.waitTicks++ % WAIT_REPEAT == WAIT_BEFORE_SAYING) say(reason)
    }

    private fun say(message: String) {
        mc.player?.displayClientMessage(Component.literal("§8[§5AutoPortal§8] §r$message"), false)
    }

    private fun stop(message: String) {
        say(message)
        finish()
    }

    /** Turns off, first handing the camera back if digging turned it. */
    private fun finish() {
        handBackView()

        // A restore asked for this tick only registers when rotations resolve, later in the tick.
        if (job.handBackTick == mc.player?.tickCount) job.handingBack = true else disable()
    }

    /** Digging aims by turning your head, which vanilla digging needs. */
    private fun handBackView() {
        if (!job.turnedHead) return
        job.turnedHead = false
        job.handBackTick = mc.player?.tickCount ?: return

        RotationManager.submit(this, RotationManager.yaw, RotationManager.pitch, ROTATION_PRIORITY, cfg.rotationSpeed.value, silent = false, restore = true)
    }

    /** Ends the job short of a portal, after taking its throwaway blocks back down. */
    private fun windDown(message: String) {
        say(message)
        job.windingDown = true
        job.lightWait = 0
        job.climbCell = null
    }

    private companion object {
        const val ROTATION_PRIORITY = 2
        const val SLOT_PRIORITY = 6

        /** Ticks, on top of your ping, for the server's view of your hands to settle after a Swap click. */
        const val SWAP_SETTLE = 5

        /** Ticks one block may take to dig out. */
        const val DIG_LIMIT = 1200

        /** Ticks after a light to see the portal open, and lights before giving up. */
        const val LIGHT_WAIT = 40
        const val MAX_LIGHTS = 3

        const val WALK_LIMIT = 300

        /** Vanilla carries a survival player through after 80 ticks in the portal. */
        const val PORTAL_WAIT = 200

        /** Past this, you've left the portal behind. */
        const val LEASH_SQ = 32.0 * 32.0

        const val WAIT_BEFORE_SAYING = 40
        const val WAIT_REPEAT = 400
    }
}
