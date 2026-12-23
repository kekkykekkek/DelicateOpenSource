package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player

/** What is loaded around you, counted by type. */
class EntityListPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "entitylist",
        displayName = "Entity List",
        anchorH = HudEditor.HAnchor.RIGHT,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 2,
        offsetY = 120,
        defaultOn = false,
    ) {
    private val players = bool("Players", "Count other players", true)
    private val items = bool("Items", "Count dropped items by stack size", true)
    private val maxRows = int("Max Rows", "How many entity types to list", 8, 1, 20)

    private val rows = Rows()
    private var frame = 0

    override fun measure(tr: Font) {
        if (frame++ % 10 == 0) collect()
        measureRows(tr, rows)
    }

    private fun collect() {
        rows.clear()
        val level = mc.level
        val self = mc.player
        if (level == null || self == null) {
            rows.add("Entities", NO_VALUE)
            return
        }

        val counts = HashMap<EntityType<*>, Int>()
        for (entity in level.entitiesForRendering()) {
            if (entity === self) continue
            if (entity is Player && !players.value) continue
            if (entity is ItemEntity && !items.value) continue
            val n = if (entity is ItemEntity) entity.item.count else 1
            counts.merge(entity.type, n, Int::plus)
        }

        if (counts.isEmpty()) {
            rows.add("Entities", "0")
            return
        }
        counts.entries
            .sortedByDescending { it.value }
            .take(maxRows.value)
            .forEach { (type, n) -> rows.add(type.description.string, n.toString()) }
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) = paintRows(context, tr, theme, rows)
}
