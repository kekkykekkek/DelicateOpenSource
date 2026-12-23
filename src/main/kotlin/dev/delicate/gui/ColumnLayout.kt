package dev.delicate.gui

import dev.delicate.config.ConfigManager
import dev.delicate.config.GlobalSettings
import dev.delicate.gui.ColumnDrags.Edge
import dev.delicate.gui.settings.RowHost
import dev.delicate.gui.settings.SettingRows
import dev.delicate.gui.windows.WindowStyle
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.setting.Setting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import kotlin.math.abs
import kotlin.math.roundToInt

/** Where the ClickGUI's bars and columns sit at the current Scale, how tall each column is, and what lies under a point. */
internal class ColumnLayout(
    private val screen: Screen,
    private val search: SearchBar,
    private val host: RowHost,
    /** The Scale a column resize holds while it lasts. */
    private val heldScale: () -> Float?,
) {
    private val minecraft: Minecraft get() = Minecraft.getInstance()
    private val width get() = screen.width
    private val height get() = screen.height
    private val panels get() = ClickGui.panels

    val classic get() = ClickGuiModule.instance?.classic == true
    private val COL_GAP get() = if (classic) 4 else 6
    val CAT_HEADER_H get() = Panel.SETTING_HEIGHT + if (classic) 0 else 4

    /** Space above and below a module's open settings, inside their well. */
    val SETTINGS_PAD = 2
    val MODULE_H get() = Panel.SETTING_HEIGHT

    private val BAR_MARGIN = 8

    /** Below this Fit To Screen makes text too small to read at GUI scale 2, so columns overlap instead. */
    private val MIN_FIT_SCALE = 0.75f

    val BODY_PAD = 5

    /** However low Max Height is set, a column shows at least this many rows. */
    private val MIN_ROWS = 4

    fun isBarOnTop() = GlobalSettings.sidebar == GlobalSettings.Sidebar.TOP

    fun contentTop() = if (isBarOnTop()) {
        barY() + barH() + SearchBar.H + 10
    } else {
        34
    }

    fun colWidth() = ClickGuiModule.instance?.columnWidth?.value ?: 120

    /** A column's width: as dragged, or the ClickGUI's Width. */
    fun panelW(panel: Panel) = panel.width ?: colWidth()

    /** Every column side by side with the gaps between them: the width Arrange wants. */
    private fun naturalWidth() = panels.sumOf { panelW(it) } + (panels.size - 1) * COL_GAP

    /** The user's Scale, applied about the top-left corner and capped to what fits the screen. */
    fun uiScale(): Float {
        val style = ClickGuiModule.instance
        val wanted = style?.scale ?: 1f
        if (width <= 0 || height <= 0) return wanted
        // Held while a column is resized: Fit To Screen would otherwise rescale everything under the cursor.
        heldScale()?.let { return it }
        // One unit spare so rounding vw() and vh() down never lands just short.
        val needW = barTotalW() + 2 * BAR_MARGIN + 1
        val needH = WindowStyle.WINDOWS_MIN_H + WindowStyle.PAGE_MARGIN + WindowStyle.PAGE_GAP + barH() + BAR_MARGIN + 1
        val fit = minOf(width.toFloat() / needW, height.toFloat() / needH)
        // Fit To Screen also leaves room for every column side by side, down to a size text stays sharp at; past it they overlap.
        val columns = if (style?.autoFit?.value != false) maxOf(width.toFloat() / (naturalWidth() + 2 * BAR_MARGIN), minFitScale()) else Float.MAX_VALUE
        // Two places, so a resize that moves the fit by a hair doesn't re-rasterise the fonts.
        val scale = minOf(wanted, fit, columns)
        return if (scale < wanted) (scale * 100f).toInt() / 100f else scale
    }

    /** The least Fit To Screen shrinks to: [MIN_FIT_SCALE], and never under one screen pixel per unit. */
    private fun minFitScale() = maxOf(MIN_FIT_SCALE, 1f / minecraft.window.guiScale.coerceAtLeast(1))

    fun vw() = (width / uiScale()).toInt()

    fun vh() = (height / uiScale()).toInt()

    private fun barTotalW() = TabBar.WIDTH

    fun barX() = (vw() - barTotalW()) / 2

    fun barY() = if (isBarOnTop()) {
        BAR_MARGIN
    } else {
        vh() - TabBar.HEIGHT - BAR_MARGIN
    }

    private fun barH() = TabBar.HEIGHT

    fun searchX() = (vw() - SearchBar.W) / 2

    fun searchY() = if (isBarOnTop()) {
        barY() + barH() + 4
    } else {
        9
    }

    fun panelBodyTop(startY: Int = contentTop()) = startY + CAT_HEADER_H

    private fun panelAreaBottom() = if (isBarOnTop()) {
        vh() - BAR_MARGIN
    } else {
        barY() - 6
    }

    fun panelBodyBottom(
        panel: Panel,
        filtered: List<Module>,
    ): Int {
        val top = panelBodyTop(panel.y)
        val dragged = panel.height
        val limit =
            if (dragged != null) {
                // Dragged by its bottom edge: as tall as that, however Max Height is set.
                minOf(panelAreaBottom() - BODY_PAD, maxOf(panel.y + dragged - BODY_PAD, top + MODULE_H * 2)).coerceAtLeast(top)
            } else {
                val share = (ClickGuiModule.instance?.maxHeight?.value ?: 100) / 100f
                val cap = contentTop() + ((panelAreaBottom() - contentTop()) * share).toInt() - BODY_PAD
                minOf(panelAreaBottom() - BODY_PAD, maxOf(cap, top + MODULE_H * MIN_ROWS)).coerceAtLeast(top)
            }
        val open = GlobalSettings.ease(panel.openAnim)
        return (top + (panelContentHeight(panel, filtered) * open).toInt()).coerceIn(top, limit)
    }

    /** Outer edge of the column card: the body plus the lip that keeps the corners round. */
    fun panelCardBottom(
        panel: Panel,
        filtered: List<Module>,
    ) = panelBodyBottom(panel, filtered) + (BODY_PAD * GlobalSettings.ease(panel.openAnim)).roundToInt()

    private fun panelViewportHeight(
        panel: Panel,
        filtered: List<Module>,
    ) = (panelBodyBottom(panel, filtered) - panelBodyTop(panel.y)).coerceAtLeast(0)

    fun panelMaxScroll(
        panel: Panel,
        filtered: List<Module>,
    ) = (panelContentHeight(panel, filtered) - panelViewportHeight(panel, filtered)).coerceAtLeast(0)

    fun windowsTopY() = if (isBarOnTop()) {
        barY() + barH() + WindowStyle.PAGE_GAP
    } else {
        WindowStyle.PAGE_MARGIN
    }

    fun windowsBottomY() = if (isBarOnTop()) {
        vh() - WindowStyle.PAGE_MARGIN
    } else {
        barY() - WindowStyle.PAGE_GAP
    }

    /** Height of a module's open settings: every row shown, and the padding of the well they sit in. */
    private fun settingsHeight(settings: List<Setting<*>>): Int = settings.sumOf { SettingRows.of(it).height(host) } + SETTINGS_PAD * 2

    /** The settings [module] shows under its row, or null while it is shut. A search that found only its settings opens it to those. */
    fun openSettings(
        panel: Panel,
        module: Module,
    ): List<Setting<*>>? = ModuleSearch.openedBy(module, search.query) ?: if (module in panel.expanded) module.visibleSettings() else null

    fun panelContentHeight(
        panel: Panel,
        filtered: List<Module>,
    ): Int {
        var total = 0
        for (module in filtered) {
            total += MODULE_H
            openSettings(panel, module)?.let { total += settingsHeight(it) }
        }
        return total
    }

    fun clampPanelScroll(
        panel: Panel,
        filtered: List<Module>,
    ) {
        panel.scrollOffset = panel.scrollOffset.coerceIn(0, panelMaxScroll(panel, filtered))
    }

    fun initPanelPositions() {
        placeUnplaced()
        // Re-clamp in case the window was resized or config has off-screen values
        panels.forEach { clampPanel(it, panelW(it)) }
    }

    /**
     * Places columns that have no position yet. If the columns are still in one ordered row they are rearranged; a
     * hand-made layout is kept and the new column goes where it covers none.
     */
    fun placeUnplaced() {
        val fresh = panels.filter { it.x == Int.MIN_VALUE }
        if (fresh.isEmpty()) return
        val placed = panels.filter { it.x != Int.MIN_VALUE }
        if (placed.isEmpty()) {
            panels.forEachIndexed { i, panel ->
                panel.x = arrangedX(i)
                panel.y = contentTop()
            }
            return
        }
        if (placed.all { abs(it.y - placed[0].y) <= 1 } && placed.zipWithNext().all { (a, b) -> b.x > a.x }) {
            arrangePanels()
            // Laid out for now: the frame must not move or zoom them again from the saved layout's size.
            ClickGui.laidOutTop = contentTop()
            ClickGui.laidOutFor = uiScale() to colWidth()
            return
        }
        // The saved columns are still where the saved tab bar had them; the frame moves the new one along with them.
        val top = ClickGui.laidOutTop ?: contentTop()
        for (panel in fresh) {
            val spot = freeSpot(panel, top)
            panel.x = spot?.first ?: arrangedX(panels.indexOf(panel))
            panel.y = spot?.second ?: top
        }
        ConfigManager.markDirty()
    }

    /** The highest, then leftmost, place for [panel] at or below [top] that overlaps no placed column, or null if there is none. */
    private fun freeSpot(
        panel: Panel,
        top: Int,
    ): Pair<Int, Int>? {
        val w = panelW(panel)
        val others = panels.filter { it !== panel && it.x != Int.MIN_VALUE }
        val bottoms = others.associateWith { panelCardBottom(it, it.modules) }
        val xs = (listOf(0) + others.map { it.x + panelW(it) + COL_GAP }).filter { it + w <= vw() }.distinct().sorted()
        val ys =
            (listOf(top) + bottoms.values.map { it + COL_GAP })
                .filter { it >= top && it + CAT_HEADER_H + MODULE_H * MIN_ROWS <= panelAreaBottom() }
                .distinct()
                .sorted()
        for (y in ys) {
            val bottom = cardBottomAt(panel, y)
            for (x in xs) {
                val clear = others.none { o -> x < o.x + panelW(o) && o.x < x + w && y < bottoms.getValue(o) && o.y < bottom }
                if (clear) return x to y
            }
        }
        return null
    }

    private fun cardBottomAt(
        panel: Panel,
        y: Int,
    ): Int {
        val was = panel.y
        panel.y = y
        return panelCardBottom(panel, panel.modules).also { panel.y = was }
    }

    fun clampPanel(
        panel: Panel,
        cw: Int,
    ) {
        panel.x = panel.x.coerceIn(0, (vw() - cw).coerceAtLeast(0))
        panel.y = panel.y.coerceIn(0, (vh() - CAT_HEADER_H).coerceAtLeast(0))
    }

    /** Puts every panel back in one row along the top, the reference layout. */
    fun arrangePanels(resetScroll: Boolean = true) {
        panels.forEachIndexed { i, panel ->
            panel.x = arrangedX(i)
            panel.y = contentTop()
            if (resetScroll) panel.scrollOffset = 0
            clampPanel(panel, panelW(panel))
        }
        ConfigManager.markDirty()
    }

    /** Where Arrange puts column [i]: side by side and centred when the row fits, otherwise overlapping evenly. */
    private fun arrangedX(i: Int): Int {
        val natural = naturalWidth()
        val before = panels.take(i).sumOf { panelW(it) } + i * COL_GAP
        val w = panelW(panels[i])
        if (natural <= vw()) return ((vw() - natural) / 2 + before).coerceIn(0, (vw() - w).coerceAtLeast(0))
        val last = panelW(panels.last())
        val span = (natural - last).coerceAtLeast(1)
        return ((vw() - last).coerceAtLeast(0).toLong() * before / span).toInt().coerceIn(0, (vw() - w).coerceAtLeast(0))
    }

    /** Whether the columns are in the row Arrange makes, give or take a pixel of rounding. */
    fun isArranged() = panels.withIndex().all { (i, p) -> abs(p.x - arrangedX(i)) <= 1 && abs(p.y - contentTop()) <= 1 }

    /** Whether every column sits wholly on screen as placed. */
    fun rowFits(): Boolean = panels.all { it.x >= 0 && it.x + panelW(it) <= vw() && it.y >= 0 && it.y + CAT_HEADER_H <= vh() }

    /**
     * Moves every column so the page looks zoomed about the screen point ([px], [py]) rather than
     * the top-left corner the layout is scaled from.
     */
    fun zoomPanels(
        s0: Float,
        s1: Float,
        px: Double,
        py: Double,
    ) {
        val dx = px / s1 - px / s0
        val dy = py / s1 - py / s0
        for (panel in panels) {
            panel.x = (panel.x + dx).roundToInt()
            panel.y = (panel.y + dy).roundToInt()
        }
    }

    /** A setting's row top relative to its column's top, as currently laid out; null when not shown. */
    fun settingRowOffset(
        panel: Panel,
        setting: Setting<*>,
    ): Int? {
        var contentY = 0
        for (mod in panel.filteredModules(search.query)) {
            contentY += MODULE_H
            val shown = openSettings(panel, mod) ?: continue
            var offset = contentY + SETTINGS_PAD
            for (s in shown) {
                if (s === setting) return CAT_HEADER_H + offset - panel.scrollOffset
                offset += SettingRows.of(s).height(host)
            }
            contentY += settingsHeight(shown)
        }
        return null
    }

    fun hitModule(
        panel: Panel,
        filtered: List<Module>,
        my: Double,
    ): Pair<Module, Int>? {
        val bodyTop = panelBodyTop(panel.y)
        val bodyBottom = panelBodyBottom(panel, filtered)
        if (my < bodyTop || my >= bodyBottom) return null

        var contentY = 0
        for (mod in filtered) {
            val rowY = bodyTop + contentY - panel.scrollOffset
            if (my >= rowY && my < rowY + MODULE_H) return mod to rowY
            contentY += MODULE_H
            openSettings(panel, mod)?.let { contentY += settingsHeight(it) }
        }
        return null
    }

    /** The setting row under [my], and the top of that row. */
    fun hitSetting(
        panel: Panel,
        filtered: List<Module>,
        my: Double,
    ): Pair<Setting<*>, Int>? {
        val bodyTop = panelBodyTop(panel.y)
        val bodyBottom = panelBodyBottom(panel, filtered)
        if (my < bodyTop || my >= bodyBottom) return null

        var contentY = 0
        for (mod in filtered) {
            contentY += MODULE_H
            val shown = openSettings(panel, mod)
            if (shown != null) {
                val blockEnd = contentY + settingsHeight(shown)
                contentY += SETTINGS_PAD
                for (setting in shown) {
                    val h = SettingRows.of(setting).height(host)
                    val rowY = bodyTop + contentY - panel.scrollOffset
                    if (my >= rowY && my < rowY + h) return setting to rowY
                    contentY += h
                }
                contentY = blockEnd
            }
        }
        return null
    }

    /** Brings a column in front of the ones it overlaps. */
    fun raise(panel: Panel) {
        if (stacked.lastOrNull() === panel) return
        stacked.remove(panel)
        stacked.add(panel)
    }

    /** The column drawn on top under the cursor: its body, or with [header] the whole card. */
    fun hoveredPanel(
        mouseX: Double,
        mouseY: Double,
        header: Boolean = false,
    ): Panel? = stacked.lastOrNull { panel ->
        val filtered = panel.filteredModules(search.query)
        val top = if (header) panel.y else panelBodyTop(panel.y)
        val bottom = if (header) panelCardBottom(panel, filtered) else panelBodyBottom(panel, filtered)
        mouseX >= panel.x && mouseX < panel.x + panelW(panel) && mouseY >= top && mouseY < bottom
    }

    /** Which edge of [panel]'s card ([x], [y], [w] wide, down to [bottom]) the point is on, if any. */
    fun resizeEdge(
        panel: Panel,
        x: Int,
        y: Int,
        w: Int,
        bottom: Int,
        mx: Double,
        my: Double,
    ): Edge? {
        if (mx < 0 || my < 0) return null
        val nearRight = mx >= x + w - EDGE_GRAB && mx < x + w + EDGE_GRAB && my >= y && my < bottom + EDGE_GRAB
        // A folded column is only its header, which has no height to drag.
        val nearBottom = panel.openAnim > 0.99f && my >= bottom - EDGE_GRAB && my < bottom + EDGE_GRAB && mx >= x && mx < x + w + EDGE_GRAB
        return when {
            nearRight && nearBottom -> Edge.CORNER
            nearRight -> Edge.RIGHT
            nearBottom -> Edge.BOTTOM
            else -> null
        }
    }

    companion object {
        /** Columns back to front: list order, with the last one clicked on top. A plugin's new column joins on top. */
        val stacked: MutableList<Panel>
            get() {
                val current = ClickGui.panels
                if (stackRevision != Category.revision) {
                    stackOrder.retainAll(current.toSet())
                    current.forEach { if (it !in stackOrder) stackOrder.add(it) }
                    stackRevision = Category.revision
                }
                return stackOrder
            }

        private val stackOrder = ArrayList<Panel>()
        private var stackRevision = Int.MIN_VALUE

        /** How far either side of a column's edge a press grabs it to resize. */
        private const val EDGE_GRAB = 3
    }
}
