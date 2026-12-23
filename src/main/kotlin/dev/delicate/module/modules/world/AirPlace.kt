package dev.delicate.module.modules.world

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.ColorMath
import dev.delicate.render.DrawScope
import dev.delicate.render.FrameClock
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.input.Keys
import dev.delicate.util.player.AirClick
import dev.delicate.util.player.AirTrial
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.BlockItem
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.shapes.Shapes
import java.awt.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Places the held block (or the offhand's) in empty air at the crosshair. While on, SelfTrap, AutoTrap and AutoWither
 * also use it for cells with nothing beside them, and it tracks what the server allows.
 */
class AirPlace :
    Module(
        name = "AirPlace",
        description = "Places blocks in mid-air where you look, and lets SelfTrap, AutoTrap and AutoWither work in the air (not Grim: AirLiquidPlace)",
        category = Category.WORLD,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_GENERAL, PAGE_RENDER)

    private val mode =
        enum(
            "Mode",
            listOf(MODE_SWAP, MODE_DIRECT, MODE_AUTO),
            0,
            "Swap hands the block to your offhand for the click and takes it back, as 2b2t clients do; " +
                "stock Grim still cancels it. Direct clicks with the block in your hand, for servers that don't check. " +
                "Auto follows the AntiCheat module's Placements and turns to the other way if the server refuses it. " +
                "A block already in your offhand is clicked from there either way. Nothing is placed while the " +
                "AntiCheat module's NoCheatPlus is on, since its Against check cancels every block placed on air",
        ).on(page, PAGE_GENERAL)

    private val distance =
        float("Distance", "How far from your eyes the block goes. Your reach still caps it", 4.5f, 1f, 5f).on(page, PAGE_GENERAL)

    private val delay = int("Delay", "Ticks between blocks while you hold use. Vanilla repeats every 4", 4, 0, 20).on(page, PAGE_GENERAL)

    private val render = bool("Render", "Outline where the block will go", true).on(page, PAGE_RENDER)

    private val shapeOverride =
        enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape for this box, or the client's own")
            .on(page, PAGE_RENDER) { render.value }

    private val lineWidth =
        float("Line Width", "Thickness of the edges", 2f, 1f, 6f)
            .on(page, PAGE_RENDER) { render.value && !fillOnly() }

    private val fill =
        int("Fill", "How solid the inside of the box is, as a percentage", 25, 0, 100)
            .on(page, PAGE_RENDER) { render.value && !fillOnly() }

    private val colorMode =
        enum("Color Mode", COLOR_MODES, COLOR_STATIC, "One colour, a rainbow running around the box, or a fade into a second colour")
            .on(page, PAGE_RENDER) { render.value }

    private val renderColor =
        color("Color", default = ModColor(r = 119, g = 68, b = 255, a = 140))
            .on(page, PAGE_RENDER) { render.value && colorMode.value != COLOR_RAINBOW }

    private val secondColor =
        color("Second Color", "Colour the gradient fades into", ModColor(r = 60, g = 220, b = 200, a = 140))
            .on(page, PAGE_RENDER) { render.value && colorMode.value == COLOR_GRADIENT }

    private val speed =
        float("Speed", "Turns around the box per second. Negative runs the other way", 0.5f, -2f, 2f)
            .on(page, PAGE_RENDER) { render.value && colorMode.value != COLOR_STATIC }

    private val spread =
        int("Spread", "How many times the colours go around the box. 0 changes the whole box at once", 1, 0, 4)
            .on(page, PAGE_RENDER) { render.value && colorMode.value != COLOR_STATIC }

    private val saturation =
        float("Saturation", "How vivid the rainbow is", 0.85f, 0f, 1f)
            .on(page, PAGE_RENDER) { render.value && colorMode.value == COLOR_RAINBOW }

    private val pulse =
        int("Pulse", "How much the brightness breathes, as a percentage. 0 keeps it steady", 0, 0, 100)
            .on(page, PAGE_RENDER) { render.value }

    private val smooth = bool("Smooth", "Slide the outline from one spot to the next", true).on(page, PAGE_RENDER) { render.value }

    /** The click that would place the block this tick, or null when there's nothing to place. */
    private var target: Click? = null
    private var cooldown = 0

    /** What this server makes of mid-air blocks, shared with the modules placing through this one. */
    private val trial = AirTrial()

    /** Until this tick the server may still show the swapped stack in your offhand after a Swap click. */
    private var swapSettlesAt = -1

    /** The box being drawn, chased toward the spot the block would go. */
    private var shown: AABB? = null
    private var shownPos: BlockPos? = null
    private var alpha = 0f

    /** Fade and slide run on elapsed time, so they settle the same at any frame rate. */
    private val clock = FrameClock()

    /** How far the colours have turned this frame. */
    private var phase = 0.0

    private val scratch = ModColor()

    override fun onEnable() {
        target = null
        cooldown = 0
        forgetServer()

        onEvent<PreTickEvent> { event ->
            if (cooldown > 0) cooldown--

            val player = event.mc.player
            val level = event.mc.level
            if (player != null && level != null) trial.judge(level, player, ::refused)

            val click = player?.let(::findTarget)
            target = click

            if (player == null || click == null) return@onEvent
            if (!event.mc.options.keyUse.isDown || cooldown > 0) return@onEvent

            if (place(player, click)) cooldown = delay.value
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            if (!render.value) {
                resetOutline()
                return@onEvent
            }

            val box = outline() ?: return@onEvent
            val strength = alpha * pulseFactor()

            event.ctx.draw { paint(this, box, strength) }
        }
    }

    override fun onDisable() {
        target = null
        resetOutline()
        forgetServer()
    }

    override fun onReset(reason: ResetReason) {
        target = null
        resetOutline()
        forgetServer()
    }

    private fun forgetServer() {
        trial.forgetCells()
        trial.forgetServer()
        swapSettlesAt = -1
    }

    /** Whether other modules can place in mid-air: this is on, and the server has not refused every way of clicking. */
    fun available(): Boolean = enabled && !AntiCheatConfig.ncp && trial.usable(way()) != null

    /**
     * The click for another module's cell: against a neighbouring block if there is one, else in mid-air. Null while
     * the answer to an earlier mid-air click is out. With this off or refused, null unless there is a neighbour.
     */
    fun clickFor(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): PlacementTarget? {
        val click = if (available()) trial.usable(way()) else null
        if (click == null) return BlockPlacer.resolveOrSupport(level, player, pos)
        BlockPlacer.resolve(level, player, pos)?.let { return it }
        if (!trial.mayClick(pos, click, player)) return null
        return BlockPlacer.resolveAir(level, player, pos, click, refusable = !trial.kept(click)) ?: BlockPlacer.resolveOrSupport(level, player, pos)
    }

    /** [target] went out for another module: a mid-air one is watched for the server's answer. */
    fun sent(
        level: Level,
        player: LocalPlayer,
        target: PlacementTarget,
    ) {
        val click = target.air ?: return
        trial.sent(target.pos, click, player.tickCount, shown = !level.getBlockState(target.pos).canBeReplaced())
    }

    /**
     * [pos] was emptied on purpose, as when a wither spawns, so it is not judged as the server taking a mid-air block
     * back. The cell still waits before another click.
     */
    fun cleared(pos: BlockPos) = trial.dug(pos)

    /** Whether this server has kept a block clicked into mid-air the way modules would click it now. */
    fun proven(): Boolean = available() && trial.usable(way())?.let(trial::kept) == true

    /**
     * Only [clickFor]'s mid-air click, for a module that has ruled out the blocks beside [pos]. Null while it can't go.
     */
    fun airClickFor(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): PlacementTarget? {
        val click = (if (available()) trial.usable(way()) else null) ?: return null
        if (!trial.mayClick(pos, click, player)) return null
        return BlockPlacer.resolveAir(level, player, pos, click, refusable = !trial.kept(click))
    }

    /** The way Mode asks for. */
    private fun way(): AirClick = when (mode.current) {
        MODE_DIRECT -> AirClick.DIRECT
        MODE_AUTO -> BlockPlacer.defaultAirClick()
        else -> AirClick.SWAP
    }

    /** The way the crosshair clicks: Auto turns to the other when the server refuses this one, the others stay as you set them. */
    private fun ownWay(): AirClick {
        val set = way()
        return if (mode.current == MODE_AUTO) trial.usable(set) ?: set else set
    }

    private class Click(
        val hit: BlockHitResult,
        val hand: InteractionHand,
    )

    /** The empty spot along the look, clicked where the look enters it. */
    private fun findTarget(player: LocalPlayer): Click? {
        val level = mc.level ?: return null

        if (mc.screen != null || player.isSpectator || player.isUsingItem) return null
        val hand = handFor(player) ?: return null

        // The crosshair is on a block or an entity, so vanilla handles the click.
        if (mc.hitResult?.type != HitResult.Type.MISS) return null

        // A module is steering the head, so the look the server gets isn't the crosshair.
        if (RotationManager.isActive() || RotationManager.spoofing) return null

        val eye = player.getEyePosition(1f)
        val look = player.getViewVector(1f)
        // Stop just short: at full reach along an axis the point sits on the far cell's edge, out of reach.
        val end = eye.add(look.scale(minOf(distance.value.toDouble(), player.blockInteractionRange()) - EDGE_MARGIN))
        val pos = BlockPos.containing(end)

        if (level.isOutsideBuildHeight(pos) || !level.worldBorder.isWithinBounds(pos)) return null
        if (!BlockPlacer.canOccupy(level, pos)) return null
        if (!player.isWithinBlockInteractionRange(pos, 0.0)) return null
        if (!trial.mayClick(pos, ownWay(), player)) return null

        // A torch, a flower or a carpet can't stand in mid-air: the game would refuse it, so don't send it.
        val block = (player.getItemInHand(hand).item as BlockItem).block
        if (!block.defaultBlockState().canSurvive(level, pos)) return null

        // Run on past the spot so the ray is sure to cross it.
        val hit = Shapes.block().clip(eye, end.add(look), pos) ?: return null
        return Click(hit, hand)
    }

    /** The hand holding a block: the main hand first, as vanilla, then the offhand. */
    private fun handFor(player: LocalPlayer): InteractionHand? {
        if (player.mainHandItem.item is BlockItem) return InteractionHand.MAIN_HAND

        // Just after a Swap click the server can briefly show the swapped stack in your offhand, and clicking then
        // would place what really sits there.
        if (player.tickCount <= swapSettlesAt) return null

        return InteractionHand.OFF_HAND.takeIf { player.offhandItem.item is BlockItem }
    }

    /** Sends the click. False when the limiter held it back. */
    private fun place(
        player: LocalPlayer,
        click: Click,
    ): Boolean {
        val level = mc.level ?: return false
        val gameMode = mc.gameMode ?: return false

        if (AntiCheatConfig.ncp || !PacketLedger.canPlace()) return false

        // A block in the offhand goes as it is; only one in the main hand gets swapped over.
        val way = ownWay()
        val swaps = way == AirClick.SWAP && click.hand == InteractionHand.MAIN_HAND
        if (swaps && !PacketLedger.canSend(PacketLedger.Category.ACTION, 2)) return false
        // Until the server has kept one, a Direct click from the main hand waits for its slot to settle, as Grim
        // resends that slot when it refuses the click ([InventoryManager.settled]).
        val refusable = !trial.kept(way)
        if (refusable && !swaps && click.hand == InteractionHand.MAIN_HAND) {
            if (!InventoryManager.settled(this, player.inventory.selectedSlot, retried = true)) return false
        }

        val result = BlockPlacer.clickAir(gameMode, player, click.hand, click.hit, way, refusable)
        if (swaps) swapSettlesAt = player.tickCount + SWAP_SETTLE + AirTrial.pingTicks(player)
        if (result.consumesAction()) Interactions.swingUse(player, click.hand)

        // Watch the block for the server's answer. One that falls was never the server's doing.
        val pos = click.hit.blockPos
        val state = level.getBlockState(pos)
        trial.sent(pos, way, player.tickCount, shown = result.consumesAction() && !state.canBeReplaced() && state.block !is FallingBlock)
        return true
    }

    /** The server has given up on [click]: says what that leaves. */
    private fun refused(click: AirClick) {
        val other = if (click == AirClick.DIRECT) MODE_SWAP else MODE_DIRECT
        say(
            when {
                trial.usable(way()) == null -> "The server takes back blocks placed in mid-air either way, so it does not allow AirPlace. Traps and AutoWither go back to building against blocks."
                mode.current == MODE_AUTO -> "The server keeps taking back blocks placed in mid-air this way, so Auto is trying $other."
                else -> "The server keeps taking back blocks placed in mid-air, so it may not allow AirPlace. Mode $other might work, and traps and AutoWither will try it."
            },
        )
    }

    private fun say(message: String) {
        mc.player?.displayClientMessage(Component.literal("§8[§5AirPlace§8] §r$message"), false)
    }

    private fun fillOnly(): Boolean = BoxStyle.shapeFor(shapeOverride.value) == BoxStyle.Shape.FILL

    private fun resetOutline() {
        shown = null
        shownPos = null
        alpha = 0f
        clock.reset()
    }

    /** Moves the drawn box toward the current spot and fades it in or out. Null when nothing shows. */
    private fun outline(): AABB? {
        clock.tick()
        val pos = target?.hit?.blockPos

        if (pos == null) {
            alpha = clock.approach(alpha, 0f, FADE_OUT_RATE)
            shownPos = null
            if (alpha <= 0.01f) shown = null
            return shown
        }

        alpha = clock.approach(alpha, 1f, FADE_IN_RATE)

        val box = AABB(pos)
        val from = shown
        val last = shownPos
        shown =
            if (!smooth.value || from == null || last == null || last.distSqr(pos) > SLIDE_LIMIT_SQ) {
                box
            } else {
                slide(from, box)
            }
        shownPos = pos
        return shown
    }

    private fun slide(
        from: AABB,
        to: AABB,
    ): AABB {
        // Snap once the gap is negligible, so the box never creeps forever.
        if (abs(from.minX - to.minX) + abs(from.minY - to.minY) + abs(from.minZ - to.minZ) < SNAP) return to

        // BlockHighlight's feel: a fixed share per frame at 60 Hz, scaled to the real frame time.
        val f = 1.0 - (1.0 - SLIDE_FRACTION).pow(clock.delta.toDouble() * REFERENCE_FPS)
        return AABB(
            from.minX + (to.minX - from.minX) * f,
            from.minY + (to.minY - from.minY) * f,
            from.minZ + (to.minZ - from.minZ) * f,
            from.maxX + (to.maxX - from.maxX) * f,
            from.maxY + (to.maxY - from.maxY) * f,
            from.maxZ + (to.maxZ - from.maxZ) * f,
        )
    }

    private fun pulseFactor(): Float {
        val depth = pulse.value / 100f
        if (depth <= 0f) return 1f
        val seconds = (System.nanoTime() % 4_000_000_000L) / 1.0e9
        return 1f - depth * (0.5f - 0.5f * sin(seconds * PI).toFloat())
    }

    /** Draws [box] the way this module's settings say, at [strength] (0 to 1). */
    private fun paint(
        scope: DrawScope,
        box: AABB,
        strength: Float,
    ) {
        if (strength <= 0.004f) return

        val shape = BoxStyle.shapeFor(shapeOverride.value)
        val drawn = box.deflate(BoxStyle.inset())
        phase = System.nanoTime() / 1.0e9 * speed.value

        val fillShare = if (shape == BoxStyle.Shape.FILL) 1f else fill.value / 100f
        if (fillShare > 0f && shade(0.0, strength * fillShare)) scope.filledBox(drawn, scratch)
        if (shape == BoxStyle.Shape.FILL) return

        val edge = strength * BoxStyle.outlineStrength()
        val width = lineWidth.value

        if (colorMode.value == COLOR_STATIC) {
            // One colour: the plain box, no need to cut the edges up.
            if (!shade(0.0, edge)) return
            if (shape.drawsOutline) scope.outlineBox(drawn, scratch, width)
            if (shape.drawsCorners) BoxStyle.corners(scope, drawn, width, scratch)
            return
        }

        if (shape.drawsOutline) edges(scope, drawn, width, edge)
        if (shape.drawsCorners) corners(scope, drawn, width, edge)
    }

    /** The twelve edges, each cut into short lengths so the colour can change along it. */
    private fun edges(
        scope: DrawScope,
        box: AABB,
        width: Float,
        strength: Float,
    ) {
        val x1 = box.minX
        val y1 = box.minY
        val z1 = box.minZ
        val x2 = box.maxX
        val y2 = box.maxY
        val z2 = box.maxZ

        for (y in doubleArrayOf(y1, y2)) {
            stroke(scope, box, x1, y, z1, x2, y, z1, 1f, 0f, 0f, EDGE_PIECES, width, strength)
            stroke(scope, box, x2, y, z1, x2, y, z2, 0f, 0f, 1f, EDGE_PIECES, width, strength)
            stroke(scope, box, x2, y, z2, x1, y, z2, 1f, 0f, 0f, EDGE_PIECES, width, strength)
            stroke(scope, box, x1, y, z2, x1, y, z1, 0f, 0f, 1f, EDGE_PIECES, width, strength)
        }
        stroke(scope, box, x1, y1, z1, x1, y2, z1, 0f, 1f, 0f, EDGE_PIECES, width, strength)
        stroke(scope, box, x2, y1, z1, x2, y2, z1, 0f, 1f, 0f, EDGE_PIECES, width, strength)
        stroke(scope, box, x2, y1, z2, x2, y2, z2, 0f, 1f, 0f, EDGE_PIECES, width, strength)
        stroke(scope, box, x1, y1, z2, x1, y2, z2, 0f, 1f, 0f, EDGE_PIECES, width, strength)
    }

    /** Brackets at the eight corners, as long as the client's own. */
    private fun corners(
        scope: DrawScope,
        box: AABB,
        width: Float,
        strength: Float,
    ) = BoxStyle.cornerStrokes(box) { ax, ay, az, bx, by, bz, nx, ny, nz ->
        stroke(scope, box, ax, ay, az, bx, by, bz, nx, ny, nz, CORNER_PIECES, width, strength)
    }

    /** A line from a to b in [pieces] lengths, each coloured for where it sits around [box]. */
    private fun stroke(
        scope: DrawScope,
        box: AABB,
        ax: Double,
        ay: Double,
        az: Double,
        bx: Double,
        by: Double,
        bz: Double,
        nx: Float,
        ny: Float,
        nz: Float,
        pieces: Int,
        width: Float,
        strength: Float,
    ) {
        for (i in 0 until pieces) {
            val from = i.toDouble() / pieces
            val to = (i + 1).toDouble() / pieces
            val mid = (from + to) / 2

            if (!shade(around(box, ax + (bx - ax) * mid, ay + (by - ay) * mid, az + (bz - az) * mid), strength)) continue

            scope.lineWithNormal(
                ax + (bx - ax) * from,
                ay + (by - ay) * from,
                az + (bz - az) * from,
                ax + (bx - ax) * to,
                ay + (by - ay) * to,
                az + (bz - az) * to,
                nx,
                ny,
                nz,
                scratch,
                width,
            )
        }
    }

    /** Where a point sits around [box], as turns. */
    private fun around(
        box: AABB,
        x: Double,
        y: Double,
        z: Double,
    ): Double {
        val side = atan2(z - (box.minZ + box.maxZ) / 2, x - (box.minX + box.maxX) / 2) / (2 * PI) + 0.5
        val height = (y - box.minY) / (box.maxY - box.minY).coerceAtLeast(1.0e-6)
        return side + height * RISE
    }

    /** Puts the colour at [turns] around the box into [scratch], at [strength]. */
    private fun shade(
        turns: Double,
        strength: Float,
    ): Boolean {
        val alpha =
            when (colorMode.value) {
                COLOR_RAINBOW -> {
                    val hue = wrap(turns * spread.value - phase).toFloat()
                    val rgb = Color.HSBtoRGB(hue, saturation.value, 1f)
                    scratch.r = rgb shr 16 and 0xFF
                    scratch.g = rgb shr 8 and 0xFF
                    scratch.b = rgb and 0xFF
                    255
                }

                COLOR_GRADIENT -> {
                    // There and back, so the two colours meet without a seam.
                    val w = (1.0 - abs(2.0 * wrap(turns * spread.value - phase) - 1.0)).toFloat()
                    val from = renderColor.value
                    val to = secondColor.value
                    scratch.r = ColorMath.channel(from.r, to.r, w)
                    scratch.g = ColorMath.channel(from.g, to.g, w)
                    scratch.b = ColorMath.channel(from.b, to.b, w)
                    ColorMath.channel(from.a, to.a, w)
                }

                else -> {
                    val color = renderColor.value
                    scratch.r = color.r
                    scratch.g = color.g
                    scratch.b = color.b
                    color.a
                }
            }

        scratch.a = (alpha * strength).roundToInt().coerceIn(0, 255)
        return scratch.a >= 1
    }

    private fun wrap(turns: Double): Double = ((turns % 1.0) + 1.0) % 1.0

    private companion object {
        const val PAGE_GENERAL = "General"
        const val PAGE_RENDER = "Render"

        const val MODE_SWAP = "Swap"
        const val MODE_DIRECT = "Direct"
        const val MODE_AUTO = "Auto"

        /** How far short of the full distance the spot is taken, so it never lands on a cell's far edge. */
        const val EDGE_MARGIN = 1.0e-3

        /** Ticks, on top of your ping, for the server's view of your hands to settle after a Swap click. */
        const val SWAP_SETTLE = 5

        val COLOR_MODES = listOf("Static", "Rainbow", "Gradient")
        const val COLOR_STATIC = 0
        const val COLOR_RAINBOW = 1
        const val COLOR_GRADIENT = 2

        /** Lengths each edge is cut into when the colour runs along it. */
        const val EDGE_PIECES = 8
        const val CORNER_PIECES = 2

        /** Extra turn the colours make from the bottom of the box to the top. */
        const val RISE = 0.25

        /** A jump of more than a few blocks cuts instead of sliding across the world. */
        const val SLIDE_LIMIT_SQ = 36.0
        const val SNAP = 0.01

        /** Share of the gap closed per frame at [REFERENCE_FPS], as BlockHighlight's default. */
        const val SLIDE_FRACTION = 0.45
        const val REFERENCE_FPS = 60.0

        /** BlockHighlight's fade rates: 0.25 and 0.35 per frame at 60 Hz. */
        const val FADE_OUT_RATE = 17.3f
        const val FADE_IN_RATE = 25.8f
    }
}
