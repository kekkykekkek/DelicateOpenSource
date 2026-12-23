package dev.delicate.module.modules.render

import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.CameraState
import dev.delicate.render.ColorSource
import dev.delicate.render.Render2D
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.Holes
import dev.delicate.util.entity.PopTracker
import dev.delicate.util.input.Keys
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.TextColor
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.Pose
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.ItemUseAnimation
import net.minecraft.world.level.GameType
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import java.util.UUID
import kotlin.math.roundToInt

class Nametags :
    Module(
        name = "Nametags",
        description = "Gear, durability, health, pops and ping over players' heads",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_GENERAL, PAGE_INFO, PAGE_ITEMS, PAGE_LOOK)

    val range = int("Range", "How far away a tag still shows, in blocks", 96, 8, 256).on(page, PAGE_GENERAL)
    val scale = float("Scale", "Tag size", 1.15f, 0.4f, 3f).on(page, PAGE_GENERAL)
    val distanceScaling = bool("Shrink With Distance", "Make far tags smaller so near ones stand out", true).on(page, PAGE_GENERAL)
    val minScale = float("Min Scale", "Smallest a far tag gets", 0.7f, 0.2f, 1f).on(page, PAGE_GENERAL) { distanceScaling.value }
    val fade = bool("Fade", "Fade tags out toward the edge of the range", true).on(page, PAGE_GENERAL)
    val self = bool("Self", "Show a tag over yourself. Third person only, by nature", false).on(page, PAGE_GENERAL)
    val invisible = bool("Invisible", "Tag players under invisibility too", true).on(page, PAGE_GENERAL)

    val style = enum("Style", STYLES, STYLE_DELICATE, "Delicate: a rounded panel with a shadow. Flat: a square panel with a hairline border").on(page, PAGE_GENERAL)

    val health = bool("Health", "Health value beside the name", true).on(page, PAGE_INFO)
    val healthFormat =
        enum("Health Format", listOf("Whole", "Decimal"), 0, "36, or 36.5: health and absorption together").on(page, PAGE_INFO) { health.value }
    val gameMode = bool("Game Mode", "[S], [C] or [A] for survival, creative or adventure", true).on(page, PAGE_INFO)
    val entityId = bool("Entity ID", "The player's entity id, for commands and debugging", false).on(page, PAGE_INFO)
    val healthBar = bool("Health Bar", "A bar under the name", true).on(page, PAGE_INFO)
    val absorption = bool("Absorption", "Show absorption on the end of the bar", true).on(page, PAGE_INFO) { healthBar.value }
    val drain = bool("Damage Trail", "Leave a draining ghost where health was", true).on(page, PAGE_INFO) { healthBar.value }
    val distance = bool("Distance", "How far away they are", true).on(page, PAGE_INFO)
    val ping = bool("Ping", "Their latency, in milliseconds", true).on(page, PAGE_INFO)
    val pops = bool("Pops", "How many totems they have popped", true).on(page, PAGE_INFO)
    val status =
        bool(
            "Status",
            "Burrow when they stand inside a block, Phase when they are part way into a wall, Hole when blast-proof blocks " +
                "ring their feet, Crawl when they cannot stand up, Eat while they eat",
            true,
        ).on(page, PAGE_INFO)

    val items = bool("Items", "Armour and held items", true).on(page, PAGE_ITEMS)
    val armor = bool("Armour", "The four armour slots", true).on(page, PAGE_ITEMS) { items.value }
    val held = bool("Held", "Main hand", true).on(page, PAGE_ITEMS) { items.value }
    val offhand = bool("Offhand", "Off hand", true).on(page, PAGE_ITEMS) { items.value }
    val itemName = bool("Item Name", "Name the item in their main hand above the gear", true).on(page, PAGE_ITEMS) { items.value }

    val durability = bool("Durability", "How worn each piece is", true).on(page, PAGE_ITEMS) { items.value }
    val durabilityStyle =
        enum(
            "Durability Style",
            DURABILITY_STYLES,
            DURABILITY_PERCENT,
            "A percentage above each piece, a wear bar under it, or both",
        ).on(page, PAGE_ITEMS) { items.value && durability.value }

    val enchants = bool("Enchants", "Short enchantment tags under each piece", true).on(page, PAGE_ITEMS) { items.value }

    val background = bool("Background", "Draw the panel behind the name", true).on(page, PAGE_LOOK)
    val border = bool("Border", "Outline the panel", true).on(page, PAGE_LOOK) { background.value }
    val friendBorder =
        bool("Friend Border", "Outline a friend's or an enemy's panel in Friend or Enemy Color", true).on(page, PAGE_LOOK) { background.value }
    val targetAccent = bool("Target Accent", "Light up the panel of your current target", true).on(page, PAGE_LOOK)

    val nameColor = color("Name Color", default = ModColor(255, 255, 255, 255)).on(page, PAGE_LOOK)
    val friendColor = color("Friend Color", default = ModColor(95, 235, 140, 255), sync = ColorSource.FRIEND).on(page, PAGE_LOOK)
    val enemyColor = color("Enemy Color", default = ModColor(255, 110, 20, 255), sync = ColorSource.ENEMY).on(page, PAGE_LOOK)
    val targetColor = color("Target Color", default = ModColor(150, 110, 255, 255), sync = ColorSource.TARGET).on(page, PAGE_LOOK)
    val bgColor = color("Background Color", default = ModColor(10, 10, 18, 190)).on(page, PAGE_LOOK)
    val borderColor = color("Border Color", default = ModColor(60, 45, 110, 200)).on(page, PAGE_LOOK)

    /** Reused across frames; the draw loop runs for every visible player, every frame. */
    private val targets = ArrayList<AbstractClientPlayer>(16)
    private val projected = FloatArray(2)
    private val itemBuffer = ArrayList<ItemStack>(6)

    /** Each piece's enchant lines, in [itemBuffer]'s order, wrapped to its cell by [layoutEnchants]. */
    private val enchantLines = ArrayList<List<String>>(6)
    private val statBuffer = ArrayList<Stat>(6)

    /** Width of one piece's column in the gear row, set while measuring each tag. */
    private var cell = ITEM
    private val ghosts = HashMap<UUID, Ghost>()
    private var sortOrigin: Vec3 = Vec3.ZERO

    private class Ghost(
        var health: Float,
        var at: Long,
    )

    /** Farthest first, so nearer tags are drawn last and end up on top. */
    private val farthestFirst =
        Comparator<AbstractClientPlayer> { a, b ->
            b.distanceToSqr(sortOrigin).compareTo(a.distanceToSqr(sortOrigin))
        }

    override fun onEnable() {
        onEvent<RenderHudEvent> { event -> render(event.context) }
    }

    override fun onDisable() = ghosts.clear()

    override fun onReset(reason: ResetReason) = ghosts.clear()

    private fun render(context: GuiGraphicsExtractor) {
        val world = mc.level ?: return
        val me = mc.player ?: return
        if (!CameraState.valid) return

        val font = mc.font
        val camPos = CameraState.cameraPos
        val tickDelta = CameraState.tickDelta
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        val limit = range.value.toDouble()
        val limitSq = limit * limit

        targets.clear()
        for (player in world.players()) {
            if (player === me && !showSelf()) continue
            if (!player.isAlive || player.isSpectator) continue
            if (player.isInvisible && !invisible.value) continue
            if (player.distanceToSqr(camPos) > limitSq) continue
            targets.add(player)
        }
        if (targets.isEmpty()) return

        sortOrigin = camPos
        targets.sortWith(farthestFirst)

        for (player in targets) {
            val pos = player.getPosition(tickDelta)
            val x = (pos.x - camPos.x).toFloat()
            val y = (pos.y - camPos.y).toFloat() + player.bbHeight + 0.35f
            val z = (pos.z - camPos.z).toFloat()
            if (!CameraState.project(x, y, z, screenW, screenH, projected)) continue

            val cameraSq = player.distanceToSqr(camPos)
            val playerSq = me.distanceToSqr(player)
            draw(context, font, player, projected[0], projected[1], cameraSq, playerSq, limitSq)
        }
    }

    // ---- one tag ----

    private fun draw(
        context: GuiGraphicsExtractor,
        font: Font,
        player: AbstractClientPlayer,
        sx: Float,
        sy: Float,
        cameraSq: Double,
        playerSq: Double,
        limitSq: Double,
    ) {
        val fraction = (cameraSq / limitSq).coerceIn(0.0, 1.0)
        val alpha = if (!fade.value || fraction < FADE_START) 1f else ((1.0 - fraction) / (1.0 - FADE_START)).toFloat()
        if (alpha <= 0.02f) return

        val size = scale.value * if (distanceScaling.value) shrink(fraction) else 1f

        collectItems(player)
        val relation =
            when {
                FriendManager.isFriend(player.uuid) -> friendColor.value.argb
                EnemyManager.isEnemy(player.uuid) -> enemyColor.value.argb
                else -> null
            }
        val isTarget = targetAccent.value && CombatManager.isTarget(player)

        // ---- measure, top row down ----
        val label = if (itemName.value) heldItemName(player) else null
        val labelW = if (label == null) 0 else (font.fontWidth(label) * LABEL_SCALE).roundToInt()
        val labelH = if (label == null) 0 else (font.lineHeight * LABEL_SCALE).roundToInt() + LABEL_GAP

        val showPercent = durability.value && durabilityStyle.value != DURABILITY_BAR
        val showBar = durability.value && durabilityStyle.value != DURABILITY_PERCENT
        val hasWear = itemBuffer.any { it.maxDamage > 0 }
        val percentH = if (showPercent && hasWear) (font.lineHeight * PERCENT_SCALE).roundToInt() + PERCENT_GAP else 0

        cell = if (percentH > 0) maxOf(ITEM, (font.fontWidth(WIDEST_PERCENT) * PERCENT_SCALE).roundToInt()) else ITEM
        val itemsW = if (itemBuffer.isEmpty()) 0 else itemBuffer.size * (cell + ITEM_GAP) - ITEM_GAP
        val itemsH = if (itemBuffer.isEmpty()) 0 else ITEM
        // After the cell is known: each piece's tags wrap to its width.
        val enchantRows = layoutEnchants(font)
        val enchantH = if (enchantRows > 0) (font.lineHeight * ENCHANT_SCALE * enchantRows).roundToInt() + ENCHANT_GAP else 0
        val gearGap = if (itemBuffer.isEmpty()) 0 else ROW_GAP

        val name = displayName(player)
        val nameWidth = font.fontWidth(name)
        val hp = player.health + player.absorptionAmount
        val stats = statsFor(player, playerSq, hp)
        val statsWidth = if (stats.isEmpty()) 0 else stats.sumOf { font.fontWidth(it.text) + STAT_GAP } + GAP - STAT_GAP

        val rowW = maxOf(nameWidth + statsWidth, MIN_WIDTH)
        val panelW = rowW + PAD * 2
        val panelH = PAD * 2 + font.lineHeight + if (healthBar.value) BAR_GAP + BAR_HEIGHT else 0

        val blockW = maxOf(panelW, itemsW, labelW)
        val blockH = labelH + percentH + itemsH + enchantH + gearGap + panelH

        // ---- draw ----
        val pose = context.pose()
        pose.pushMatrix()
        pose.translate(sx, sy)
        pose.scale(size, size)
        pose.translate(-blockW / 2f, -blockH.toFloat())

        var y = 0

        if (label != null) {
            scaledText(context, font, label, (blockW - labelW) / 2f, y.toFloat(), LABEL_SCALE, scaled(labelArgb(player), alpha))
            y += labelH
        }

        val itemsX = (blockW - itemsW) / 2

        if (percentH > 0) {
            drawPercents(context, font, itemsX, y, alpha)
            y += percentH
        }

        if (itemBuffer.isNotEmpty()) {
            drawItems(context, font, itemsX, y, showBar, alpha)
            y += ITEM

            if (enchantH > 0) {
                drawEnchants(context, font, itemsX, y, alpha)
                y += enchantH
            }

            y += ROW_GAP
        }

        drawPanel(context, font, player, (blockW - panelW) / 2, y, panelW, panelH, rowW, name, nameWidth, stats, relation, isTarget, alpha)

        pose.popMatrix()
    }

    @Suppress("LongParameterList")
    private fun drawPanel(
        context: GuiGraphicsExtractor,
        font: Font,
        player: AbstractClientPlayer,
        x: Int,
        y: Int,
        panelW: Int,
        panelH: Int,
        rowW: Int,
        name: String,
        nameWidth: Int,
        stats: List<Stat>,
        /** Friend Color for a friend, Enemy Color for an enemy, null for anyone else. */
        relation: Int?,
        isTarget: Boolean,
        alpha: Float,
    ) {
        if (background.value) {
            val flat = style.value == STYLE_FLAT
            val radius = if (flat) 0 else RADIUS
            if (!flat) Render2D.roundedShadow(context, x - 1, y - 1, x + panelW + 1, y + panelH + 1, RADIUS, scaled(SHADOW, alpha))
            Render2D.roundedRect(context, x, y, x + panelW, y + panelH, radius, scaled(bgColor.value.argb, alpha))
            if (border.value || (relation != null && friendBorder.value)) {
                val edge =
                    when {
                        isTarget -> targetColor.value.argb
                        relation != null && friendBorder.value -> relation
                        else -> borderColor.value.argb
                    }
                Render2D.roundedOutline(context, x, y, x + panelW, y + panelH, radius, scaled(edge, alpha))
            }
        }

        val textX = x + PAD
        var textY = y + PAD

        val nameArgb =
            scaled(
                when {
                    relation != null -> relation
                    isTarget -> targetColor.value.argb
                    else -> nameColor.value.argb
                },
                alpha,
            )
        context.drawFontShadow(font, name, textX, textY, nameArgb)

        var statX = textX + nameWidth + GAP
        for (stat in stats) {
            context.drawFontShadow(font, stat.text, statX, textY, scaled(stat.color, alpha))
            statX += font.fontWidth(stat.text) + STAT_GAP
        }
        textY += font.lineHeight

        if (healthBar.value) {
            drawHealthBar(context, player, textX, textY + BAR_GAP, rowW, alpha)
        }
    }

    private fun showSelf(): Boolean = self.value && !mc.options.cameraType.isFirstPerson

    /** NameProtect owns what a tag is allowed to say, so the tag asks rather than assumes. */
    private fun displayName(player: AbstractClientPlayer): String {
        val actual = player.name.string
        val protect = ModuleManager.get<NameProtect>() ?: return actual
        if (!protect.nametags.value) return actual
        return protect.displayName(player.uuid, actual)
    }

    private fun drawHealthBar(
        context: GuiGraphicsExtractor,
        player: AbstractClientPlayer,
        x: Int,
        y: Int,
        width: Int,
        alpha: Float,
    ) {
        val max = player.maxHealth.coerceAtLeast(1f)
        val live = player.health.coerceIn(0f, max)
        val extra = if (absorption.value) player.absorptionAmount else 0f

        Render2D.roundedRect(context, x, y, x + width, y + BAR_HEIGHT, BAR_RADIUS, scaled(BAR_TRACK, alpha))

        val ghost = ghostFor(player, live)
        if (drain.value && ghost > live) {
            val ghostW = (width * (ghost / max)).roundToInt().coerceIn(0, width)
            Render2D.roundedRect(context, x, y, x + ghostW, y + BAR_HEIGHT, BAR_RADIUS, scaled(GHOST, alpha))
        }

        val liveW = (width * (live / max)).roundToInt().coerceIn(0, width)
        if (liveW > 0) {
            Render2D.roundedRect(context, x, y, x + liveW, y + BAR_HEIGHT, BAR_RADIUS, scaled(healthArgb(live / max), alpha))
        }

        if (extra > 0f) {
            val extraW = (width * (extra / max)).roundToInt().coerceIn(1, width)
            val start = (x + liveW).coerceAtMost(x + width - extraW)
            Render2D.rect(context, start, y, start + SPLIT, y + BAR_HEIGHT, scaled(BAR_SPLIT, alpha))
            Render2D.roundedRect(
                context,
                start + SPLIT,
                y,
                start + extraW,
                y + BAR_HEIGHT,
                BAR_RADIUS,
                scaled(ABSORPTION, alpha),
            )
        }
    }

    /** A figure over each piece that can wear out, centred on its icon. */
    private fun drawPercents(
        context: GuiGraphicsExtractor,
        font: Font,
        x: Int,
        y: Int,
        alpha: Float,
    ) {
        itemBuffer.forEachIndexed { index, stack ->
            if (stack.maxDamage <= 0) return@forEachIndexed

            val left = (stack.maxDamage - stack.damageValue).toFloat() / stack.maxDamage
            val text = "${(left * 100f).roundToInt()}%"
            val width = font.fontWidth(text) * PERCENT_SCALE
            val cellX = x + index * (cell + ITEM_GAP) + cell / 2f

            scaledText(context, font, text, cellX - width / 2f, y.toFloat(), PERCENT_SCALE, scaled(healthArgb(left), alpha))
        }
    }

    private fun drawItems(
        context: GuiGraphicsExtractor,
        font: Font,
        x: Int,
        y: Int,
        showBar: Boolean,
        alpha: Float,
    ) {
        itemBuffer.forEachIndexed { index, stack ->
            val ix = x + index * (cell + ITEM_GAP) + (cell - ITEM) / 2
            context.item(stack, ix, y)
            if (stack.count > 1) context.itemDecorations(font, stack, ix, y)

            if (!showBar || stack.maxDamage <= 0) return@forEachIndexed

            val left = (stack.maxDamage - stack.damageValue).toFloat() / stack.maxDamage
            val barW = (ITEM * left).roundToInt().coerceIn(0, ITEM)
            val barY = y + ITEM - 1
            Render2D.rect(context, ix, barY, ix + ITEM, barY + 1, scaled(BAR_TRACK, alpha))
            if (barW > 0) Render2D.rect(context, ix, barY, ix + barW, barY + 1, scaled(healthArgb(left), alpha))
        }
    }

    /** Each piece's lines centred under its own cell, top line first. */
    private fun drawEnchants(
        context: GuiGraphicsExtractor,
        font: Font,
        x: Int,
        y: Int,
        alpha: Float,
    ) {
        val step = font.lineHeight * ENCHANT_SCALE
        enchantLines.forEachIndexed { index, lines ->
            val cellX = x + index * (cell + ITEM_GAP) + cell / 2f
            lines.forEachIndexed { row, line ->
                val width = font.fontWidth(line)
                // Only a lone tag too long for any line is wider than the cell: it shrinks to fit rather than run into the next.
                val size = if (width * ENCHANT_SCALE > cell) cell.toFloat() / width else ENCHANT_SCALE
                scaledText(context, font, line, cellX - width * size / 2f, y + row * step, size, scaled(ENCHANT_GREY, alpha))
            }
        }
    }

    private fun scaledText(
        context: GuiGraphicsExtractor,
        font: Font,
        text: String,
        x: Float,
        y: Float,
        size: Float,
        argb: Int,
    ) {
        val pose = context.pose()
        pose.pushMatrix()
        pose.translate(x, y)
        pose.scale(size, size)
        context.drawFontShadow(font, text, 0, 0, argb)
        pose.popMatrix()
    }

    // ---- content ----

    private class Stat(
        val text: String,
        val color: Int,
    )

    private fun statsFor(
        player: AbstractClientPlayer,
        distanceSq: Double,
        effectiveHealth: Float,
    ): List<Stat> {
        statBuffer.clear()

        if (gameMode.value) gameModeTag(player)?.let { statBuffer.add(Stat(it, STATS_GREY)) }
        if (status.value) addStatus(player)
        if (health.value) {
            val text = if (healthFormat.value == 0) effectiveHealth.coerceAtLeast(0f).roundToInt().toString() else oneDecimal(effectiveHealth)
            statBuffer.add(Stat(text, healthArgb(player.health / player.maxHealth.coerceAtLeast(1f))))
        }
        if (pops.value) {
            val count = PopTracker.count(player.uuid)
            if (count > 0) statBuffer.add(Stat("-$count", POP_GOLD))
        }
        if (entityId.value) statBuffer.add(Stat("#${player.id}", STATS_GREY))
        if (distance.value) {
            statBuffer.add(Stat("${Math.sqrt(distanceSq).roundToInt()}m", STATS_GREY))
        }
        if (ping.value) {
            latencyOf(player)?.let { statBuffer.add(Stat("${it}ms", pingArgb(it))) }
        }

        return statBuffer
    }

    /** What their footing and hands say about the fight: burrowed or holed up, and eating. */
    private fun addStatus(player: AbstractClientPlayer) {
        val level = mc.level ?: return
        val feet = BlockPos.containing(player.x, player.y + FEET_LIFT, player.z)
        if (burrowed(level, player, feet)) {
            statBuffer.add(Stat("Burrow", HEALTH_LOW))
        } else if (!level.noCollision(player, player.boundingBox.deflate(BURROW_SLACK))) {
            // Not in their own block but in a neighbour's: pearled or pushed into a wall.
            statBuffer.add(Stat("Phase", HEALTH_LOW))
        } else if (holed(level, feet)) {
            statBuffer.add(Stat("Hole", HEALTH_HIGH))
        }
        if (crawling(player.pose, player.isInWater)) statBuffer.add(Stat("Crawl", HEALTH_MID))
        if (player.isUsingItem && player.useItem.useAnimation == ItemUseAnimation.EAT) statBuffer.add(Stat("Eat", HEALTH_MID))
    }

    /** Standing inside the block at their feet, not just on top of it. */
    private fun burrowed(
        level: Level,
        player: AbstractClientPlayer,
        feet: BlockPos,
    ): Boolean {
        val shape = level.getBlockState(feet).getCollisionShape(level, feet)
        return !shape.isEmpty && shape.bounds().move(feet).intersects(player.boundingBox.deflate(BURROW_SLACK))
    }

    /** Blast-proof blocks under them and on all four sides: a crystal only reaches them from above. */
    private fun holed(
        level: Level,
        feet: BlockPos,
    ): Boolean {
        if (!Holes.blastResistant(level.getBlockState(feet.below()))) return false
        for (face in Direction.Plane.HORIZONTAL) {
            if (!Holes.blastResistant(level.getBlockState(feet.relative(face)))) return false
        }
        return true
    }

    /** Green under 100ms, amber to 250, red past it — the point where hits start landing late. */
    private fun pingArgb(latency: Int): Int = when {
        latency < 100 -> HEALTH_HIGH
        latency < 250 -> HEALTH_MID
        else -> HEALTH_LOW
    }

    private fun heldItemName(player: AbstractClientPlayer): String? {
        val stack = player.mainHandItem
        if (stack.isEmpty) return null
        return stack.hoverName.string.takeIf { it.isNotBlank() }
    }

    /** The held item's name in its rarity colour, the way the game colours it in a tooltip. */
    private fun labelArgb(player: AbstractClientPlayer): Int {
        val stack = player.mainHandItem
        val rarity = TextColor.fromLegacyFormat(stack.rarity.color())?.value ?: return LABEL_GREY
        return if (rarity == WHITE_RGB) LABEL_GREY else 0xFF000000.toInt() or rarity
    }

    /** `[S]`, `[C]`, `[A]` from the tab list, which is where the server says what mode someone is in. */
    private fun gameModeTag(player: AbstractClientPlayer): String? = when (mc.connection?.getPlayerInfo(player.uuid)?.gameMode) {
        GameType.SURVIVAL -> "[S]"
        GameType.CREATIVE -> "[C]"
        GameType.ADVENTURE -> "[A]"
        else -> null
    }

    private fun collectItems(player: AbstractClientPlayer) {
        itemBuffer.clear()
        if (!items.value) return

        if (held.value) player.mainHandItem.takeIf { !it.isEmpty }?.let(itemBuffer::add)
        if (armor.value) {
            for (slot in ARMOR_SLOTS) {
                val stack = player.getItemBySlot(slot)
                if (!stack.isEmpty) itemBuffer.add(stack)
            }
        }
        if (offhand.value) player.offhandItem.takeIf { !it.isEmpty }?.let(itemBuffer::add)
    }

    /**
     * Wraps each piece's tags under its own cell into [enchantLines] and returns the tallest line count: at least one,
     * so the gear never shifts, or 0 with no tags shown.
     */
    private fun layoutEnchants(font: Font): Int {
        enchantLines.clear()
        if (!enchants.value || itemBuffer.isEmpty()) return 0

        // The cell's width in the tags' own text units, so no line comes out wider than its piece.
        val maxWidth = (cell / ENCHANT_SCALE).toInt()
        var rows = 1
        for (stack in itemBuffer) {
            val lines = wrapTags(enchantTags(stack), maxWidth, ENCHANT_LINES) { font.fontWidth(it) }
            enchantLines.add(lines)
            rows = maxOf(rows, lines.size)
        }
        return rows
    }

    /** "P4", "U3", "M": the piece's enchantments as short tags, most useful first. */
    private fun enchantTags(stack: ItemStack): List<String> {
        val enchantments = stack.get(DataComponents.ENCHANTMENTS) ?: return emptyList()
        if (enchantments.isEmpty) return emptyList()

        val entries = ArrayList<Pair<String?, Int>>(enchantments.size())
        for (entry in enchantments.entrySet()) {
            entries.add(entry.key.unwrapKey().orElse(null)?.identifier()?.path to entry.intValue)
        }
        return rankedTags(entries)
    }

    private fun latencyOf(player: AbstractClientPlayer): Int? = mc.connection?.getPlayerInfo(player.uuid)?.latency?.takeIf { it > 0 }

    /** Remembers the health a player had, then lets it fall to the live value. */
    private fun ghostFor(
        player: AbstractClientPlayer,
        live: Float,
    ): Float {
        val now = System.currentTimeMillis()
        val ghost = ghosts.getOrPut(player.uuid) { Ghost(live, now) }

        if (live > ghost.health) {
            ghost.health = live
            ghost.at = now
            return live
        }

        if (live < ghost.health - 0.01f && now - ghost.at > GHOST_HOLD_MS) {
            val drop = (now - ghost.at - GHOST_HOLD_MS) / GHOST_DRAIN_MS.toFloat()
            ghost.health = (ghost.health - (ghost.health - live) * drop.coerceIn(0f, 1f)).coerceAtLeast(live)
            if (ghost.health <= live + 0.01f) ghost.at = now
        } else if (live < ghost.health - 0.01f) {
            // Still inside the hold: leave the ghost where it was so the hit registers.
            return ghost.health
        } else {
            ghost.health = live
            ghost.at = now
        }

        return ghost.health
    }

    private fun shrink(fraction: Double): Float = (1.0 - fraction * (1.0 - minScale.value)).toFloat().coerceIn(minScale.value, 1f)

    private fun healthArgb(fraction: Float): Int = when {
        fraction > 0.5f -> Render2D.lerpArgb(HEALTH_MID, HEALTH_HIGH, (fraction - 0.5f) * 2f)
        else -> Render2D.lerpArgb(HEALTH_LOW, HEALTH_MID, fraction * 2f)
    }

    private fun scaled(
        argb: Int,
        alpha: Float,
    ): Int = Render2D.scaleAlpha(argb, alpha)

    private fun oneDecimal(value: Float): String {
        val scaled = (value.coerceAtLeast(0f) * 10f).roundToInt()
        return "${scaled / 10}.${scaled % 10}"
    }

    companion object {
        const val PAGE_GENERAL = "General"
        const val PAGE_INFO = "Info"
        const val PAGE_ITEMS = "Items"
        const val PAGE_LOOK = "Look"

        private val ARMOR_SLOTS = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

        private val DURABILITY_STYLES = listOf("Percent", "Bar", "Both")

        private val STYLES = listOf("Delicate", "Flat")
        private const val STYLE_DELICATE = 0
        private const val STYLE_FLAT = 1
        private const val DURABILITY_PERCENT = 0
        private const val DURABILITY_BAR = 1

        private const val PAD = 3
        private const val GAP = 4
        private const val STAT_GAP = 4
        private const val ROW_GAP = 2
        private const val BAR_GAP = 2
        private const val BAR_HEIGHT = 3
        private const val BAR_RADIUS = 1
        private const val RADIUS = 4
        private const val ITEM = 16
        private const val ITEM_GAP = 3
        private const val WIDEST_PERCENT = "100%"
        private const val WHITE_RGB = 0xFFFFFF
        private const val MIN_WIDTH = 46

        // Big enough to read at a glance mid-fight; the old 0.6 figures needed squinting.
        private const val LABEL_SCALE = 0.85f
        private const val LABEL_GAP = 2
        private const val PERCENT_SCALE = 0.75f
        private const val PERCENT_GAP = 1
        private const val ENCHANT_SCALE = 0.55f
        private const val ENCHANT_GAP = 1

        /** The most lines of tags under one piece; past that the least useful are left off. */
        private const val ENCHANT_LINES = 3

        private const val FADE_START = 0.6

        /** How long a hit stays shown before the ghost starts falling, and how long it takes. */
        private const val GHOST_HOLD_MS = 220L
        private const val GHOST_DRAIN_MS = 400L

        private const val SHADOW = 0x66000000.toInt()
        private const val BAR_TRACK = 0xCC101018.toInt()
        private const val GHOST = 0xCCFFFFFF.toInt()
        private const val ABSORPTION = 0xFFFFEFB8.toInt()
        private const val BAR_SPLIT = 0xE6080810.toInt()
        private const val SPLIT = 1
        private const val STATS_GREY = 0xFFBFC4D0.toInt()
        private const val LABEL_GREY = 0xFFD6DAE4.toInt()
        private const val POP_GOLD = 0xFFFFC94D.toInt()
        private const val ENCHANT_GREY = 0xFF9AA2B4.toInt()

        private const val HEALTH_HIGH = 0xFF5FE87A.toInt()
        private const val HEALTH_MID = 0xFFFFD34D.toInt()
        private const val HEALTH_LOW = 0xFFFF5252.toInt()

        /** Lifts the feet sample off the floor, so standing on a block never reads as being in it. */
        private const val FEET_LIFT = 0.2

        /** Shrinks their box before the burrow test, so touching a block's edge does not count. */
        private const val BURROW_SLACK = 0.05

        /**
         * Most useful in a fight first, as the end of the list is left off when a piece has too many. Unlisted (modded)
         * enchantments come after all of these.
         */
        private val ENCHANT_SHORT_NAMES =
            mapOf(
                "protection" to "P",
                "blast_protection" to "BP",
                "fire_protection" to "FP",
                "projectile_protection" to "PP",
                "sharpness" to "S",
                "smite" to "Sm",
                "bane_of_arthropods" to "BoA",
                "breach" to "Br",
                "density" to "D",
                "wind_burst" to "WB",
                "power" to "Pw",
                "impaling" to "Im",
                "lunge" to "Lu",
                "efficiency" to "E",
                "unbreaking" to "U",
                "mending" to "M",
                "thorns" to "Th",
                "feather_falling" to "FF",
                "fire_aspect" to "FA",
                "knockback" to "KB",
                "punch" to "Pu",
                "flame" to "Fl",
                "infinity" to "In",
                "multishot" to "Mu",
                "piercing" to "Pi",
                "quick_charge" to "Qu",
                "riptide" to "Ri",
                "loyalty" to "Ly",
                "channeling" to "Ch",
                "sweeping_edge" to "SE",
                "looting" to "Lo",
                "fortune" to "F",
                "silk_touch" to "ST",
                "luck_of_the_sea" to "Lu",
                "lure" to "Lu",
                "depth_strider" to "DS",
                "soul_speed" to "SS",
                "swift_sneak" to "Sn",
                "frost_walker" to "FW",
                "respiration" to "Re",
                "aqua_affinity" to "Aq",
                "binding_curse" to "Bnd",
                "vanishing_curse" to "Van",
            )

        /** Each enchantment's place in [ENCHANT_SHORT_NAMES]. */
        private val ENCHANT_RANK = ENCHANT_SHORT_NAMES.keys.withIndex().associate { (index, key) -> key to index }

        /**
         * Crawling: the swimming pose out of water (vanilla's isVisuallyCrawling). Gliding, a riptide spin and sleeping
         * are as short, but are not crawling.
         */
        internal fun crawling(
            pose: Pose,
            inWater: Boolean,
        ): Boolean = pose == Pose.SWIMMING && !inWater

        /** Short tags for a piece's enchantments, given as (id, level): "P4", "U3", "M", in [ENCHANT_SHORT_NAMES]'s order. */
        internal fun rankedTags(enchantments: List<Pair<String?, Int>>): List<String> {
            val ranked = enchantments.sortedWith(compareBy({ ENCHANT_RANK[it.first] ?: Int.MAX_VALUE }, { it.first }))
            return ranked.map { (key, level) -> shortName(key) + if (level > 1) level.toString() else "" }
        }

        /**
         * Lays [tags] out on at most [maxLines] lines no wider than [maxWidth], as measured by [width]. Tags keep their
         * order and are never cut; when the lines are full the least useful by [rankedTags] are left off.
         */
        internal fun wrapTags(
            tags: List<String>,
            maxWidth: Int,
            maxLines: Int,
            width: (String) -> Int,
        ): List<String> {
            if (tags.isEmpty() || maxLines <= 0) return emptyList()

            val lines = ArrayList<String>(maxLines)
            var line = tags[0]
            for (i in 1 until tags.size) {
                val joined = "$line ${tags[i]}"
                if (width(joined) <= maxWidth) {
                    line = joined
                    continue
                }
                lines.add(line)
                if (lines.size == maxLines) return lines
                line = tags[i]
            }
            lines.add(line)
            return lines
        }

        private fun shortName(key: String?): String {
            if (key == null) return "?"
            return ENCHANT_SHORT_NAMES[key] ?: key.take(2).replaceFirstChar { it.uppercase() }
        }
    }
}
