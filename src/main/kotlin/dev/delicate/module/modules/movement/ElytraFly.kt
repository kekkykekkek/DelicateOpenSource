package dev.delicate.module.modules.movement

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.PostMovementEvent
import dev.delicate.event.events.PreMovementEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.mixin.accessor.LivingEntityAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.combat.ElytraTarget
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.on
import dev.delicate.render.BounceSmoothing
import dev.delicate.util.input.Keys
import dev.delicate.util.player.ChestplateGlide
import dev.delicate.util.player.ChunkGuard
import dev.delicate.util.player.ElytraBounce
import dev.delicate.util.player.ElytraHelper
import dev.delicate.util.player.GrimFireworkBox
import dev.delicate.util.player.HoverHold
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.SpeedRamp
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.viewVector
import net.minecraft.client.Options
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Elytra flight: jump to deploy, then hold a height and steer. */
class ElytraFly :
    Module(
        name = "ElytraFly",
        description = "Elytra flight with jump takeoff, altitude hold and full steering",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_FLIGHT, PAGE_ROCKETS, PAGE_SAFETY)

    val mode =
        enum(
            "Mode",
            listOf(MODE_FIREWORK, MODE_GRIM, MODE_CONTROL, MODE_BOUNCE, MODE_PITCH40, MODE_PACKET),
            0,
            "Firework flies the glider with pitch and rockets and survives 2b2t. Grim steers freely " +
                "while a rocket is attached, inside the box Grim accepts. Control writes movement directly: " +
                "full authority, and corrections on anything that checks. Bounce sprint-jumps along the " +
                "ground with the glider open, for highways, no rockets. Pitch40 glides between two heights " +
                "without rockets, diving for speed and pulling up for height. Packet steers like Control without opening " +
                "the glider, sending the deploy every tick so the server keeps restarting the glide and the elytra wears about " +
                "a third as fast: vanilla servers only, never Grim",
        ).on(page, PAGE_FLIGHT)

    val takeoffOnJump =
        bool("Takeoff On Jump", "Deploy the elytra the moment you jump, without waiting to fall", true)
            .on(page, PAGE_FLIGHT) { mode.current != MODE_BOUNCE }

    val chestplate =
        bool(
            "Chestplate",
            "Fly wearing a chestplate with the elytra in your hotbar. It goes on and off around each deploy, " +
                "so it never wears down and others see the chestplate. Players near you still hear the equip sounds",
            false,
        ).on(page, PAGE_FLIGHT) { mode.current != MODE_BOUNCE }

    val everyTick =
        bool(
            "Every Tick",
            "Chestplate: wear the elytra through every move packet and shut the glide straight after, for servers that " +
                "check each move against elytra flight without Grim. Grim mode never uses it: Grim sets you back for a " +
                "deploy every tick. About 80 more packets a second, and nearby players hear the equip sounds",
            false,
        ).on(page, PAGE_FLIGHT) { mode.current != MODE_BOUNCE && mode.current != MODE_GRIM && chestplate.value }

    val autoRedeploy =
        bool(
            "Auto Redeploy",
            "Re-open the elytra if the server closes it while you are still in the air",
            true,
        ).on(page, PAGE_FLIGHT) { mode.current != MODE_BOUNCE && !chestplate.value }

    val holdAltitude =
        bool("Hold Altitude", "Hold a cruise height instead of sinking", true)
            .on(page, PAGE_FLIGHT) { mode.current != MODE_GRIM && mode.current != MODE_BOUNCE && mode.current != MODE_PITCH40 }

    val altitude =
        int(
            "Altitude",
            "Cruise height to hold. 0 holds whatever height you were at when you took off",
            0,
            0,
            320,
        ).on(page, PAGE_FLIGHT) { mode.current == MODE_FIREWORK }

    val altitudeStep =
        int("Altitude Step", "Blocks jump and sneak move the cruise height by", 8, 1, 64)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_FIREWORK }

    val speed =
        float("Speed", "Horizontal speed in Control, Packet and Grim modes, blocks per tick", 1.4f, 0.1f, 5f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_GRIM || mode.current == MODE_CONTROL || mode.current == MODE_PACKET }

    val verticalSpeed =
        float("Vertical Speed", "Climb and dive rate in Control, Packet and Grim modes", 0.5f, 0.05f, 2f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_GRIM || mode.current == MODE_CONTROL || mode.current == MODE_PACKET }

    val smoothing =
        float("Smoothing", "How sharply Control and Packet modes change velocity", 0.2f, 0.05f, 1f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_CONTROL || mode.current == MODE_PACKET }

    val ramp =
        bool(
            "Ramp",
            "Build speed past Speed while you keep flying, Ramp Rate more each tick up to Top Speed. Setbacks teach it the " +
                "server's limit, such as Paper's 10 blocks a tick when moves arrive bunched. Letting go or hitting something starts it over",
            false,
        ).on(page, PAGE_FLIGHT) { mode.current == MODE_CONTROL }

    val topSpeed =
        float("Top Speed", "Fastest Ramp builds to, blocks per tick", 8f, 1f, 15f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_CONTROL && ramp.value }

    val rampRate =
        float("Ramp Rate", "Speed Ramp adds each tick, blocks per tick", 0.2f, 0.01f, 0.5f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_CONTROL && ramp.value }

    val hover =
        bool("Hover", "With no input, stop and hold still while a rocket is attached", true)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_GRIM }

    val margin =
        float(
            "Margin",
            "How far inside Grim's limits to stay, in blocks per tick. Grim's own estimate carries a " +
                "little uncertainty, so zero is not safe",
            0.03f,
            0.005f,
            0.2f,
        ).on(page, PAGE_FLIGHT) { mode.current == MODE_GRIM }

    val maxClimb =
        float("Max Climb", "Steepest nose-up angle in Firework mode, degrees", 20f, 1f, 60f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_FIREWORK }

    val maxDive =
        float("Max Dive", "Steepest nose-down angle in Firework mode, degrees", 35f, 1f, 80f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_FIREWORK }

    val gain =
        float("Gain", "Degrees of pitch per block of altitude error", 4f, 0.5f, 15f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_FIREWORK }

    val pitchSpeed =
        float("Pitch Speed", "Degrees per tick the nose may move", 8f, 1f, 45f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_FIREWORK }

    val stallSpeed =
        float(
            "Stall Speed",
            "Below this horizontal speed the nose drops to regain airspeed. An elytra with no speed cannot climb",
            0.6f,
            0.1f,
            2f,
        ).on(page, PAGE_FLIGHT) { mode.current == MODE_FIREWORK }

    val lowerBound =
        int("Lower Bound", "Pitch40 pulls up when it has dived down to this height", 180, -64, 320)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_PITCH40 }

    val upperBound =
        int("Upper Bound", "Pitch40 turns back into a dive at this height", 220, -64, 320)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_PITCH40 }

    val pullUpSpeed =
        float("Pull Up Speed", "Degrees per tick Pitch40 raises the nose", 5.45f, 1f, 15f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_PITCH40 }

    val diveSpeed =
        float("Dive Speed", "Degrees per tick Pitch40 lowers the nose again", 0.9f, 0.1f, 5f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_PITCH40 }

    val autopilot =
        bool("Autopilot", "Hold forward for you while gliding", false)
            .on(page, PAGE_FLIGHT) { mode.current != MODE_BOUNCE }

    val minHeight =
        int("Min Height", "With Autopilot, fire a rocket whenever you drop below this height", 100, -64, 320)
            .on(page, PAGE_FLIGHT) { autopilot.value && (usesRockets() || mode.current == MODE_PITCH40) }

    val rockets =
        bool("Rockets", "Fire fireworks to hold speed and height, or to keep one attached in Grim mode", true)
            .on(page, PAGE_ROCKETS) { usesRockets() }

    val rocketDelay =
        int("Rocket Delay", "Minimum ms between rockets", 1500, 250, 8000)
            .on(page, PAGE_ROCKETS) { usesRockets() }

    val preferOffhand =
        bool("Prefer Offhand", "Use an offhand rocket when there is one", true)
            .on(page, PAGE_ROCKETS) { usesRockets() }

    val silentSwap =
        bool("Silent Swap", "Swap to a hotbar rocket by packet only", true)
            .on(page, PAGE_ROCKETS) { usesRockets() && !chestplate.value }

    val bouncePitch =
        float(
            "Pitch",
            "Nose-down angle held while bouncing. Steeper shortens each hop; about 75 is fastest on flat ground",
            75f,
            0f,
            89f,
        ).on(page, PAGE_FLIGHT) { mode.current == MODE_BOUNCE }

    val heading =
        enum(
            "Heading",
            listOf(HEADING_SNAP, HEADING_CAMERA, HEADING_BARITONE),
            0,
            "Snap holds the nearest 45° line, for highways, until you look well past it. Camera follows your view. " +
                "Baritone bounces along the path Baritone is walking (#goto, #thisway), turns included, slowing " +
                "for bends and dodging holes, webs and lava; Baritone walks the steps. It only bounces while Baritone has a path",
        ).on(page, PAGE_FLIGHT) { mode.current == MODE_BOUNCE }

    val holdLanding =
        bool(
            "Hold Landing",
            "Send each landing packet together with the jump after it, so the server never closes the glider. " +
                "Keeps full speed at any ping; to the server it is a 50 ms lag spike",
            true,
        ).on(page, PAGE_FLIGHT) { mode.current == MODE_BOUNCE }

    val maxSpeed =
        float("Max Speed", "Jump without sprint above this speed, in blocks per tick. 0 = no limit", 0f, 0f, 3f)
            .on(page, PAGE_FLIGHT) { mode.current == MODE_BOUNCE }

    val avoidObstacles =
        bool(
            "Avoid Obstacles",
            "Stop bouncing before walls, holes, cobwebs, lava, fire, portals and unloaded chunks. Hitting a wall " +
                "while gliding hurts. Always on with the Baritone heading",
            true,
        ).on(page, PAGE_FLIGHT) { mode.current == MODE_BOUNCE && heading.current != HEADING_BARITONE }

    val smoothView =
        bool(
            "Smooth View",
            "Keep the gliding look between hops: no standing up to jump, no camera jump to standing " +
                "eye height, steady field of view. The hop still shows, and the bounce itself is untouched",
            true,
        ).on(page, PAGE_FLIGHT) { mode.current == MODE_BOUNCE }

    val guard = bool("Guard", "Stop when the elytra is nearly broken", true).on(page, PAGE_SAFETY)
    val guardAt = int("Guard At", "Durability remaining to bail out at", 10, 1, 100).alias("GuardAt").on(page, PAGE_SAFETY) { guard.value }

    val replace =
        bool(
            "Replace Elytra",
            "Put on a fresh elytra from your inventory when the worn one gets low. Bounce only swaps on the ground",
            true,
        ).on(page, PAGE_SAFETY)
    val replaceAt =
        int("Replace At", "Durability remaining to swap at; above Guard At, so it swaps before Guard stops you", 20, 2, 200)
            .on(page, PAGE_SAFETY) { replace.value }

    val chunkGuard =
        bool(
            "Chunk Guard",
            "Stop pushing ahead into chunks that have not loaded: no rockets and the nose comes up. Bounce has its own",
            true,
        ).on(page, PAGE_SAFETY) { mode.current != MODE_BOUNCE }

    private var cruise = 0.0

    private var lastDeploy = 0L
    private var lastRocket = 0L
    private var wasGliding = false

    /** The glider closed in the air; keep trying to reopen it until it is, or we land. */
    private var redeployPending = false

    private val takeoff = ElytraHelper.Takeoff()

    // ---- Pitch40 state ----
    private var pitch40 = PITCH40_DIVE
    private var pitchingDown = true

    /** The road ahead has not loaded: hold speed off until it does. */
    private var chunkHold = false
    private var chunkWarnedMs = 0L

    // ---- Control state ----

    /** This tick's Control movement, applied after the vanilla glide so its gravity cannot sink a hover. */
    private var controlMove: Vec3? = null

    /** No vertical command this tick: keep the glide's own vertical motion. */
    private var controlKeepsFall = false

    /** A combat module's move for this tick's glide step, in place of the keys; see [steer]. */
    private var lentMove: Vec3? = null

    private val chestGlide = ChestplateGlide()
    private val speedRamp = SpeedRamp()

    /** Chestplate flight started and we have not landed since. */
    private var chestFlight = false

    private val bounce =
        ElytraBounce(
            owner = this,
            pitch = { bouncePitch.value },
            snapHeading = { heading.current == HEADING_SNAP },
            followBaritone = { heading.current == HEADING_BARITONE },
            holdLanding = { holdLanding.value },
            maxSpeed = { maxSpeed.value },
            avoidObstacles = { avoidObstacles.value },
        )

    // ---- Grim mode state ----

    /** Last tick's applied movement: Grim's starting point for this tick. And whether a rocket pulled us at that step. */
    private var lastMovement: Vec3? = null
    private var rocketPulled = false

    /** Whether that step was a glide: Grim opens the firework box for the step after one too. */
    private var glidedLast = false

    /** Where the hover stopped: the gaps between rockets sink and drift it, and it heads back once one is on. */
    private val hoverHold = HoverHold()

    /** Heights another module keeps every climb and dive between (ElytraAvoid's, while it flees or flies back); any otherwise. */
    var heights = Double.NEGATIVE_INFINITY..Double.POSITIVE_INFINITY

    /** This tick's steering input. */
    private var inputForward = 0f
    private var inputStrafe = 0f
    private var inputUp = false
    private var inputDown = false

    override fun onEnable() {
        reset()

        onEvent<PreTickEvent> { onPreTick() }

        onEvent<PreMovementEvent> {
            onMovement()
            // Every Tick: the elytra goes on last before the move packet and comes off first after it.
            mc.player?.let { chestGlide.beforeMove(it) }
        }

        onEvent<PostMovementEvent> { mc.player?.let { chestGlide.afterMove(it) } }

        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            if (mode.current == MODE_BOUNCE) {
                bounce.onInput(event, player)
                return@onEvent
            }

            takeoff.onInput(event, player)
            if (autopilot.value && player.isFallFlying) event.forward = 1f

            inputForward = event.forward
            inputStrafe = event.sideways
            inputUp = event.jump
            inputDown = event.sneak

            chestGlide.onInput(event)
        }

        // First, so a held packet reaches other listeners once, when it is released.
        onEvent<PacketSendEvent>(EventBus.Priority.HIGHEST) { event -> bounce.onPacketSend(event) }

        // First, so no other listener acts on the half-swapped inventory.
        onEvent<PacketReceiveEvent>(EventBus.Priority.HIGHEST) { event -> chestGlide.onReceive(event) }

        onEvent<PacketReceiveEvent> { event ->
            val packet = event.packet as? ClientboundPlayerPositionPacket ?: return@onEvent
            if (mode.current == MODE_BOUNCE) bounce.onPositionCorrection()
            // A teleport or a setback: hold wherever it puts us, never fly back to where we were.
            hoverHold.reset()
            // Only a setback in flight teaches Ramp; SpeedRamp ignores a jump further than one could go.
            val player = mc.player ?: return@onEvent
            if (player.isFallFlying || chestFlight) speedRamp.setBack(speed.value.toDouble(), SpeedRamp.back(player, packet))
        }

        // Set pitch between ticks so next tick's physics and packet use the same pitch.
        onEvent<TickEvent> {
            bounce.onTickEnd()

            val player = mc.player ?: return@onEvent
            if (!player.isFallFlying) return@onEvent
            when (mode.current) {
                MODE_FIREWORK -> player.xRot = approach(player.xRot, desiredPitch(player), pitchSpeed.value)
                MODE_PITCH40 -> player.xRot = nextPitch40(player)
            }
        }
    }

    override fun onRegister() {
        BounceSmoothing.selfEnabled = { enabled && mode.current == MODE_BOUNCE && smoothView.value }
        BounceSmoothing.selfHeld = { enabled && chestFlight }
    }

    override fun onDisable() {
        bounce.stop()
        reset()
    }

    override fun onReset(reason: ResetReason) {
        bounce.discard()
        reset()
    }

    private fun reset() {
        cruise = 0.0
        lastDeploy = 0L
        lastRocket = 0L
        wasGliding = false
        redeployPending = false
        lastMovement = null
        rocketPulled = false
        glidedLast = false
        hoverHold.reset()
        takeoff.cancel()
        chestGlide.reset()
        speedRamp.reset(forgetSetbacks = true)
        chestFlight = false
        pitch40 = PITCH40_DIVE
        pitchingDown = true
        chunkHold = false
        chunkWarnedMs = 0L
        controlMove = null
        lentMove = null
    }

    /** Chestplate deploys go out at tick start, ahead of the input packet Grim reads them against. */
    private fun onPreTick() {
        val player = mc.player ?: return
        val options = mc.options
        // Grim refuses a deploy every tick (ElytraB, ElytraC) and resyncs the one after the move, so Grim mode deploys only when it may.
        val wearEveryTick = everyTick.value && mode.current != MODE_GRIM
        chestGlide.everyTick = wearEveryTick
        // Every Tick, mid-flight: a glider worn that we did not put on goes back off (unless ElytraTarget wants it on).
        if (wearEveryTick && chestFlight && ModuleManager.get<ElytraTarget>()?.flying != true) chestGlide.restore(player)
        // Landing ends a chestplate flight; a moment without a ready elytra (a swap seen half done) does not.
        val chest = chestMode(player)
        chestFlight = chestGlide.flightArmed(chestFlight, chest, options.keyJump.isDown && (takeoffOnJump.value || !player.onGround()), player.onGround())
        chestGlide.wanted = chestFlight && chest && !player.onGround()
        chestGlide.preTick(player, preferOffhand.value)
        if (replace.value) replaceElytra(player)
    }

    /** Swaps a worn-down elytra for the freshest one carried; Bounce only on the ground, where its run is not mid-air. */
    private fun replaceElytra(player: LocalPlayer) {
        if (!ElytraHelper.isWearing(player) || ElytraHelper.durabilityLeft(player) > replaceAt.value) return
        if (mode.current == MODE_BOUNCE && !player.onGround()) return
        if (player.containerMenu !== player.inventoryMenu) return
        var best = -1
        var bestLeft = replaceAt.value
        for (i in 0 until MAIN_INVENTORY) {
            val stack = player.inventory.getItem(i)
            if (!stack.`is`(Items.ELYTRA)) continue
            val left = stack.maxDamage - stack.damageValue
            if (left > bestLeft) {
                bestLeft = left
                best = i
            }
        }
        if (best < 0) return
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.PAUSE)) return
        val gameMode = mc.gameMode ?: return
        val menu = player.inventoryMenu
        val source = if (best < HOTBAR_SIZE) best + HOTBAR_MENU_START else best
        gameMode.handleInventoryMouseClick(menu.containerId, source, 0, ClickType.PICKUP, player)
        gameMode.handleInventoryMouseClick(menu.containerId, CHEST_MENU_SLOT, 0, ClickType.PICKUP, player)
        gameMode.handleInventoryMouseClick(menu.containerId, source, 0, ClickType.PICKUP, player)
        player.displayClientMessage(Component.literal("ElytraFly: swapped in a fresh elytra ($bestLeft durability)"), false)
    }

    private fun chestMode(player: LocalPlayer): Boolean {
        if (!chestplate.value || mode.current == MODE_BOUNCE) return false
        if (chestGlide.wearingThroughMove) return true
        return !ElytraHelper.isWearing(player) && chestGlide.ready(player)
    }

    private fun onMovement() {
        controlMove = null
        lentMove = null
        val player = mc.player ?: return
        val options = mc.options
        val chest = chestMode(player)

        if (!chest && !ElytraHelper.isWearing(player)) {
            bounce.stop()
            return
        }

        if (!chest && guard.value && ElytraHelper.durabilityLeft(player) <= guardAt.value) {
            player.displayClientMessage(Component.literal("ElytraFly: elytra nearly broken, disabling"), false)
            disable()
            return
        }

        if (mode.current == MODE_BOUNCE) {
            takeoff.cancel()
            bounce.onPreMovement(player)
            return
        }
        bounce.stop()

        if (mode.current == MODE_PACKET) {
            flyPacket(player, options)
            return
        }

        // A chestplate glide's air tick ends on the velocity Grim starts the next glide tick from.
        if (!player.isFallFlying) lastMovement = if (mode.current == MODE_GRIM && chestFlying(player)) player.deltaMovement else null
        // The server closes a chestplate glide every few ticks; the flight lasts until we land.
        if (!player.isFallFlying && !(chest && chestFlight && !player.onGround())) {
            hoverHold.reset()
            if (wasGliding && autoRedeploy.value) redeployPending = true
            if (player.onGround() || !autoRedeploy.value) redeployPending = false

            if (!chest) handleDeploy(player, options)
            wasGliding = false
            return
        }

        if (!wasGliding) {
            wasGliding = true
            redeployPending = false
            cruise = if (altitude.value > 0) altitude.value.toDouble() else player.y
        }

        adjustCruise(player, options)

        // Control holds off in flyControl, on the move it is about to make; a glide looks along the way it is going.
        chunkHold = chunkGuard.value && mode.current != MODE_CONTROL && !loadedAlong(player, player.deltaMovement, steers = false)
        if (chunkHold) {
            noteHold(player)
            return
        }

        when (mode.current) {
            MODE_CONTROL -> flyControl(player, options)
            MODE_GRIM -> maintainRocket(player)
            MODE_PITCH40 -> if (autopilot.value && player.y < minHeight.value) pitch40Rocket(player)
            else -> fireworkRockets(player, options)
        }
    }

    /**
     * Deploy on jump rather than making the player fall first, and put the glider back out if the
     * server closed it while we are still airborne.
     */
    private fun handleDeploy(
        player: LocalPlayer,
        options: Options,
    ) {
        if (!ElytraHelper.canDeploy(player)) return

        val wantTakeoff = takeoffOnJump.value && options.keyJump.isDown

        if (!wantTakeoff && !redeployPending) return

        val now = System.currentTimeMillis()
        if (now - lastDeploy < DEPLOY_COOLDOWN) return
        lastDeploy = now

        redeployPending = false
        takeoff.request()
    }

    /** Jump and sneak retarget the cruise height rather than fighting it. */
    private fun adjustCruise(
        player: LocalPlayer,
        options: Options,
    ) {
        if (!holdAltitude.value || mode.current != MODE_FIREWORK) return

        val step = altitudeStep.value.toDouble()

        if (options.keyJump.isDown) {
            cruise = (player.y + step).coerceAtMost(MAX_CRUISE)
        } else if (options.keyShift.isDown) {
            cruise = (player.y - step).coerceAtLeast(MIN_CRUISE)
        }
    }

    // ---- Firework: pitch flies it, rockets pay for it ----

    private fun fireworkRockets(
        player: LocalPlayer,
        options: Options,
    ) {
        if (!rockets.value) return

        val now = System.currentTimeMillis()
        if (now - lastRocket < rocketDelay.value) return
        if (!needsBoost(player, options)) return

        if (useRocket(player)) lastRocket = now
    }

    /** In chestplate flight the rocket rides the next deploy, the only time the server counts us as gliding. */
    private fun useRocket(player: LocalPlayer): Boolean {
        if (!chestMode(player)) return ElytraHelper.useRocket(player, preferOffhand.value, silentSwap.value)
        if (ElytraHelper.findRocketSlot(player) < 0 && player.offhandItem.item != Items.FIREWORK_ROCKET) return false
        chestGlide.queueRocket()
        return true
    }

    /** Whether the chunks [motion] reaches have loaded: a glide's next second or two, a steered flight's next few ticks. */
    private fun loadedAlong(
        player: LocalPlayer,
        motion: Vec3,
        steers: Boolean,
    ): Boolean {
        val level = mc.level ?: return true
        val horizontal = sqrt(motion.x * motion.x + motion.z * motion.z)
        if (horizontal < MIN_GUARD_SPEED) return true
        return ChunkGuard.loaded(level, player.x, player.z, motion.x / horizontal, motion.z / horizontal, ChunkGuard.reach(horizontal, steers))
    }

    /** Says so when Chunk Guard starts holding off, unless it already held off within the last [CHUNK_WARN_MS]. */
    private fun noteHold(player: LocalPlayer) {
        val now = System.currentTimeMillis()
        if (now - chunkWarnedMs >= CHUNK_WARN_MS) player.displayClientMessage(Component.literal("ElytraFly: chunks ahead are not loaded, holding off"), false)
        chunkWarnedMs = now
    }

    /**
     * Pitch40: dives at a shallow angle to the lower bound, then pulls up hard and lets the nose fall back slowly,
     * trading speed for height without rockets.
     */
    private fun nextPitch40(player: LocalPlayer): Float {
        if (chunkHold) {
            pitch40 = approach(pitch40, PITCH40_CLIMB, pullUpSpeed.value)
            return pitch40
        }
        // Pulling up slow stalls nose-high and sinks for good; below the bound it dives on until the speed is there.
        if (pitchingDown && player.y <= max(lowerBound.value.toDouble(), heights.start) && horizontalSpeed(player) >= PITCH40_PULL_SPEED) {
            pitchingDown = false
        } else if (!pitchingDown && player.y >= min(upperBound.value.toDouble(), heights.endInclusive)) {
            pitchingDown = true
        }
        if (!pitchingDown) {
            pitch40 -= pullUpSpeed.value
            if (pitch40 < PITCH40_CLIMB) {
                pitch40 = PITCH40_CLIMB
                pitchingDown = true
            }
        } else if (pitch40 < PITCH40_DIVE) {
            pitch40 = min(PITCH40_DIVE, pitch40 + diveSpeed.value)
        }
        return pitch40
    }

    /** Pitch40 Autopilot: a rocket whenever the glide has sunk below Min Height. */
    private fun pitch40Rocket(player: LocalPlayer) {
        val now = System.currentTimeMillis()
        if (now - lastRocket < rocketDelay.value) return
        if (useRocket(player)) lastRocket = now
    }

    /** Nose-down is positive pitch. */
    private fun desiredPitch(player: LocalPlayer): Float {
        if (chunkHold) return -maxClimb.value
        if (horizontalSpeed(player) < stallSpeed.value) return maxDive.value
        if (!holdAltitude.value) return 0f

        val error = cruise.coerceIn(heights) - player.y
        return (-(error * gain.value).toFloat()).coerceIn(-maxClimb.value, maxDive.value)
    }

    private fun needsBoost(
        player: LocalPlayer,
        options: Options,
    ): Boolean {
        if (options.keyJump.isDown) return true
        if (autopilot.value && player.y < minHeight.value) return true
        if (horizontalSpeed(player) < stallSpeed.value) return true

        // Below the cruise height an elytra cannot climb back on pitch alone.
        return holdAltitude.value && cruise.coerceIn(heights) - player.y > CLIMB_ROCKET_MARGIN
    }

    // ---- Grim: steer inside the firework allowance ----

    /** Keeps a rocket attached; the allowance only exists while one is. */
    private fun maintainRocket(player: LocalPlayer) {
        if (!rockets.value) return
        if (ElytraHelper.boosted(player)) return

        val now = System.currentTimeMillis()
        if (now - lastRocket < rocketDelay.value) return

        if (useRocket(player)) lastRocket = now
    }

    /** The movement Control or Packet mode applies at this tick's glide step, or null when the glide is vanilla's. */
    fun pendingMove(player: LocalPlayer): Vec3? {
        if (mode.current != MODE_CONTROL && mode.current != MODE_PACKET) return null
        if (!player.isFallFlying && !chestFlying(player)) return null
        lentMove?.let { return settled(it) }
        val command = controlMove?.let(::settled) ?: return null
        return if (controlKeepsFall) Vec3(command.x, player.deltaMovement.y, command.z) else command
    }

    /**
     * The top speeds (horizontal, vertical; blocks a tick) a combat module may fly this tick through [steer], or null
     * when it cannot steer the glide.
     */
    fun steerLimits(player: LocalPlayer): Pair<Double, Double>? {
        if (!enabled || (mode.current != MODE_CONTROL && mode.current != MODE_PACKET)) return null
        if (!(player.isFallFlying || chestFlying(player)) || chunkHold) return null
        return max(speed.value.toDouble(), speedRamp.speed) to verticalSpeed.value.toDouble()
    }

    /** Flying on a chestplate: between its deploys the server, and so the client, count us as not gliding. */
    fun chestFlying(player: LocalPlayer): Boolean = enabled && chestFlight && !player.onGround() && chestMode(player)

    /** Flies [move] at this tick's glide step instead of the keys. Call before the tick's movement, every tick. */
    fun steer(move: Vec3) {
        lentMove = move
        speedRamp.flew(settled(move), speed.value.toDouble(), rampRate.value.toDouble())
        // Between a chestplate glide's deploys plain air physics move us, and they take the move from the velocity.
        val player = mc.player ?: return
        if (!player.isFallFlying && chestFlying(player)) player.deltaMovement = settled(move)
    }

    /** [move] cut to what the Ramp allows (see [SpeedRamp.bound]); done here, on the game thread, where moves are taken. */
    private fun settled(move: Vec3): Vec3 = speedRamp.bound(move, speed.value.toDouble())

    /** Replaces the elytra tick's movement in Grim mode with a rocket attached. */
    fun steerGlide(
        player: LocalPlayer,
        physics: Vec3,
    ): Vec3 {
        val previous = lastMovement
        lastMovement = physics
        glidedLast = true
        // Grim counts a rocket for one more move after it goes. Steer that move too, or a hover drifts off on its last
        // push.
        val pulled = rocketPulled
        rocketPulled = mode.current == MODE_GRIM && ElytraHelper.boosted(player)

        val lent = lentMove?.let(::settled)
        lentMove = null
        if (lent != null && (mode.current == MODE_CONTROL || mode.current == MODE_PACKET)) {
            controlMove = null
            lastMovement = lent
            player.deltaMovement = lent
            return lent
        }

        val command = controlMove?.let(::settled)
        controlMove = null
        if (command != null && (mode.current == MODE_CONTROL || mode.current == MODE_PACKET)) {
            // Vanilla's glide already added gravity, lift and drag to the commanded velocity; move as commanded.
            val move = if (controlKeepsFall) Vec3(command.x, physics.y, command.z) else command
            lastMovement = move
            player.deltaMovement = move
            return move
        }

        if (mode.current != MODE_GRIM || previous == null || !(rocketPulled || pulled)) return physics

        @Suppress("CAST_NEVER_SUCCEEDS")
        val predicted = (player as LivingEntityAccessor).invokeUpdateFallFlyingMovement(previous)

        val (look, lastLook) = grimLooks(player)
        val target = GrimFireworkBox.clamp(desiredGlide(player, physics), predicted, previous, look, lastLook, margin.value.toDouble(), physics)

        lastMovement = target
        player.deltaMovement = target
        return target
    }

    /**
     * A chestplate glide's air tick in Grim mode. Grim opens the firework box on the tick after a glide tick too, so it
     * is steered like one.
     */
    fun steerAir(player: LocalPlayer) {
        val glided = glidedLast
        glidedLast = false
        if (mode.current != MODE_GRIM || player.isFallFlying || !chestFlying(player)) return
        val pulled = rocketPulled
        rocketPulled = ElytraHelper.boosted(player)
        val start = lastMovement ?: return
        if (!glided || !(rocketPulled || pulled)) return
        val (look, lastLook) = grimLooks(player)
        // The air step adds the keys' push to the velocity it starts from, and Grim's prediction does the same: steer that.
        player.deltaMovement = GrimFireworkBox.clamp(desiredGlide(player, player.deltaMovement), start, start, look, lastLook, margin.value.toDouble(), start)
    }

    /**
     * This tick's look and Grim's last look, which is the one before the latest turn: a move packet carries no rotation
     * while it stays the same.
     */
    private fun grimLooks(player: LocalPlayer): Pair<Vec3, Vec3> {
        val held = RotationManager.lastLookFor(player.yRot, player.xRot) ?: Vec2(player.yRot, player.xRot)
        return viewVector(player.xRot, player.yRot) to viewVector(held.y, held.x)
    }

    /** Target velocity from WASD (camera-relative), jump and sneak. */
    private fun desiredGlide(
        player: LocalPlayer,
        physics: Vec3,
    ): Vec3 {
        val yaw = Math.toRadians(RotationManager.cameraYaw(player).toDouble())
        val sinYaw = sin(yaw)
        val cosYaw = cos(yaw)

        var forward = inputForward.toDouble()
        var strafe = inputStrafe.toDouble()
        val length = sqrt(forward * forward + strafe * strafe)
        val holds = hover.value && length <= 1.0e-4 && !inputUp && !inputDown
        hoverHold.toward(player.position(), holds, speed.value.toDouble(), verticalSpeed.value.toDouble())?.let { return it }

        var x = 0.0
        var z = 0.0
        if (length > 1.0e-4) {
            forward /= length
            strafe /= length
            x = (strafe * cosYaw - forward * sinYaw) * speed.value
            z = (forward * cosYaw + strafe * sinYaw) * speed.value
        } else if (!hover.value) {
            x = physics.x
            z = physics.z
        }

        val y =
            when {
                inputUp -> min(verticalSpeed.value.toDouble(), max(0.0, (heights.endInclusive - player.y) / dev.delicate.util.player.FleeHeights.LEVEL_OFF_TICKS))
                inputDown -> -min(verticalSpeed.value.toDouble(), max(0.0, (player.y - heights.start) / dev.delicate.util.player.FleeHeights.LEVEL_OFF_TICKS))
                hover.value -> 0.0
                else -> physics.y
            }

        return Vec3(x, y, z)
    }

    // ---- Control: direct authority, and the server may disagree ----

    private fun flyControl(
        player: LocalPlayer,
        options: Options,
    ) {
        var forward = 0.0
        var strafe = 0.0

        if (options.keyUp.isDown) forward += 1.0
        if (options.keyDown.isDown) forward -= 1.0
        if (options.keyLeft.isDown) strafe += 1.0
        if (options.keyRight.isDown) strafe -= 1.0

        // The player carries the server rotation here; steer from where the camera looks.
        val yaw = Math.toRadians(RotationManager.cameraYaw(player).toDouble())
        val sinYaw = sin(yaw)
        val cosYaw = cos(yaw)

        var motionX = 0.0
        var motionZ = 0.0

        val moving = forward != 0.0 || strafe != 0.0
        if (!ramp.value || !moving || player.horizontalCollision) speedRamp.reset()
        if (moving) {
            val length = sqrt(forward * forward + strafe * strafe)
            forward /= length
            strafe /= length

            val horizontal = if (ramp.value) speedRamp.next(speed.value.toDouble(), topSpeed.value.toDouble(), rampRate.value.toDouble()) else speed.value.toDouble()
            motionX = (forward * -sinYaw + strafe * cosYaw) * horizontal
            motionZ = (forward * cosYaw + strafe * sinYaw) * horizontal
        }

        val vertical = verticalSpeed.value.toDouble()

        val motionY =
            when {
                options.keyJump.isDown -> vertical
                options.keyShift.isDown -> -vertical
                holdAltitude.value -> 0.0
                else -> player.deltaMovement.y
            }

        val blend = smoothing.value.toDouble()
        val retain = 1.0 - blend
        val current = player.deltaMovement
        val commandsVertical = holdAltitude.value || options.keyJump.isDown || options.keyShift.isDown

        val move =
            Vec3(
                current.x * retain + motionX * blend,
                if (commandsVertical) motionY else current.y * retain + motionY * blend,
                current.z * retain + motionZ * blend,
            )
        // Chunk Guard: hover rather than move into chunks that have not come in.
        chunkHold = chunkGuard.value && !loadedAlong(player, move, steers = true)
        if (chunkHold) noteHold(player)
        val applied = settled(if (chunkHold) Vec3(0.0, move.y, 0.0) else move)
        player.deltaMovement = applied
        controlMove = applied
        controlKeepsFall = !commandsVertical
    }

    /**
     * Packet: a deploy every tick. The server closes the glide on the next, restarting its wear count, so elytra wear
     * drops to about a third. Movement is Control's.
     */
    private fun flyPacket(
        player: LocalPlayer,
        options: Options,
    ) {
        if (player.onGround() || player.isInWater || player.isPassenger || chestMode(player)) return
        ElytraHelper.deploy(player)
        flyControl(player, options)
    }

    private fun usesRockets() = mode.current == MODE_FIREWORK || mode.current == MODE_GRIM

    private fun horizontalSpeed(player: LocalPlayer): Double {
        val velocity = player.deltaMovement
        return sqrt(velocity.x * velocity.x + velocity.z * velocity.z)
    }

    private fun approach(
        current: Float,
        target: Float,
        step: Float,
    ): Float {
        val delta = target - current
        if (abs(delta) <= step) return target
        return current + if (delta > 0f) step else -step
    }

    private companion object {
        const val PAGE_FLIGHT = "Flight"
        const val PAGE_ROCKETS = "Rockets"
        const val PAGE_SAFETY = "Safety"

        const val MODE_FIREWORK = "Firework"
        const val MODE_GRIM = "Grim"
        const val MODE_CONTROL = "Control"
        const val MODE_BOUNCE = "Bounce"
        const val MODE_PITCH40 = "Pitch40"
        const val MODE_PACKET = "Packet"

        /** Pitch40's dive and its steepest pull-up, after Meteor Client's tuning. */
        const val PITCH40_DIVE = 37.72f
        const val PITCH40_CLIMB = -54.77f

        /** Blocks a tick a dive must reach before Pitch40 pulls up; any slower and the climb stalls. */
        const val PITCH40_PULL_SPEED = 1.7

        const val MAIN_INVENTORY = 36
        const val HOTBAR_SIZE = 9
        const val HOTBAR_MENU_START = 36
        const val CHEST_MENU_SLOT = 6

        const val MIN_GUARD_SPEED = 0.1
        const val CHUNK_WARN_MS = 30_000L

        const val HEADING_SNAP = "Snap"
        const val HEADING_CAMERA = "Camera"
        const val HEADING_BARITONE = "Baritone"

        const val DEPLOY_COOLDOWN = 250L

        const val CLIMB_ROCKET_MARGIN = 3.0

        const val MIN_CRUISE = -64.0
        const val MAX_CRUISE = 320.0
    }
}
