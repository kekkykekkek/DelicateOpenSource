package dev.delicate.module.modules.world

import dev.delicate.event.EventBus
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.Timer
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.CarpetFloor
import dev.delicate.util.player.Edges
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.BlockItem
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.BaseEntityBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.level.block.TntBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.sqrt

/** Lays a block under your feet as you walk off the edge of one. */
class Scaffold :
    Module(
        name = "Scaffold",
        description = "Places blocks beneath you as you walk",
        category = Category.WORLD,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_PLACE, PAGE_MOVE, PAGE_BLOCKS)

    val mode = enum("Mode", listOf("Strict", "Packet"), 0, "How the look is sent with the click").on(page, PAGE_PLACE)
    val shape = enum("Shape", listOf("Feet", "Carpet"), 0, "Feet lays one block under you; Carpet floors the whole layer within reach").on(page, PAGE_PLACE)
    val perTick =
        int("Per Tick", "Blocks placed each tick while carpeting. Servers that accept fewer clicks a tick drop the rest", 8, 1, 20)
            .on(page, PAGE_PLACE) { shape.value == 1 }
    val delay = int("Delay", "Milliseconds between placements", 50, 0, 500).on(page, PAGE_PLACE)
    val extend = int("Extend", "Blocks to look ahead along your movement", 1, 0, 4).on(page, PAGE_PLACE)
    val rotationSpeed = float("Rotate Speed", "Degrees per tick while turning to a block", 180f, 20f, 180f).on(page, PAGE_PLACE)

    val tower = bool("Tower", "Ride straight up while jump is held", true).on(page, PAGE_MOVE)
    val towerSpeed = float("Tower Speed", "Upward velocity while towering", 0.42f, 0.1f, 0.8f).on(page, PAGE_MOVE)

    val sprintPause =
        bool(
            "Pause Sprint",
            "Stop sprinting while placing. Always on under the AntiCheat module's NoCheatPlus, whose Scaffold check " +
                "flags a steep-pitch place within eight ticks of sprinting",
            false,
        ).on(page, PAGE_MOVE)

    private val keepY = bool("Keep Y", "Keep building at the height you started, even when you jump", false).on(page, PAGE_MOVE)
    private val safeWalk = bool("Safe Walk", "Sneak at the edge while no block is under you yet", true).on(page, PAGE_MOVE)
    private val filter =
        enum("Filter", listOf("Any", "Whitelist", "Blacklist"), 0, "Use any safe block, only the listed ones, or anything but them").on(page, PAGE_BLOCKS)
    private val blocks =
        text("Blocks", "Block ids for the filter, separated by commas", "netherrack,cobblestone,obsidian,dirt", 512)
            .on(page, PAGE_BLOCKS) { filter.value != 0 }
    private val largestStack = bool("Largest Stack", "Build from your biggest stack instead of the first one", true).on(page, PAGE_BLOCKS)
    private val render = bool("Render", "Draw the blocks as they are placed", true).on(page, PAGE_BLOCKS)
    private val renderColor = color("Render Color", default = ModColor(119, 68, 255, 180)).on(page, PAGE_BLOCKS) { render.value }

    private val timer = Timer()
    private var baseY = Int.MIN_VALUE
    private var parsedFrom = ""
    private var listed: Set<String> = emptySet()
    private val placed = ArrayDeque<Pair<BlockPos, Long>>()

    /** Module ticks, so the gaps below survive a respawn resetting tickCount. */
    private var ticks = 0L
    private var lastPlaceTick = -IDLE_TICKS
    private var lastSprintTick = -IDLE_TICKS
    private var holdYaw = 0f
    private var holdPitch = 0f

    override fun onEnable() {
        timer.reset()
        baseY = Int.MIN_VALUE
        placed.clear()
        lastPlaceTick = ticks - IDLE_TICKS
        lastSprintTick = ticks - IDLE_TICKS

        onEvent<MovementInputEvent> { event ->
            if (sprintPause.value || AntiCheatConfig.ncp) event.sprint = false

            val self = mc.player
            if (safeWalk.value && self != null && self.onGround() && event.hasInput && !event.sneak) {
                val (dx, dz) = Edges.nextStep(self, event.forward, event.sideways)
                val world = mc.level
                if (world != null && Edges.wouldFall(self, dx, dz) && findBlockSlot(world, self) >= 0) {
                    // Nothing under the next step yet: stop at the edge the vanilla way until it is placed.
                    event.sneak = true
                    event.sprint = false
                }
            }

            if (!tower.value || !event.jump) return@onEvent

            val player = mc.player ?: return@onEvent
            val world = mc.level ?: return@onEvent

            if (!player.onGround()) return@onEvent
            if (world.getBlockState(player.blockPosition().below()).canBeReplaced()) return@onEvent

            player.deltaMovement = Vec3(0.0, towerSpeed.value.toDouble(), 0.0)
        }

        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent
            val ncp = AntiCheatConfig.ncp

            ticks++
            if (player.isSprinting) lastSprintTick = ticks
            // NoCheatPlus's Scaffold check cancels the next place if the yaw jumps over 90 degrees the tick after one.
            if (ncp && ticks - lastPlaceTick in 1..NCP_HOLD_TICKS) {
                RotationManager.submit(this, holdYaw, holdPitch, ROTATION_PRIORITY, turnSpeed())
            }

            if (!timer.passed(delay.value.toLong())) return@onEvent

            val slot = findBlockSlot(world, player)
            if (slot < 0) {
                RotationManager.withdraw(this)
                return@onEvent
            }

            if (shape.value == 1) {
                if (placeCarpet(world, player, slot, ncp)) timer.reset()
                return@onEvent
            }

            val target = pickTarget(world, player) ?: return@onEvent
            val placement = BlockPlacer.resolve(world, player, target) ?: return@onEvent
            if (ncp && !ncpReady(player, placement)) return@onEvent
            if (render.value) placed.addLast(target to System.currentTimeMillis())

            // NoCheatPlus's ToolSwitch refuses the next place if the slot has moved by its check two server ticks
            // later. Silent swaps keep the slot on the server through it; visible ones keep the block in hand.
            val holdInHand = ncp && !InventoryManager.silentSwaps
            if (holdInHand) InventoryManager.holdSlot(this, slot)
            BlockPlacer.submit(
                owner = this,
                target = placement,
                hand = InteractionHand.MAIN_HAND,
                mode = if (mode.value == 0) PlaceMode.STRICT else PlaceMode.PACKET,
                priority = ROTATION_PRIORITY,
                speed = turnSpeed(),
                silentSlot = if (holdInHand) null else slot,
                onPlaced = { markPlaced() },
            )

            timer.reset()
        }
    }

    /** Floors the layer under the feet nearest first, up to Per Tick blocks, each against a neighbour. True when any went. */
    private fun placeCarpet(
        world: Level,
        player: LocalPlayer,
        slot: Int,
        ncp: Boolean,
    ): Boolean {
        var floorY = player.blockPosition().below().y
        if (keepY.value) {
            if (baseY == Int.MIN_VALUE || (mc.options.keyJump.isDown && tower.value)) baseY = floorY
            if (floorY > baseY) floorY = baseY
        } else {
            baseY = Int.MIN_VALUE
        }

        val order = CarpetFloor.order(Vec3(player.x, player.eyeY, player.z), floorY, player.blockInteractionRange())
        val holdInHand = ncp && !InventoryManager.silentSwaps
        if (holdInHand) InventoryManager.holdSlot(this, slot)
        val silentSlot = if (holdInHand) null else slot
        // One click a tick where the server refuses a second on the same movement packet, and where NoCheatPlus spaces them.
        val limit = if (ncp || AntiCheatConfig.singleActionPerTick) 1 else perTick.value
        val instant = mode.value == 1 && !AntiCheatConfig.aimedPlacements
        val skipped = HashSet<BlockPos>()
        var count = 0

        while (count < limit) {
            val spot =
                CarpetFloor.next(
                    order,
                    { it !in skipped && BlockPlacer.canOccupy(world, it) },
                    { !world.getBlockState(it).let { state -> state.isAir || state.canBeReplaced() || !state.fluidState.isEmpty } },
                ) ?: break
            val placement = BlockPlacer.resolve(world, player, spot)
            if (placement == null) {
                skipped += spot
                continue
            }
            if (count == 0 && ncp && !ncpReady(player, placement)) return false

            if (instant || BlockPlacer.heldLookCovers(player, placement)) {
                // The block shows at once on this side, so the next spot can lean on it.
                if (render.value) placed.addLast(spot to System.currentTimeMillis())
                BlockPlacer.placeNow(this, placement, look = instant, silentSlot = silentSlot, onPlaced = { markPlaced() })
                count++
                continue
            }
            // Strict: turn to the nearest spot and wait for the server to hold the look; the rest follow once it covers them.
            if (render.value) placed.addLast(spot to System.currentTimeMillis())
            BlockPlacer.submit(
                owner = this,
                target = placement,
                mode = PlaceMode.STRICT,
                priority = ROTATION_PRIORITY,
                speed = turnSpeed(),
                silentSlot = silentSlot,
                onPlaced = { markPlaced() },
            )
            return true
        }

        return count > 0
    }

    override fun onRegister() {
        // Drawn from a persistent listener so the fade finishes after the module is off.
        EventBus.on<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || placed.isEmpty()) return@on
            val now = System.currentTimeMillis()
            while (placed.isNotEmpty() && now - placed.first().second > FADE_MS) placed.removeFirst()
            if (placed.isEmpty()) return@on
            val rgb = renderColor.value.rgb
            val alpha = renderColor.value.a / 255f
            event.ctx.draw {
                for ((pos, at) in placed) BoxStyle.draw(this, AABB(pos), rgb, alpha * (1f - (now - at) / FADE_MS.toFloat()))
            }
        }
    }

    override fun onDisable() {
        RotationManager.withdraw(this)
        InventoryManager.releaseSlot(this)
        baseY = Int.MIN_VALUE
    }

    private fun turnSpeed(): Float = if (AntiCheatConfig.ncp) minOf(rotationSpeed.value, NCP_TURN) else rotationSpeed.value

    /** NoCheatPlus's Scaffold check on a place under the feet while looking steeply down: spaced out, and not sprinting. */
    private fun ncpReady(
        player: LocalPlayer,
        placement: PlacementTarget,
    ): Boolean {
        val (_, pitch) = RotationUtil.rotationsTo(Vec3(player.x, player.eyeY, player.z), placement.hit)
        if (abs(pitch) <= NCP_STEEP_PITCH) return true
        return ticks - lastPlaceTick >= NCP_PLACE_TICKS && ticks - lastSprintTick > NCP_SPRINT_TICKS
    }

    private fun markPlaced() {
        lastPlaceTick = ticks
        val look = RotationManager.heldLook() ?: return
        holdYaw = look.x
        holdPitch = look.y
    }

    /** The block under the feet first, then progressively further along the current heading. */
    private fun pickTarget(
        world: Level,
        player: LocalPlayer,
    ): BlockPos? {
        var feet = player.blockPosition().below()
        // Keep Y: the bridge stays at the height it started, whatever the jump does; towering resets it.
        if (keepY.value) {
            if (baseY == Int.MIN_VALUE || (mc.options.keyJump.isDown && tower.value)) baseY = feet.y
            if (feet.y > baseY) feet = BlockPos(feet.x, baseY, feet.z)
        } else {
            baseY = Int.MIN_VALUE
        }
        if (BlockPlacer.canOccupy(world, feet)) return feet

        val velocity = player.deltaMovement
        val length = sqrt(velocity.x * velocity.x + velocity.z * velocity.z)
        if (length < 1.0e-3) return null

        val stepX = velocity.x / length
        val stepZ = velocity.z / length

        for (step in 1..extend.value) {
            val ahead =
                BlockPos.containing(
                    player.x + stepX * step,
                    feet.y.toDouble(),
                    player.z + stepZ * step,
                )

            if (!BlockPlacer.canOccupy(world, ahead)) continue
            if (!player.isWithinBlockInteractionRange(ahead, 0.0)) continue

            return ahead
        }

        return null
    }

    /** A hotbar slot holding something safe to stand on. */
    private fun findBlockSlot(
        world: Level,
        player: LocalPlayer,
    ): Int {
        refreshList()
        var best = -1
        var bestCount = 0
        for (i in 0..8) {
            val stack = player.inventory.getItem(i)
            val item = stack.item
            if (item !is BlockItem) continue

            val block = item.block
            if (block is FallingBlock || block is BaseEntityBlock || block is TntBlock) continue

            val state = block.defaultBlockState()
            if (!Block.isShapeFullBlock(state.getCollisionShape(world, player.blockPosition()))) continue

            val id = BuiltInRegistries.BLOCK.getKey(block).toString()
            if (filter.value == 1 && id !in listed) continue
            if (filter.value == 2 && id in listed) continue

            if (!largestStack.value) return i
            if (stack.count > bestCount) {
                bestCount = stack.count
                best = i
            }
        }

        return best
    }

    private fun refreshList() {
        val raw = blocks.value
        if (raw == parsedFrom) return
        parsedFrom = raw
        listed =
            raw
                .split(',', ' ', ';')
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .map { if (':' in it) it else "minecraft:$it" }
                .toSet()
    }

    private companion object {
        const val PAGE_PLACE = "Place"
        const val PAGE_MOVE = "Move"
        const val PAGE_BLOCKS = "Blocks"

        const val ROTATION_PRIORITY = 15
        const val FADE_MS = 600L

        /** NCP averages the tick gaps between steep places with integer division and wants 2: a 3-tick gap, plus jitter. */
        const val NCP_PLACE_TICKS = 4L
        const val NCP_SPRINT_TICKS = 8L
        const val IDLE_TICKS = 1000L
        const val NCP_STEEP_PITCH = 68f
        const val NCP_TURN = 85f
        const val NCP_HOLD_TICKS = 2L
    }
}
