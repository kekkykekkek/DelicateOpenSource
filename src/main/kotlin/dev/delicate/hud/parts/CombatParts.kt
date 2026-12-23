package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.combat.AutoCrystal
import dev.delicate.module.modules.render.NameProtect
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.Holes
import dev.delicate.util.entity.PopTracker
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.core.Direction
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.sin

/* Readouts for a crystal fight. */

/** What AutoCrystal is doing right now: target, the hit it is going for, and its pace. */
class CombatPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "combat",
        displayName = "Combat",
        anchorH = HudEditor.HAnchor.LEFT,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 2,
        offsetY = 60,
        defaultOn = false,
    ) {

    private val rows = Rows()

    override fun measure(tr: Font) {
        rows.clear()
        val aura = ModuleManager.get<AutoCrystal>()
        if (aura == null || !aura.enabled) {
            rows.add("AutoCrystal", "off", valueArgb = OFF)
        } else {
            val target = aura.hudTarget
            if (target == null) {
                rows.add("Target", NO_VALUE)
            } else {
                val health = target.health + target.absorptionAmount
                val name = ModuleManager.get<NameProtect>()?.nameFor(target) ?: target.name.string
                rows.add("Target", "$name ${health.roundToInt()}", valueArgb = ramp(1f - health / 36f))
                rows.add("Damage", "%.1f".format(aura.hudDamage))
            }
            rows.add("Rate", "${aura.placesPerSecond()} place /s")
        }
        measureRows(tr, rows)
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) = paintRows(context, tr, theme, rows)

    private companion object {
        const val OFF = 0xFF888888.toInt()
    }
}

/** Totem pops this session, most first: everyone who has popped, you included. */
class PopsPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "pops",
        displayName = "Pops",
        anchorH = HudEditor.HAnchor.LEFT,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 2,
        offsetY = 122,
        defaultOn = false,
    ) {
    private val limit = int("Limit", "Most players to list", 6, 1, 15)
    private val recent = int("Recent", "Only players who popped in the last this many minutes; 0 lists everyone", 0, 0, 30)

    private val rows = Rows()

    override fun measure(tr: Font) {
        rows.clear()
        val self = mc.player?.uuid
        val cutoff = if (recent.value > 0) recent.value * 60_000L else Long.MAX_VALUE
        PopTracker
            .entries()
            .entries
            .filter { (PopTracker.sinceLast(it.key) ?: Long.MAX_VALUE) <= cutoff }
            .sortedByDescending { it.value }
            .take(limit.value)
            .forEach { (id, pops) ->
                rows.add(nameOf(id), pops.toString(), valueArgb = if (id == self) SELF else ramp(pops / 10f))
            }
        if (rows.size == 0) rows.add("Pops", NO_VALUE)
        measureRows(tr, rows)
    }

    private fun nameOf(id: UUID): String {
        ModuleManager.get<NameProtect>()?.nameFor(id)?.let { return it }
        return mc.connection
            ?.getPlayerInfo(id)
            ?.profile
            ?.name ?: id.toString().take(8)
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) = paintRows(context, tr, theme, rows)

    private companion object {
        const val SELF = 0xFFFF5555.toInt()
    }
}

/** The hole you stand in: what it is made of, which sides are open, and anyone mining it. */
class HolePart(owner: Module) :
    HudPart(
        owner = owner,
        id = "hole",
        displayName = "Hole",
        anchorH = HudEditor.HAnchor.CENTER,
        anchorV = HudEditor.VAnchor.BOTTOM,
        offsetX = 0,
        offsetY = 64,
        defaultOn = false,
    ) {
    private val rows = Rows()

    override fun measure(tr: Font) {
        rows.clear()
        val player = mc.player
        val level = mc.level
        if (player == null || level == null) {
            rows.add("Hole", NO_VALUE)
            measureRows(tr, rows)
            return
        }

        val feet = player.blockPosition()
        val open = ArrayList<String>(4)
        var bedrock = 0
        var resistant = 0
        for (face in Direction.Plane.HORIZONTAL) {
            val state = level.getBlockState(feet.relative(face))
            when {
                state.`is`(Blocks.BEDROCK) -> {
                    bedrock++
                    resistant++
                }

                Holes.blastResistant(state) -> resistant++

                !Holes.isSolid(level, feet.relative(face)) -> open.add(face.name.take(1))
            }
        }
        val floor = level.getBlockState(feet.below())
        val floorHolds = Holes.blastResistant(floor)

        val (label, colour) =
            when {
                open.size == 4 -> "None" to BAD
                open.isNotEmpty() -> "Open ${open.joinToString("")}" to BAD
                resistant == 4 && floorHolds && bedrock == 4 && floor.`is`(Blocks.BEDROCK) -> "Bedrock" to GOOD
                resistant == 4 && floorHolds -> "Obsidian" to GOOD
                else -> "Weak" to WARN
            }
        rows.add("Hole", label, valueArgb = colour)

        // Someone digging out a wall of it: the city that comes before the crystal.
        for (face in Direction.Plane.HORIZONTAL) {
            val progress = CombatCoordinator.theirDigProgress(feet.relative(face))
            if (progress > 0f) rows.add("Mined", "${face.name.take(1)} ${(progress * 100).roundToInt()}%", valueArgb = ramp(progress))
        }
        measureRows(tr, rows)
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) = paintRows(context, tr, theme, rows)

    private companion object {
        const val GOOD = 0xFF55FF55.toInt()
        const val WARN = 0xFFFFAA00.toInt()
        const val BAD = 0xFFFF5555.toInt()
    }
}

/** What is on cooldown and for how long. */
class CooldownsPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "cooldowns",
        displayName = "Cooldowns",
        anchorH = HudEditor.HAnchor.CENTER,
        anchorV = HudEditor.VAnchor.BOTTOM,
        offsetX = 0,
        offsetY = 90,
        defaultOn = false,
    ) {
    private val rows = Rows()

    private class Track(
        var startTick: Int,
    )

    private val tracks = HashMap<Item, Track>()
    private var tick = 0
    private var lastGameTime = Long.MIN_VALUE

    override fun measure(tr: Font) {
        rows.clear()
        val player = mc.player
        val level = mc.level
        if (player != null && level != null) {
            // Counted in game ticks, once per tick however often the HUD draws.
            if (level.gameTime != lastGameTime) {
                lastGameTime = level.gameTime
                tick++
            }
            val seen = HashSet<Item>()
            for (item in WATCHED + player.mainHandItem.item + player.offhandItem.item) {
                if (!seen.add(item) || item == Items.AIR) continue
                val stack = ItemStack(item)
                if (!player.cooldowns.isOnCooldown(stack)) {
                    tracks.remove(item)
                    continue
                }
                val left = player.cooldowns.getCooldownPercent(stack, 0f)
                val track = tracks.getOrPut(item) { Track(tick) }
                val elapsed = tick - track.startTick
                val spent = 1f - left
                val value =
                    if (elapsed > 0 && spent > 0.05f) {
                        "%.1fs".format(elapsed / spent * left / 20f)
                    } else {
                        "${(left * 100).roundToInt()}%"
                    }
                rows.add(stack.hoverName.string, value, valueArgb = ramp(left))
            }
        }
        if (rows.size == 0) rows.add("Cooldowns", NO_VALUE)
        measureRows(tr, rows)
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) = paintRows(context, tr, theme, rows)

    private companion object {
        val WATCHED = listOf(Items.ENDER_PEARL, Items.CHORUS_FRUIT, Items.WIND_CHARGE, Items.SHIELD, Items.GOAT_HORN)
    }
}

/** A pulsing warning in the middle of the screen when armour is nearly gone or totems run out. */
class AlertsPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "alerts",
        displayName = "Alerts",
        anchorH = HudEditor.HAnchor.CENTER,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 0,
        offsetY = 50,
        defaultOn = false,
    ) {
    private val armor = int("Armor", "Warn when an armour piece is at or below this much durability (%)", 15, 0, 50)
    private val totems = int("Totems", "Warn when you have this many totems or fewer; 0 turns it off", 2, 0, 10)
    private val crystals = bool("Crystals", "Warn when you are out of end crystals while AutoCrystal is on", true)

    private val lines = ArrayList<String>(4)

    override fun measure(tr: Font) {
        lines.clear()
        val player = mc.player
        if (player != null) {
            if (armor.value > 0) {
                for (slot in ARMOR) {
                    val piece = player.getItemBySlot(slot)
                    if (piece.isEmpty || !piece.isDamageableItem) continue
                    val left = ((1f - piece.damageValue.toFloat() / piece.maxDamage) * 100).roundToInt()
                    if (left <= armor.value) lines.add("${piece.hoverName.string} $left%")
                }
            }
            val count = count(Items.TOTEM_OF_UNDYING)
            if (totems.value > 0 && count <= totems.value) lines.add(if (count == 0) "No totems" else "$count totem${if (count == 1) "" else "s"} left")
            if (crystals.value && ModuleManager.get<AutoCrystal>()?.enabled == true && count(Items.END_CRYSTAL) == 0) lines.add("Out of crystals")
        }
        val widest = lines.maxOfOrNull { tr.fontWidth(it) } ?: 0
        element.w = maxOf(MIN_W, widest + PAD * 2)
        element.h = maxOf(1, lines.size) * lineHeight(tr) + PAD * 2
    }

    private fun count(item: Item): Int {
        val player = mc.player ?: return 0
        // The main inventory and the offhand; the full slot list holds the offhand a second time.
        var n = if (player.offhandItem.`is`(item)) player.offhandItem.count else 0
        for (stack in player.inventory.nonEquipmentItems) if (stack.`is`(item)) n += stack.count
        return n
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        if (lines.isEmpty()) return
        panel(context, theme)
        // Pulses between red and a lighter red, about once a second.
        val pulse = (sin(System.currentTimeMillis() / 160.0) * 0.5 + 0.5).toFloat()
        val colour = argb(255, 255, (80 + 90 * pulse).toInt(), (80 + 90 * pulse).toInt())
        val el = element
        lines.forEachIndexed { i, line ->
            val x = el.x + (el.w - tr.fontWidth(line)) / 2
            context.drawFontShadow(tr, line, x, el.y + PAD + i * lineHeight(tr), colour)
        }
    }

    private companion object {
        val ARMOR = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
    }
}
