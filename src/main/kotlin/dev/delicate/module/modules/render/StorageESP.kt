package dev.delicate.module.modules.render

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.Appear
import dev.delicate.render.BoxStyle
import dev.delicate.render.CameraState
import dev.delicate.render.DrawScope
import dev.delicate.render.FrustumState
import dev.delicate.render.LabelLayout
import dev.delicate.render.Render2D
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.render.gpu.BoxMesh
import dev.delicate.render.scaleAround
import dev.delicate.util.DyeColors
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity
import net.minecraft.world.level.block.entity.BarrelBlockEntity
import net.minecraft.world.level.block.entity.ChestBlockEntity
import net.minecraft.world.level.block.entity.DispenserBlockEntity
import net.minecraft.world.level.block.entity.EnderChestBlockEntity
import net.minecraft.world.level.block.entity.HopperBlockEntity
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity
import net.minecraft.world.level.block.state.properties.ChestType
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.AABB
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Storage seen through walls: a soft fill, bright corner brackets, and a label. */
class StorageESP :
    Module(
        name = "StorageESP",
        description = "Highlights chests, shulkers and other storage through walls",
        category = Category.RENDER,
    ) {
    val page = pages(PAGE_TARGETS, PAGE_LABELS, PAGE_COLORS)

    val chests = bool("Chests", "Chests and trapped chests", true).on(page, PAGE_TARGETS)
    val enderChests = bool("Ender Chests", "Ender chests", true).on(page, PAGE_TARGETS)
    val barrels = bool("Barrels", "Barrels", true).on(page, PAGE_TARGETS)
    val shulkers = bool("Shulkers", "Shulker boxes", true).on(page, PAGE_TARGETS)
    val furnaces = bool("Furnaces", "Furnaces, blast furnaces and smokers", true).on(page, PAGE_TARGETS)
    val hoppers = bool("Hoppers", "Hoppers", false).on(page, PAGE_TARGETS)
    val dispensers = bool("Dispensers", "Dispensers and droppers", false).on(page, PAGE_TARGETS)

    val opened =
        enum("Opened", listOf(OPENED_SHOW, OPENED_DIM, OPENED_HIDE), 1, "Containers you have opened this session: drawn as usual, faded, or left out")
            .on(page, PAGE_TARGETS)

    val shapeOverride = enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape for these boxes, or the client's own").on(page, PAGE_TARGETS)

    val range = int("Range", "How far to look, in blocks", 128, 16, 192).on(page, PAGE_TARGETS)
    val labels = bool("Labels", "Name and distance on screen", true).on(page, PAGE_LABELS)
    val labelRange = int("Label Range", "How close a container must be for a label", 48, 4, 256).on(page, PAGE_LABELS) { labels.value }
    val labelScale = float("Label Scale", "Label size", 0.9f, 0.4f, 1.6f).on(page, PAGE_LABELS) { labels.value }
    val maxLabels =
        int("Max Labels", "Label only this many of the nearest containers; a stash of hundreds is unreadable and slow", 40, 1, 200)
            .on(page, PAGE_LABELS) { labels.value }

    val chestColor = color("Chest Color", default = ModColor(255, 190, 60, 255)).on(page, PAGE_COLORS)
    val trappedColor = color("Trapped Color", default = ModColor(255, 95, 95, 255)).on(page, PAGE_COLORS)
    val enderColor = color("Ender Color", default = ModColor(120, 90, 255, 255)).on(page, PAGE_COLORS)
    val barrelColor = color("Barrel Color", default = ModColor(205, 140, 60, 255)).on(page, PAGE_COLORS)
    val shulkerColor = color("Shulker Color", default = ModColor(190, 90, 230, 255)).on(page, PAGE_COLORS)
    val dyedShulkers = bool("Dyed Shulkers", "Colour a shulker box by its own dye", true).on(page, PAGE_COLORS) { shulkers.value }
    val furnaceColor = color("Furnace Color", default = ModColor(235, 120, 45, 255)).on(page, PAGE_COLORS)
    val hopperColor = color("Hopper Color", default = ModColor(150, 150, 160, 255)).on(page, PAGE_COLORS)
    val dispenserColor = color("Dispenser Color", default = ModColor(190, 100, 100, 255)).on(page, PAGE_COLORS)

    private class Target(
        val box: AABB,
        val rgb: Int,
        val alpha: Float,
        val name: String,
        /** Packed block position: what the appear animation is keyed by. */
        val key: Long,
    ) {
        /** The label as last built, rebuilt only when the rounded distance changes. */
        var labelMetres = -1
        var label = ""

        /** Squared distance this frame, for picking and ordering the labels. */
        var distanceSq = 0.0

        /** Where this frame's label sits on screen, once placed. */
        var screenX = 0f
        var screenY = 0f
    }

    private var cached = emptyList<Target>()
    private var cachedHash = 0L
    private val appear = Appear()

    private val mesh = BoxMesh("StorageESP")
    private var meshTargets: List<Target>? = null
    private val meshKeys = LongOpenHashSet()
    private var meshStyle = 0
    private var meshAge = 0
    private val cachedKeys = LongOpenHashSet()

    private var lastChunkX = Int.MIN_VALUE
    private var lastChunkZ = Int.MIN_VALUE
    private var ticksSinceScan = 0

    private val projected = FloatArray(2)

    /** Containers opened since joining, by dimension, as packed positions. */
    private val openedByLevel = HashMap<ResourceKey<Level>, LongOpenHashSet>()

    /** The block last right-clicked, and when: a container screen that follows it was opened from it. */
    private var usedPos: BlockPos? = null
    private var usedAt = 0L

    override fun onRegister() {
        watch(chests, enderChests, barrels, shulkers, furnaces, hoppers, dispensers, range, opened) { ticksSinceScan = RESCAN_INTERVAL_TICKS }
        EventBus.on<PacketSendEvent> { event ->
            val packet = event.packet as? ServerboundUseItemOnPacket ?: return@on
            usedPos = packet.hitResult.blockPos
            usedAt = System.currentTimeMillis()
        }
        EventBus.on<PacketReceiveEvent> { event ->
            if (event.packet !is ClientboundOpenScreenPacket) return@on
            val pos = usedPos ?: return@on
            if (System.currentTimeMillis() - usedAt > OPEN_WINDOW_MS) return@on
            usedPos = null
            mc.execute { markOpened(pos) }
        }
    }

    private fun markOpened(pos: BlockPos) {
        val world = mc.level ?: return
        val blockEntity = world.getBlockEntity(pos) ?: return
        // Your ender chest is the same wherever you open it.
        if (blockEntity is EnderChestBlockEntity || nameOf(blockEntity) == "Storage") return
        val set = openedByLevel.getOrPut(world.dimension()) { LongOpenHashSet() }
        set.add(pos.asLong())
        val state = world.getBlockState(pos)
        if (state.block is ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            set.add(pos.relative(ChestBlock.getConnectedDirection(state)).asLong())
        }
        if (enabled && opened.value != 0) rescan()
    }

    private val labelled = ArrayList<Target>(64)
    private val placed = ArrayList<Target>(64)
    private val layout = LabelLayout()
    private val nearestFirst = Comparator<Target> { a, b -> a.distanceSq.compareTo(b.distanceSq) }

    override fun onEnable() {
        onEvent<TickEvent> { maybeRescan() }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent

            val targets = cached
            if (targets.isEmpty()) return@onEvent

            val camPos = event.ctx.gameRenderer().mainCamera().position()
            val maxDistance = range.value.toDouble()
            val maxDistanceSq = maxDistance * maxDistance
            val shape = BoxStyle.shapeFor(shapeOverride.value)
            val gpu = BoxMesh.available

            appear.beginFrame()

            // Boxes in the GPU mesh cost nothing here; the rest (growing in, or settled since the last build) are drawn live.
            var waiting = 0
            val allMeshed = gpu && targets === meshTargets && meshKeys.size == targets.size
            if (!allMeshed) {
                event.ctx.draw {
                    for (target in targets) {
                        if (gpu && targets === meshTargets && target.key in meshKeys) continue
                        if (gpu && appear.settled(target.key)) waiting++
                        val distanceSq = target.box.center.distanceToSqr(camPos)
                        if (distanceSq > maxDistanceSq) continue
                        if (!FrustumState.isVisible(target.box)) continue

                        val strength = target.alpha * BoxStyle.fade(distanceSq, maxDistanceSq)
                        if (strength <= 0.01f) continue

                        drawTarget(this, target, strength, shape)
                    }
                }
            }

            if (gpu) {
                val style = BoxStyle.signature(shape)
                meshAge++
                val stale = targets !== meshTargets || style != meshStyle
                if (stale || (waiting > 0 && meshAge >= MESH_REBUILD_FRAMES)) rebuildMesh(targets, shape, style)
                mesh.queue(maxDistance)
            }

            appear.retain(cachedKeys)
        }

        onEvent<RenderHudEvent> { event -> drawLabels(event.context) }
    }

    override fun onDisable() = clearScan()

    override fun onReset(reason: ResetReason) {
        clearScan()
        if (reason == ResetReason.DISCONNECT) openedByLevel.clear()
    }

    // ---- world ----

    /** Puts every settled box into the GPU mesh; the ones still growing join a later build. */
    private fun rebuildMesh(
        targets: List<Target>,
        shape: BoxStyle.Shape,
        style: Int,
    ) {
        meshTargets = targets
        meshStyle = style
        meshAge = 0
        meshKeys.clear()
        val player = mc.player
        mesh.rebuild(player?.blockX ?: 0, player?.blockY ?: 0, player?.blockZ ?: 0) {
            for (target in targets) {
                if (!appear.settled(target.key)) continue
                meshKeys.add(target.key)
                BoxStyle.draw(this, target.box, target.rgb, target.alpha, shape, breathe = false)
            }
        }
    }

    private fun drawTarget(
        scope: DrawScope,
        target: Target,
        strength: Float,
        shape: BoxStyle.Shape,
    ) {
        val grow = appear.factor(target.key)
        BoxStyle.draw(scope, target.box.scaleAround(grow), target.rgb, strength * grow, shape)
    }

    // ---- labels ----

    private fun drawLabels(context: GuiGraphicsExtractor) {
        if (!labels.value || !CameraState.valid) return

        val targets = cached
        if (targets.isEmpty()) return

        val camPos = CameraState.cameraPos
        val font = mc.font
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        val limit = labelRange.value.toDouble()
        val limitSq = limit * limit

        labelled.clear()
        for (target in targets) {
            val distanceSq = target.box.center.distanceToSqr(camPos)
            if (distanceSq > limitSq) continue
            if (!FrustumState.isVisible(target.box)) continue
            target.distanceSq = distanceSq
            labelled.add(target)
        }
        labelled.sortWith(nearestFirst)

        // Nearest first, so a nearer label keeps its place and one it would cover is left out.
        val scale = labelScale.value
        layout.clear()
        placed.clear()
        for (target in labelled) {
            if (placed.size >= maxLabels.value) break
            if (labelAlpha(target, limitSq) < 8) continue
            val center = target.box.center
            val onScreen =
                CameraState.project(
                    (center.x - camPos.x).toFloat(),
                    (target.box.maxY + 0.15 - camPos.y).toFloat(),
                    (center.z - camPos.z).toFloat(),
                    screenW,
                    screenH,
                    projected,
                )
            if (!onScreen) continue

            val metres = sqrt(target.distanceSq).roundToInt()
            if (metres != target.labelMetres) {
                target.labelMetres = metres
                target.label = "${target.name}  ${metres}m"
            }
            val half = (font.fontWidth(target.label) / 2 + LABEL_PAD) * scale
            val x = projected[0]
            val y = projected[1]
            if (!layout.claim(x - half, y - (font.lineHeight + LABEL_PAD) * scale, x + half, y + scale)) continue
            target.screenX = x
            target.screenY = y
            placed.add(target)
        }

        // Farthest first, so the nearer labels are drawn over the ones behind them.
        for (index in placed.indices.reversed()) {
            val target = placed[index]
            val text = target.label
            val width = font.fontWidth(text)
            val alpha = labelAlpha(target, limitSq)

            val pose = context.pose()
            pose.pushMatrix()
            pose.translate(target.screenX, target.screenY)
            pose.scale(scale, scale)

            Render2D.roundedRect(context, -width / 2 - LABEL_PAD, -font.lineHeight - 2, width / 2 + LABEL_PAD, 1, 3, (alpha * 0.55f).roundToInt() shl 24)
            context.drawFontShadow(font, text, -width / 2, -font.lineHeight, (alpha shl 24) or target.rgb)

            pose.popMatrix()
        }
    }

    /** Nearer labels stay solid; the far ones thin out with the boxes. */
    private fun labelAlpha(
        target: Target,
        limitSq: Double,
    ): Int = (255 * BoxStyle.fade(target.distanceSq, limitSq)).roundToInt().coerceIn(0, 255)

    // ---- scanning ----

    private fun clearScan() {
        cached = emptyList()
        cachedHash = 0L
        mesh.close()
        meshTargets = null
        meshKeys.clear()
        appear.clear()
        cachedKeys.clear()
        lastChunkX = Int.MIN_VALUE
        lastChunkZ = Int.MIN_VALUE
        ticksSinceScan = 0
    }

    private fun maybeRescan() {
        val player = mc.player ?: return

        val cx = player.chunkPosition().x
        val cz = player.chunkPosition().z
        ticksSinceScan++

        val moved = cx != lastChunkX || cz != lastChunkZ
        val stale = ticksSinceScan >= RESCAN_INTERVAL_TICKS

        if (!moved && !stale) return

        lastChunkX = cx
        lastChunkZ = cz
        ticksSinceScan = 0

        rescan()
    }

    private fun rescan() {
        val world = mc.level ?: return
        val player = mc.player ?: return

        val radius =
            mc.options
                .renderDistance()
                .get()
                .coerceAtMost(12)
                .coerceAtMost((range.value shr 4) + 1)
        val centerX = player.chunkPosition().x
        val centerZ = player.chunkPosition().z

        val results = ArrayList<Target>(64)
        val openedHere = openedByLevel[world.dimension()]
        val doubles = LongOpenHashSet()

        for (cx in centerX - radius..centerX + radius) {
            for (cz in centerZ - radius..centerZ + radius) {
                val chunk = world.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) ?: continue

                for ((pos, blockEntity) in chunk.blockEntities) {
                    val colour =
                        when {
                            blockEntity is TrappedChestBlockEntity && chests.value -> trappedColor.value
                            blockEntity is ChestBlockEntity && chests.value -> chestColor.value
                            blockEntity is EnderChestBlockEntity && enderChests.value -> enderColor.value
                            blockEntity is BarrelBlockEntity && barrels.value -> barrelColor.value
                            blockEntity is ShulkerBoxBlockEntity && shulkers.value -> shulkerColor.value
                            blockEntity is AbstractFurnaceBlockEntity && furnaces.value -> furnaceColor.value
                            blockEntity is HopperBlockEntity && hoppers.value -> hopperColor.value
                            blockEntity is DispenserBlockEntity && dispensers.value -> dispenserColor.value
                            else -> continue
                        }
                    val rgb = if (blockEntity is ShulkerBoxBlockEntity) shulkerRgb(world, pos) else colour.rgb

                    val state = blockEntity.blockState
                    var box = state.getShape(world, pos).bounds().move(pos)
                    var key = pos.asLong()
                    // A double chest is one container: one box and one label, from whichever half is found first.
                    if (state.block is ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
                        val other = pos.relative(ChestBlock.getConnectedDirection(state))
                        val otherState = world.getBlockState(other)
                        if (otherState.block is ChestBlock) {
                            key = min(key, other.asLong())
                            if (!doubles.add(key)) continue
                            box = box.minmax(otherState.getShape(world, other).bounds().move(other))
                        }
                    }

                    val wasOpened = openedHere != null && pos.asLong() in openedHere
                    if (wasOpened && opened.value == 2) continue
                    val alpha = colour.a / 255f * if (wasOpened && opened.value == 1) OPENED_ALPHA else 1f
                    val name = if (wasOpened) "${nameOf(blockEntity)} (opened)" else nameOf(blockEntity)
                    results.add(Target(box, rgb, alpha, name, key))
                }
            }
        }

        // An unchanged scan keeps the old list, so the GPU mesh built from it stays.
        var hash = results.size.toLong()
        for (target in results) hash = (hash * 31 + target.key) * 31 + (target.rgb.toLong() shl 8) + (target.alpha * 255).toLong()
        if (hash == cachedHash && results.size == cached.size) return
        cachedHash = hash
        cached = results

        cachedKeys.clear()
        for (target in results) cachedKeys.add(target.key)
    }

    /** A dyed shulker box is drawn in its own colour, so a stash reads at a glance. */
    private fun shulkerRgb(
        world: Level,
        pos: BlockPos,
    ): Int {
        if (!dyedShulkers.value) return shulkerColor.value.rgb
        val block = world.getBlockState(pos).block as? ShulkerBoxBlock ?: return shulkerColor.value.rgb
        return block.color?.let { DyeColors.diffuse(it) and 0xFFFFFF } ?: shulkerColor.value.rgb
    }

    private fun nameOf(blockEntity: Any): String = when (blockEntity) {
        is TrappedChestBlockEntity -> "Trapped Chest"
        is ChestBlockEntity -> "Chest"
        is EnderChestBlockEntity -> "Ender Chest"
        is BarrelBlockEntity -> "Barrel"
        is ShulkerBoxBlockEntity -> "Shulker"
        is AbstractFurnaceBlockEntity -> "Furnace"
        is HopperBlockEntity -> "Hopper"
        is DispenserBlockEntity -> "Dispenser"
        else -> "Storage"
    }

    private companion object {
        const val PAGE_TARGETS = "Targets"
        const val PAGE_LABELS = "Labels"
        const val PAGE_COLORS = "Colors"

        const val OPENED_SHOW = "Show"
        const val OPENED_DIM = "Dim"
        const val OPENED_HIDE = "Hide"

        /** How much of its colour an opened container keeps when dimmed. */
        const val OPENED_ALPHA = 0.3f

        /** Room around a label's text, in label pixels. */
        const val LABEL_PAD = 3

        /** How soon after the click the container screen must open to count as that block's. */
        const val OPEN_WINDOW_MS = 1500L

        /** A second: a chest that comes into view should not wait two for its box. */
        const val RESCAN_INTERVAL_TICKS = 20

        /** Fewest frames between mesh builds while boxes are still settling in. */
        const val MESH_REBUILD_FRAMES = 20
    }
}
