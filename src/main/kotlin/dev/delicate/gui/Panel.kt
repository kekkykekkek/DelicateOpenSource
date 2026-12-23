package dev.delicate.gui

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.setting.ColorSetting
import dev.delicate.module.setting.Setting

class Panel(
    val category: Category,
) {
    companion object {
        /** Height of every module, setting and header row: the ClickGUI module's Row Height. */
        val SETTING_HEIGHT: Int get() = ClickGuiModule.instance?.rowHeight?.value ?: 16
        const val PICKER_H = 64

        /** The narrowest and widest a column can be dragged to. */
        const val MIN_WIDTH = 80
        const val MAX_WIDTH = 260
    }

    val expanded = mutableSetOf<Module>()

    /** Folded down to its header by a right-click on it. */
    var collapsed = false

    /** 1 open, 0 folded; eases between the two. */
    var openAnim = 1f

    /**
     * Where the column is drawn, easing toward [x] and [y] after an Arrange or a clamp so it glides
     * there instead of jumping.
     */
    var drawX = Float.NaN
    var drawY = Float.NaN
    var scrollOffset = 0
    var x: Int = Int.MIN_VALUE
    var y: Int = Int.MIN_VALUE

    /** Width this column was dragged to, or null to follow the ClickGUI's Width. */
    var width: Int? = null

    /** Tallest this column grows, header included, as dragged by its bottom edge; null follows Max Height. */
    var height: Int? = null

    private var cachedModules: List<Module>? = null
    private var cachedRevision = -1

    private var lastQuery: String? = null
    private var lastFiltered: List<Module> = emptyList()

    val modules: List<Module>
        get() {
            // Plugins add and remove modules while the client runs, so the cache holds only until the list moves.
            if (cachedRevision == ModuleManager.revision) cachedModules?.let { return it }
            val slice = ModuleManager.modules.filter { it.category == category }
            if (ModuleManager.modules.isNotEmpty()) {
                cachedModules = slice
                cachedRevision = ModuleManager.revision
                lastQuery = null
            }
            return slice
        }

    fun filteredModules(query: String): List<Module> {
        if (query.isEmpty()) return modules
        if (query == lastQuery) return lastFiltered

        val filtered = modules.filter { ModuleSearch.matches(it, query) }
        lastQuery = query
        lastFiltered = filtered
        return filtered
    }
}

val Setting<*>.rowHeight: Int get() =
    when (this) {
        is ColorSetting -> Panel.SETTING_HEIGHT
        else -> Panel.SETTING_HEIGHT
    }
