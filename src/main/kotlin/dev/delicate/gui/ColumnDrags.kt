package dev.delicate.gui

import dev.delicate.config.ConfigManager
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.setting.Setting
import kotlin.math.roundToInt

/** The ClickGUI's column drags: a column by its header, by an edge to resize it, and the layout under one of its own sliders. */
internal class ColumnDrags(
    private val layout: ColumnLayout,
) {
    private val panels get() = ClickGui.panels

    /** A drag on one of the ClickGUI's own layout sliders, and the layout it started from. */
    class LayoutDrag(
        val setting: Setting<*>,
        val panel: Panel,
        val pivotX: Double,
        val pivotY: Double,
        val startScale: Float,
        val startX: IntArray,
        val startY: IntArray,
        val rowOffset: Int,
        /** The columns were in the Arrange row when grabbed, so they go back to one after. */
        val wasArranged: Boolean,
    )

    var layoutDrag: LayoutDrag? = null

    data class PanelDrag(
        val panel: Panel,
        val offsetX: Int,
        val offsetY: Int,
    )

    var panelDrag: PanelDrag? = null

    /** The edge of a column being dragged to resize it. */
    enum class Edge { RIGHT, BOTTOM, CORNER }

    class ResizeDrag(
        val panel: Panel,
        val edge: Edge,
        val startX: Double,
        val startY: Double,
        val startW: Int,
        val startH: Int,
        val scale: Float,
        /** The columns stood in the Arrange row, so the ones beside this one move aside as it widens. */
        val arranged: Boolean,
    )

    var resizeDrag: ResizeDrag? = null

    /** Grabs the layout as it stands when [setting] is one of the ClickGUI's own sliders, pressed at the pivot. */
    fun beginLayoutDrag(
        panel: Panel,
        setting: Setting<*>,
        pivotX: Double,
        pivotY: Double,
    ) {
        val style = ClickGuiModule.instance ?: return
        if (!style.isLayout(setting)) return
        // Width sets every column; ones dragged to their own width follow it again.
        if (setting === style.columnWidth) panels.forEach { it.width = null }
        layoutDrag =
            LayoutDrag(
                setting = setting,
                panel = panel,
                pivotX = pivotX,
                pivotY = pivotY,
                startScale = layout.uiScale(),
                startX = IntArray(panels.size) { panels[it].x },
                startY = IntArray(panels.size) { panels[it].y },
                rowOffset = layout.settingRowOffset(panel, setting) ?: 0,
                wasArranged = layout.isArranged(),
            )
    }

    /** Rebuilt from the positions the drag started with each frame, rather than nudged frame to frame. */
    fun followLayoutDrag(drag: LayoutDrag) {
        val style = ClickGuiModule.instance ?: return
        val index = panels.indexOf(drag.panel)
        when {
            style.isScale(drag.setting) -> {
                val s = layout.uiScale()
                val dx = drag.pivotX / s - drag.pivotX / drag.startScale
                val dy = drag.pivotY / s - drag.pivotY / drag.startScale
                panels.forEachIndexed { i, panel ->
                    panel.x = (drag.startX[i] + dx).roundToInt()
                    panel.y = (drag.startY[i] + dy).roundToInt()
                }
            }

            drag.setting === style.columnWidth -> {
                layout.arrangePanels(resetScroll = false)
                val shift = drag.startX[index] - drag.panel.x
                panels.forEachIndexed { i, panel ->
                    panel.x += shift
                    panel.y = drag.startY[i]
                }
            }

            else -> {
                val now = layout.settingRowOffset(drag.panel, drag.setting) ?: return
                drag.panel.y = drag.startY[index] + drag.rowOffset - now
            }
        }
    }

    /** The drag let go: tidy what it left, which the columns then glide into. */
    fun endLayoutDrag() {
        val drag = layoutDrag ?: return
        layoutDrag = null
        val style = ClickGuiModule.instance ?: return
        when {
            style.isScale(drag.setting) -> {
                style.tidyScale()
                if (drag.wasArranged || !layout.rowFits()) layout.arrangePanels()
            }

            drag.setting === style.columnWidth -> layout.arrangePanels()

            else -> drag.panel.y = drag.startY[panels.indexOf(drag.panel)]
        }
        // Counted as the layout already, so the tidied scale is not taken as a change.
        ClickGui.laidOutFor = layout.uiScale() to layout.colWidth()
        panels.forEach { layout.clampPanel(it, layout.panelW(it)) }
        ConfigManager.markDirty()
    }
}
