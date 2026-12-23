package dev.delicate.gui.windows.impl

import dev.delicate.DelicateMod
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Anim
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.gui.windows.HitZones
import dev.delicate.gui.windows.WindowBounds
import dev.delicate.gui.windows.WindowKit
import dev.delicate.gui.windows.WindowPage
import dev.delicate.gui.windows.WindowStyle
import dev.delicate.render.Render2D
import dev.delicate.util.BaritoneBridge
import dev.delicate.util.waypoint.Waypoint
import dev.delicate.util.waypoint.WaypointManager
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.roundToInt

/** The waypoint list for the server you are on. */
class WaypointsWindow : WindowPage {
    override val id: String = "waypoints"
    override val order: Int = 30
    override val title = "Waypoints"
    override val icon = Icons.TAB_WAYPOINTS
    override val minW = 220
    override val minH = 120

    private var scroll = 0
    private var selected: Waypoint? = null

    private val zones = HitZones()
    private val rows = mutableListOf<Pair<Waypoint, IntArray>>()

    override fun render(
        context: GuiGraphicsExtractor,
        tr: Font,
        bounds: WindowBounds,
        mouseX: Int,
        mouseY: Int,
    ) {
        zones.clear()
        rows.clear()

        val player = DelicateMod.mc.player
        val waypoints = player?.let { WaypointManager.sorted(it.position()) } ?: WaypointManager.all()
        if (selected != null && waypoints.none { it === selected }) selected = null

        val pad = WindowStyle.PAD
        val left = bounds.x + pad
        val right = bounds.right - pad
        var y = bounds.y + pad

        // Add where you stand; the rest act on the waypoint picked in the list. Too narrow for words, icons only.
        val chosen = selected
        val hidden = chosen?.visible == false
        val words = WindowKit.fits(tr, listOf("Add Here" to Icons.PLUS, "Goto" to Icons.NAVIGATE, "Show" to Icons.EYE, "Delete" to Icons.TRASH), right - left)
        fun label(text: String) = if (words) text else ""
        var bx = left
        bx += WindowKit.button(context, tr, zones, id, "add", bx, y, label("Add Here"), Icons.PLUS, mouseX, mouseY, Widgets.Style.PRIMARY, enabled = player != null) + 4
        val canGoto = chosen != null && BaritoneBridge.isAvailable
        bx += WindowKit.button(context, tr, zones, id, "goto", bx, y, label("Goto"), Icons.NAVIGATE, mouseX, mouseY, enabled = canGoto) + 4
        bx += WindowKit.button(context, tr, zones, id, "hide", bx, y, label(if (hidden) "Show" else "Hide"), if (hidden) Icons.EYE else Icons.EYE_OFF, mouseX, mouseY, enabled = chosen != null) + 4
        WindowKit.button(context, tr, zones, id, "delete", bx, y, label("Delete"), Icons.TRASH, mouseX, mouseY, Widgets.Style.DANGER, enabled = chosen != null)
        y += WindowStyle.BTN_H + 6

        val footerH = tr.lineHeight + 4
        val listTop = y
        val listBottom = bounds.bottom - pad - footerH
        // Waypoints belong to a server or world, so the menu has none to show.
        val empty =
            when {
                player == null -> "Join a world to see its waypoints"
                waypoints.isEmpty() -> "Add one where you stand, or with .wp add <name>"
                else -> null
            }
        WindowKit.well(context, tr, left, listTop, right - left, listBottom - listTop, empty, Icons.TAB_WAYPOINTS)
        zones.add("list", left, listTop, right - left, (listBottom - listTop).coerceAtLeast(0))
        if (empty == null) drawList(context, tr, waypoints, left, listTop, right, listBottom, mouseX, mouseY)

        if (player == null) return
        val footer = if (waypoints.isEmpty()) "Nothing saved on ${WaypointManager.placeName()}" else "${waypoints.size} on ${WaypointManager.placeName()}"
        context.drawFontShadow(tr, Widgets.fitHead(tr, footer, right - left), left, listBottom + 4, Ui.textTertiary)
    }

    private fun drawList(
        context: GuiGraphicsExtractor,
        tr: Font,
        waypoints: List<Waypoint>,
        left: Int,
        listTop: Int,
        right: Int,
        listBottom: Int,
        mouseX: Int,
        mouseY: Int,
    ) {
        val player = DelicateMod.mc.player
        val visibleRows = ((listBottom - listTop - 4) / ROW).coerceAtLeast(1)
        scroll = scroll.coerceIn(0, (waypoints.size - visibleRows).coerceAtLeast(0))

        Render2D.pushScissor(context, left, listTop + 2, right, listBottom - 2)
        waypoints.forEachIndexed { index, waypoint ->
            val ry = listTop + 2 + (index - scroll) * ROW
            if (ry + ROW <= listTop || ry >= listBottom) return@forEachIndexed

            val isSelected = waypoint === selected
            val hovered = mouseX >= left && mouseX < right && mouseY >= ry && mouseY < ry + ROW && mouseY >= listTop && mouseY < listBottom
            WindowKit.row(context, left + 2, ry, right - left - 4, ROW, isSelected, Anim.bool(id to waypoint, hovered, Anim.FAST))

            // Its colour as a dot, hollow while hidden.
            val dotX = left + 12f
            val dotY = ry + ROW / 2f
            val color = (0xFF shl 24) or waypoint.color
            if (waypoint.visible) Render2D.disc(context, dotX, dotY, 6f, color) else Render2D.ring(context, dotX, dotY, 6f, Ui.textTertiary, 1.5f)

            val nameY = ry + 3
            val detailY = ry + 3 + tr.lineHeight + 1
            val distance = player?.let { "${it.position().distanceTo(waypoint.center()).roundToInt()} m" } ?: ""
            val distanceW = if (distance.isEmpty()) 0 else tr.fontWidth(distance) + 8
            context.drawFontShadow(tr, Widgets.fitHead(tr, waypoint.name, right - left - 30 - distanceW), left + 22, nameY, if (waypoint.visible) Ui.textPrimary else Ui.textTertiary)
            val detail = "${waypoint.x}, ${waypoint.y}, ${waypoint.z}  ·  ${WaypointManager.dimensionName(waypoint.dimension)}"
            context.drawFontShadow(tr, Widgets.fitHead(tr, detail, right - left - 30), left + 22, detailY, Ui.textTertiary)
            if (distance.isNotEmpty()) context.drawFontShadow(tr, distance, right - 8 - tr.fontWidth(distance), nameY, Ui.textSecondary)

            rows.add(waypoint to intArrayOf(left, ry, right - left, ROW))
            if (hovered) context.requestCursor(Cursors.HAND)
        }
        Render2D.popScissor(context)
        Widgets.scrollbar(context, right - 4f, listTop + 3f, listBottom - 3f, waypoints.size.toFloat(), visibleRows.toFloat(), scroll.toFloat(), 1f)
    }

    override fun mouseClicked(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean {
        rows.firstOrNull { (_, zone) -> HitZones.inside(zone, mouseX, mouseY) }?.let { (waypoint, _) ->
            selected = if (waypoint === selected) null else waypoint
            return true
        }

        when (zones.at(mouseX, mouseY)) {
            "add" -> {
                val player = DelicateMod.mc.player ?: return true
                selected = WaypointManager.add(nextName(), player.blockPosition())
            }

            "goto" -> {
                val chosen = selected ?: return true
                val target = WaypointManager.renderPos(chosen, WaypointManager.dimension(), true) ?: return true
                BaritoneBridge.execute("goto ${target.x.roundToInt()} ${chosen.y} ${target.z.roundToInt()}")
            }

            "hide" -> {
                val chosen = selected ?: return true
                chosen.visible = !chosen.visible
                WaypointManager.touch()
            }

            "delete" -> {
                val chosen = selected ?: return true
                WaypointManager.remove(chosen)
                selected = null
            }

            else -> return bounds.contains(mouseX, mouseY)
        }
        return true
    }

    override fun mouseScrolled(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        horizontal: Double,
        vertical: Double,
    ): Boolean {
        if (!zones.hit("list", mouseX, mouseY)) return false
        scroll = (scroll - vertical.toInt()).coerceAtLeast(0)
        return true
    }

    /** "Point 1", "Point 2"… whichever number is free, so a click never needs the keyboard. */
    private fun nextName(): String {
        val taken = WaypointManager.all().map { it.name }.toSet()
        var index = 1
        while ("Point $index" in taken) index++
        return "Point $index"
    }

    private companion object {
        /** Two lines: the name and distance, then where it is. */
        const val ROW = 26
    }
}
