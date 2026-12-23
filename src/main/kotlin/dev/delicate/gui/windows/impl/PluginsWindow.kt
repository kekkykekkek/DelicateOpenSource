package dev.delicate.gui.windows.impl

import com.mojang.blaze3d.Blaze3D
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
import dev.delicate.plugin.PluginAccess
import dev.delicate.plugin.PluginContainer
import dev.delicate.plugin.PluginManager
import dev.delicate.plugin.PluginPermission
import dev.delicate.plugin.PluginSource
import dev.delicate.plugin.PluginState
import dev.delicate.plugin.Risk
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** Installed plugins, what each may do, and the approval a new or changed one waits for; the same actions as `.plugins`. */
class PluginsWindow : WindowPage {
    override val id: String = "plugins"
    override val order: Int = 40
    override val title = "Plugins"
    override val icon = Icons.LAYERS
    override val minW = 220
    override val minH = 200

    /** By id: a reload makes a new container for the same plugin. */
    private var selected: String? = null
    private var listScroll = 0
    private var detailScroll = 0

    /** Approving something risky takes a second click within [CONFIRM_MS]. */
    private var armedAt = 0L

    private val zones = HitZones()
    private val rows = mutableListOf<Pair<String, IntArray>>()

    override fun render(
        context: GuiGraphicsExtractor,
        tr: Font,
        bounds: WindowBounds,
        mouseX: Int,
        mouseY: Int,
    ) {
        zones.clear()
        rows.clear()
        val pad = WindowStyle.PAD
        val left = bounds.x + pad
        val right = bounds.right - pad
        val all = PluginManager.plugins
        if (selected != null && all.none { it.info.id == selected }) selected = null
        if (selected == null) selected = (all.firstOrNull { it.state == PluginState.AWAITING } ?: all.firstOrNull())?.info?.id

        var y = bounds.y + pad
        var bx = left
        bx += WindowKit.button(context, tr, zones, id, "rescan", bx, y, "Rescan", Icons.REFRESH, mouseX, mouseY) + 4
        bx += WindowKit.button(context, tr, zones, id, "folder", bx, y, "Folder", Icons.FOLDER, mouseX, mouseY) + 6

        // Auto reload, right of the buttons: new builds dropped in the folder are picked up by themselves.
        val box = tr.lineHeight
        val autoLabel = "Auto reload"
        val autoW = box + 4 + tr.fontWidth(autoLabel)
        val autoX = right - autoW
        val autoY = y + (WindowStyle.BTN_H - box) / 2
        if (autoX > bx) {
            val autoHover = mouseX >= autoX && mouseX < right && mouseY >= autoY && mouseY < autoY + box
            Widgets.checkbox(context, tr, autoX, autoY, box, Anim.bool(id to "auto", PluginManager.autoReload, Anim.FAST), if (autoHover) 1f else 0f)
            context.drawFontShadow(tr, autoLabel, autoX + box + 4, autoY + 1, Ui.textSecondary)
            zones.add("auto", autoX, autoY, autoW, box)
        }
        y += WindowStyle.BTN_H + 6

        // The details get the larger share: an approval has to be read before it is clicked.
        val listH = (WindowStyle.SECTION_H + 6 + all.size.coerceIn(2, 5) * WindowStyle.ROW_H).coerceAtMost((bounds.bottom - y) * 2 / 5)
        drawList(context, tr, left, y, right, listH, all, mouseX, mouseY)
        y += listH + 6

        val container = all.firstOrNull { it.info.id == selected } ?: return
        drawDetail(context, tr, container, left, y, right, bounds.bottom - pad, mouseX, mouseY)
    }

    private fun drawList(
        context: GuiGraphicsExtractor,
        tr: Font,
        left: Int,
        top: Int,
        right: Int,
        height: Int,
        all: List<PluginContainer>,
        mouseX: Int,
        mouseY: Int,
    ) {
        val on = all.count { it.state == PluginState.LOADED }
        WindowKit.section(context, tr, left, top, right - left, "Installed · $on on", all.size)
        val listTop = top + WindowStyle.SECTION_H + 2
        val listBottom = top + height
        WindowKit.well(context, tr, left, listTop, right - left, listBottom - listTop, if (all.isEmpty()) "No plugins yet. Put plugin jars in the folder and press Rescan." else null, Icons.GRID)
        zones.add("list", left, listTop, right - left, (listBottom - listTop).coerceAtLeast(0))
        if (all.isEmpty()) return

        val visible = ((listBottom - listTop - 4) / WindowStyle.ROW_H).coerceAtLeast(1)
        listScroll = listScroll.coerceIn(0, (all.size - visible).coerceAtLeast(0))
        Render2D.pushScissor(context, left, listTop + 2, right, listBottom - 2)
        all.forEachIndexed { index, container ->
            val ry = listTop + 2 + (index - listScroll) * WindowStyle.ROW_H
            if (ry + WindowStyle.ROW_H < listTop || ry > listBottom) return@forEachIndexed
            val pluginId = container.info.id
            val isSelected = pluginId == selected
            val hovered = mouseX in left until right && mouseY >= ry && mouseY < ry + WindowStyle.ROW_H && mouseY in listTop until listBottom
            WindowKit.row(context, left + 2, ry, right - left - 4, WindowStyle.ROW_H, isSelected, Anim.bool(id to pluginId, hovered, Anim.FAST))
            val textY = ry + (WindowStyle.ROW_H - tr.lineHeight) / 2
            val label = if (container.dev) "Dev · ${container.state.display}" else container.state.display
            val chipW = Widgets.chipWidth(tr, label)
            context.drawFontShadow(tr, Widgets.fitHead(tr, container.info.name, right - left - chipW - 28), left + 10, textY, if (isSelected) Ui.textPrimary else Ui.textSecondary)
            Widgets.chip(context, tr, right - 8 - chipW, ry + 3, WindowStyle.ROW_H - 6, label, stateColor(container.state))
            rows += pluginId to intArrayOf(left, ry, right - left, WindowStyle.ROW_H)
            if (hovered) context.requestCursor(Cursors.HAND)
        }
        Render2D.popScissor(context)
        Widgets.scrollbar(context, right - 4f, listTop + 3f, listBottom - 3f, all.size.toFloat(), visible.toFloat(), listScroll.toFloat(), 1f)
    }

    private fun drawDetail(
        context: GuiGraphicsExtractor,
        tr: Font,
        container: PluginContainer,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        mouseX: Int,
        mouseY: Int,
    ) {
        var y = top

        // The buttons stay put; the text below them scrolls.
        var bx = left
        when (container.state) {
            PluginState.AWAITING -> {
                val armed = System.currentTimeMillis() - armedAt < CONFIRM_MS
                val label = if (armed) "Click again to approve" else "Approve and turn on"
                bx += WindowKit.button(context, tr, zones, id, "approve", bx, y, label, Icons.CHECK, mouseX, mouseY, if (armed) Widgets.Style.DANGER else Widgets.Style.PRIMARY) + 4
            }

            PluginState.LOADED -> bx += WindowKit.button(context, tr, zones, id, "disable", bx, y, "Turn off", Icons.POWER, mouseX, mouseY) + 4

            PluginState.UNLOADED, PluginState.STOPPED, PluginState.FAILED ->
                bx += WindowKit.button(context, tr, zones, id, "enable", bx, y, "Turn on", Icons.POWER, mouseX, mouseY, Widgets.Style.PRIMARY) + 4

            PluginState.PENDING -> {}
        }
        WindowKit.button(context, tr, zones, id, "reload", bx, y, "Reload", Icons.RESET, mouseX, mouseY)
        y += WindowStyle.BTN_H + 6

        val lines = detailLines(container, tr, right - left - 8)
        zones.add("detail", left, y, right - left, (bottom - y).coerceAtLeast(0))
        val lineH = tr.lineHeight + 3
        val visible = ((bottom - y) / lineH).coerceAtLeast(1)
        detailScroll = detailScroll.coerceIn(0, (lines.size - visible).coerceAtLeast(0))
        Render2D.pushScissor(context, left, y, right, bottom)
        var ly = y
        for ((i, line) in lines.withIndex()) {
            if (i < detailScroll) continue
            if (ly + lineH > bottom + lineH) break
            if (line.banner) {
                Render2D.fillRounded(context, left.toFloat(), ly - 1f, right.toFloat(), (ly + lineH).toFloat(), Ui.controlRadius, Ui.alpha(Ui.danger, 0x30))
            }
            line.dot?.let { Render2D.fillRounded(context, left + 2f, ly + tr.lineHeight / 2f - 2f, left + 6f, ly + tr.lineHeight / 2f + 2f, 2f, it) }
            context.drawFontShadow(tr, line.text, left + if (line.dot != null) 10 else 4, ly, line.color)
            ly += lineH
        }
        Render2D.popScissor(context)
        if (lines.size > visible) {
            Widgets.scrollbar(context, right - 2f, y.toFloat(), bottom.toFloat(), lines.size.toFloat(), visible.toFloat(), detailScroll.toFloat(), 1f)
        }
    }

    private class Line(
        val text: String,
        val color: Int,
        val dot: Int? = null,
        val banner: Boolean = false,
    )

    private fun detailLines(
        container: PluginContainer,
        tr: Font,
        width: Int,
    ): List<Line> {
        val out = ArrayList<Line>()

        fun add(
            text: String,
            color: Int,
            dot: Int? = null,
            banner: Boolean = false,
        ) = Widgets.wrap(tr, text, width - if (dot != null) 10 else 4).forEachIndexed { i, part ->
            out += Line(part, color, if (i == 0) dot else null, banner)
        }

        // What it may do comes straight after its state, ahead of the rest, so an approval is read before it is clicked.
        val info = container.info
        add("${info.name} ${info.version}", Ui.textPrimary)
        add("${container.state.display} · ${container.access.display}", stateColor(container.state))
        container.reasons.take(MAX_REASONS).forEach { add(it, if (container.state == PluginState.AWAITING) Ui.warning else Ui.textSecondary) }
        if (container.reasons.size > MAX_REASONS) add("and ${container.reasons.size - MAX_REASONS} more", Ui.textTertiary)
        if (container.access == PluginAccess.FULL) {
            add("Full access: it can do anything Delicate and Minecraft can, and anything a program on your computer can.", Ui.textPrimary, banner = true)
            if (container.state == PluginState.AWAITING) add("Approve it only if it comes from someone you trust.", Ui.textSecondary)
        } else {
            container.warnings.forEach { add(it, Ui.textPrimary, banner = true) }
            add(if (container.state == PluginState.AWAITING) "Sandboxed. Approving lets it:" else "Sandboxed. It may:", Ui.textSecondary)
            val asked = container.permissions
            if (asked.isEmpty()) add("Run without any permissions", Ui.textSecondary, Ui.success)
            for (permission in asked) {
                val text = if (permission == PluginPermission.NET) "${permission.label}: ${container.netHosts.joinToString(", ")}" else permission.label
                add(text, Ui.textSecondary, riskColor(permission.risk))
            }
        }

        out += Line("", Ui.textTertiary)
        add(info.id + if (info.authors.isEmpty()) "" else " by ${info.authors.joinToString(", ")}", Ui.textTertiary)
        if (info.description.isNotBlank()) add(info.description, Ui.textSecondary)
        if (container.source == PluginSource.MOD) add("A Fabric mod: it runs as the mod it is, without approval", Ui.textTertiary)
        if (container.dev) add("From the dev folder: reloaded when its jar changes, and new builds keep its approval", Ui.warning)

        if (container.state == PluginState.LOADED) {
            val parts = container.parts.size + container.elements.size
            val made =
                listOfNotNull(
                    container.modules.size.takeIf { it > 0 }?.let { "$it module${if (it == 1) "" else "s"}" },
                    container.commands.size.takeIf { it > 0 }?.let { "$it command${if (it == 1) "" else "s"}" },
                    parts.takeIf { it > 0 }?.let { "$it HUD part${if (it == 1) "" else "s"}" },
                )
            if (made.isNotEmpty()) {
                out += Line("", Ui.textTertiary)
                add("Adds ${made.joinToString(", ")}", Ui.textSecondary)
            }
        }

        val problems = container.guard?.log.orEmpty()
        if (problems.isNotEmpty()) {
            out += Line("", Ui.textTertiary)
            add("Recent problems", Ui.textTertiary)
            problems.takeLast(MAX_PROBLEMS).forEach { add(it, Ui.textSecondary) }
        }
        return out
    }

    override fun mouseClicked(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean {
        val container = PluginManager.plugins.firstOrNull { it.info.id == selected }
        when (zones.at(mouseX, mouseY)) {
            "rescan" -> PluginManager.reloadAll()

            "folder" -> Blaze3D.openUri(PluginManager.directory.toUri())

            "auto" -> PluginManager.autoReload = !PluginManager.autoReload

            "approve" -> {
                container ?: return true
                val risky =
                    container.access == PluginAccess.FULL || container.warnings.isNotEmpty() || container.permissions.any { it.risk == Risk.HIGH }
                val now = System.currentTimeMillis()
                if (risky && now - armedAt >= CONFIRM_MS) {
                    armedAt = now
                } else {
                    armedAt = 0L
                    PluginManager.approve(container)
                }
            }

            "enable" -> container?.let(PluginManager::enable)

            "disable" -> container?.let(PluginManager::disable)

            "reload" -> container?.let(PluginManager::reload)

            else -> {
                rows.firstOrNull { (_, zone) -> HitZones.inside(zone, mouseX, mouseY) }?.let { (rowId, _) ->
                    if (rowId != selected) {
                        selected = rowId
                        detailScroll = 0
                        armedAt = 0L
                    }
                    return true
                }
                return bounds.contains(mouseX, mouseY)
            }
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
        if (zones.hit("list", mouseX, mouseY)) {
            listScroll = (listScroll - vertical.toInt()).coerceAtLeast(0)
            return true
        }
        if (zones.hit("detail", mouseX, mouseY)) {
            detailScroll = (detailScroll - vertical.toInt()).coerceAtLeast(0)
            return true
        }
        return false
    }

    private fun stateColor(state: PluginState): Int = when (state) {
        PluginState.LOADED -> Ui.success
        PluginState.FAILED, PluginState.STOPPED -> Ui.danger
        PluginState.PENDING, PluginState.AWAITING -> Ui.warning
        PluginState.UNLOADED -> Ui.textTertiary
    }

    private fun riskColor(risk: Risk): Int = when (risk) {
        Risk.NONE -> Ui.success
        Risk.LOW -> Ui.textTertiary
        Risk.MEDIUM -> Ui.warning
        Risk.HIGH -> Ui.danger
    }

    private companion object {
        const val CONFIRM_MS = 3000L
        const val MAX_REASONS = 8
        const val MAX_PROBLEMS = 6
    }
}
