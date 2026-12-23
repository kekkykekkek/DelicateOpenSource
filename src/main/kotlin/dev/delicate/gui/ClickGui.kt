package dev.delicate.gui

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.config.ConfigManager
import dev.delicate.config.GlobalSettings
import dev.delicate.gui.ColumnDrags.Edge
import dev.delicate.gui.ColumnDrags.PanelDrag
import dev.delicate.gui.ColumnDrags.ResizeDrag
import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.Fonts
import dev.delicate.gui.font.SharpFonts
import dev.delicate.gui.kit.Anim
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.settings.ColorRow
import dev.delicate.gui.settings.RowHost
import dev.delicate.gui.settings.SettingRow
import dev.delicate.gui.settings.SettingRows
import dev.delicate.gui.windows.WindowManager
import dev.delicate.module.Category
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.setting.*
import dev.delicate.render.ColorSync
import dev.delicate.render.FrameClock
import dev.delicate.render.Render2D
import dev.delicate.util.input.Keys
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import kotlin.math.abs
import kotlin.math.roundToInt

class ClickGui(
    val previousScreen: Screen? = null,
) : Screen(Component.literal("Delicate")) {
    companion object {
        /** One panel per category; plugins add and remove categories, so the list follows [Category.revision]. */
        internal val panels: List<Panel>
            get() {
                if (panelRevision != Category.revision) {
                    val wanted = Category.entries
                    panelFor.keys.retainAll(wanted.toSet())
                    panelList = wanted.map { category -> panelFor.getOrPut(category) { Panel(category) } }
                    panelRevision = Category.revision
                }
                return panelList
            }

        private val panelFor = HashMap<Category, Panel>()
        private var panelList: List<Panel> = emptyList()
        private var panelRevision = -1

        /** Every column back to the ClickGUI's Width and Max Height. */
        fun resetColumnSizes() {
            panels.forEach {
                it.width = null
                it.height = null
            }
        }

        private val C_OVERLAY get() = (ClickGuiModule.instance?.dim?.value ?: 0x90) shl 24

        /** Scale and column width the panels were last laid out for. */
        internal var laidOutFor: Pair<Float, Int>? = null

        internal val LAYOUT_UNKNOWN = -1f to -1

        /** Where the columns' area started when they were last laid out, which moves with the tab bar. */
        internal var laidOutTop: Int? = null

        internal const val ANIM_RATE = 14f

        internal const val TAB_ANIM_RATE = 20f

        private const val OPEN_MS = 220f

        /** GUI units the GUI rises through as it opens. */
        private const val OPEN_RISE = 10f

        private val clock = FrameClock()

        internal fun approach(
            current: Float,
            target: Float,
            rate: Float = ANIM_RATE,
        ): Float = clock.approach(current, target, rate)

        internal fun <K> animate(
            store: MutableMap<K, Float>,
            key: K,
            target: Float,
            rate: Float = ANIM_RATE,
        ): Float {
            val current = store[key] ?: target
            val next = if (kotlin.math.abs(target - current) < 0.002f) target else approach(current, target, rate)
            store[key] = next
            return next
        }
    }

    var currentPage = GuiPage.MODULES
    private val search = SearchBar()

    private var openedAt = 0L

    /** The key a bind prompt just took, which the open-key handler must not also act on. */
    private var justBound = Keys.UNKNOWN

    /** The setting row taking keys: a text field, a number being typed, or a bind waiting for a key. */
    private var focused: SettingRow<*>? = null

    /** The setting row a held mouse button is dragging: a slider or a colour picker. */
    private var dragging: SettingRow<*>? = null

    private fun rowOf(setting: Setting<*>): SettingRow<*> = SettingRows.of(setting)

    /** Gives [row] the keyboard; the row that had it keeps what was typed. */
    private fun focusRow(row: SettingRow<*>?) {
        val old = focused
        if (old === row) return
        focused = row
        old?.blur(keep = true)
        if (row != null) search.focused = false
    }

    private val host =
        object : RowHost {
            override val font get() = minecraft.font

            override fun approach(
                current: Float,
                target: Float,
                rate: Float,
            ) = clock.approach(current, target, rate)

            override val focused get() = this@ClickGui.focused

            override fun focus(row: SettingRow<*>?) = focusRow(row)

            override val dragging get() = this@ClickGui.dragging

            override fun startDrag(row: SettingRow<*>) {
                this@ClickGui.dragging = row
            }

            override fun projectX(x: Double) = this@ClickGui.projectX(x)

            override val uiScale get() = layout.uiScale()

            override fun keyBound(key: Int) {
                justBound = key
            }

            override var clipboard: String
                get() = minecraft.keyboardHandler.clipboard
                set(value) {
                    minecraft.keyboardHandler.clipboard = value
                }

            override fun highlighted(setting: Setting<*>) = search.query.isNotEmpty() && ModuleSearch.hits(setting, search.query)
        }

    private val layout: ColumnLayout = ColumnLayout(this, search, host) { drags.resizeDrag?.scale }
    private val drags: ColumnDrags = ColumnDrags(layout)

    /** True, once, when [key] was just pressed to answer a bind prompt. */
    fun consumeBoundKey(key: Int): Boolean {
        val hit = key == justBound
        justBound = Keys.UNKNOWN
        return hit
    }

    private val tooltip = GuiTooltip()
    private val painter = ColumnPainter(layout, drags, search, host, tooltip)

    private val tabBar = TabBar()
    private val windowManager = WindowManager()
    private val SCROLL_STEP = 14

    override fun init() {
        GuiHint.opened()
        clock.reset()
        if (openedAt == 0L) openedAt = System.currentTimeMillis()
        layout.initPanelPositions()
        GuiParticles.fill(width, height)
        windowManager.init()
    }

    /**
     * Progress of the open animation, 0..1. Guarded on first use rather than set in the constructor
     * so a window resize.
     */
    private fun openProgress(): Float {
        if (openedAt == 0L || ClickGuiModule.instance?.openAnimation?.value == false) return 1f
        return ((System.currentTimeMillis() - openedAt).toFloat() / OPEN_MS).coerceIn(0f, 1f)
    }

    /**
     * How far below its place the GUI still is while opening. It slides rather than zooms, because scaling
     * pixel-rasterised text shimmers.
     */
    private fun openRise(): Float = (1f - GlobalSettings.ease(openProgress())) * OPEN_RISE

    /** Screen position with only the open animation undone: the HUD editor's space. */
    private fun openX(x: Double) = x

    private fun openY(y: Double) = y - openRise()

    /** Where layout x [v] lands on the screen: the inverse of [unprojectX]. */
    private fun projectX(v: Double): Double = v * layout.uiScale()

    /** Layout position: the open animation and then the Scale setting undone. */
    private fun unprojectX(x: Double) = openX(x) / layout.uiScale()

    private fun unprojectY(y: Double) = openY(y) / layout.uiScale()

    override fun render(
        context: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        delta: Float,
    ) {
        clock.tick()
        Anim.frame()
        syncTextInput()
        // The palette's rainbow and gradient move on with the GUI's frames too, world or no world.
        ColorSync.beginFrame()
        GuiTheme.flat()

        // The HUD editor dims the world less, so the HUD it is arranging stays easy to see.
        val dim = if (currentPage == GuiPage.HUD_EDITOR) 0.35f else 1f
        Render2D.rect(context, 0, 0, width, height, Render2D.scaleAlpha(C_OVERLAY, GlobalSettings.ease(openProgress()) * dim))
        val glow = GuiTheme.glowArgb
        if (glow != 0) {
            val faded = Render2D.scaleAlpha(glow, GlobalSettings.ease(openProgress()))
            Render2D.gradientV(context, 0, height / 2, width, height, faded and 0xFFFFFF, faded)
        }

        if (ClickGuiModule.instance?.particles?.value != false && currentPage != GuiPage.HUD_EDITOR) {
            GuiParticles.draw(context, width, height, mouseX.toFloat(), mouseY.toFloat(), GlobalSettings.ease(openProgress()))
        }

        val current = layout.uiScale() to layout.colWidth()
        val drag = drags.layoutDrag
        if (drag != null) {
            drags.followLayoutDrag(drag)
        } else {
            // A profile loaded from the Windows tab may lack a newer category's column.
            layout.placeUnplaced()
            // The tab bar moved: the columns move with it, keeping where they were dragged.
            val top = layout.contentTop()
            laidOutTop?.let { old -> if (old != top) panels.forEach { it.y += top - old } }
            laidOutTop = top
            val prev = laidOutFor
            if (prev != null && prev != current) {
                if (prev == LAYOUT_UNKNOWN || prev.second != current.second) {
                    layout.arrangePanels()
                } else {
                    layout.zoomPanels(prev.first, current.first, width / 2.0, 0.0)
                    if (!layout.rowFits()) layout.arrangePanels()
                }
            }
            panels.forEach { layout.clampPanel(it, layout.panelW(it)) }
        }
        laidOutFor = current

        val rise = openRise()
        val matrices = context.pose()
        val scaling = rise > 0.01f

        if (scaling) {
            matrices.pushMatrix()
            matrices.translate(0f, rise)
        }

        if (currentPage == GuiPage.HUD_EDITOR) {
            HudEditor.resetAtBottom = layout.isBarOnTop()
            val overPanel = HudPanel.contains(unprojectX(mouseX.toDouble()), unprojectY(mouseY.toDouble()))
            val hx = if (overPanel) -1 else openX(mouseX.toDouble()).toInt()
            val hy = if (overPanel) -1 else openY(mouseY.toDouble()).toInt()
            HudEditor.render(context, minecraft.font, width, height, hx, hy)
        }

        val ui = layout.uiScale()
        val userScaled = abs(ui - 1f) > 0.001f
        if (userScaled) {
            matrices.pushMatrix()
            matrices.scale(ui, ui)
        }
        // Text from here on is drawn under the Scale, from fonts made at that size.
        SharpFonts.guiDensity = ui
        Fonts.guiPass = true

        val mx = unprojectX(mouseX.toDouble())
        val my = unprojectY(mouseY.toDouble())

        tooltip.beginFrame()
        painter.hoveredColor = null

        when (currentPage) {
            GuiPage.MODULES -> painter.drawModulesPage(context, mx, my)
            GuiPage.WINDOWS, GuiPage.WAYPOINTS, GuiPage.PLUGINS -> drawWindowsPage(context, mx.toInt(), my.toInt())
            GuiPage.HUD_EDITOR -> HudPanel.render(context, minecraft.font, layout.vw(), layout.vh(), mx.toInt(), my.toInt())
        }

        if (currentPage == GuiPage.MODULES) search.draw(context, minecraft.font, layout.searchX(), layout.searchY(), mx.toInt(), my.toInt(), layout.classic)
        tabBar.draw(context, minecraft.font, layout.barX(), layout.barY(), currentPage, mx.toInt(), my.toInt(), layout.classic)
        tooltip.claimSettingTip(busy = drags.panelDrag != null || dragging != null)
        tooltip.draw(context, minecraft.font, mx.toInt(), my.toInt(), layout.vw(), layout.vh())

        Fonts.guiPass = false
        if (userScaled) matrices.popMatrix()
        if (scaling) matrices.popMatrix()
    }

    private fun drawWindowsPage(
        context: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
    ) {
        windowManager.render(currentPage, context, minecraft.font, layout.vw(), layout.windowsTopY(), layout.windowsBottomY(), mouseX, mouseY)
    }

    override fun mouseClicked(
        click: MouseButtonEvent,
        doubled: Boolean,
    ): Boolean {
        val clickX = unprojectX(click.x)
        val clickY = unprojectY(click.y)

        // A bind prompt takes middle and side buttons as the bind, and right-click clears it.
        if (focused?.focusedMouse(host, click.button(), click.modifiers()) == true) return true

        // Clicking anywhere keeps what was typed; clicking a text setting refocuses below.
        focusRow(null)

        // Search bar (modules page only)
        if (currentPage == GuiPage.MODULES) {
            if (search.click(layout.searchX(), layout.searchY(), clickX, clickY)) return true
            if (search.onArrange(minecraft.font, layout.searchX(), layout.searchY(), clickX, clickY, layout.classic)) {
                layout.arrangePanels()
                return true
            }
        }

        tabBar.pageAt(layout.barX(), layout.barY(), clickX, clickY)?.let {
            currentPage = it
            return true
        }

        if (currentPage == GuiPage.HUD_EDITOR) {
            // The element list sits over the canvas, so it is asked first.
            if (!HudPanel.clicked(clickX, clickY, click.button())) {
                HudEditor.mouseClicked(minecraft.font, openX(click.x).toInt(), openY(click.y).toInt(), click.button(), width, height)
            }
            return true
        }

        if (windowManager.handles(currentPage)) {
            windowManager.mouseClicked(currentPage, clickX, clickY, click.button(), layout.vw(), layout.windowsTopY(), layout.windowsBottomY(), doubled)
            return true
        }

        if (currentPage == GuiPage.MODULES) {
            layout.hoveredPanel(clickX, clickY, header = true)?.let { layout.raise(it) }

            // An edge grabbed to resize, on the column drawn on top; a double click puts that size back.
            if (click.button() == InputConstants.MOUSE_BUTTON_LEFT) {
                for (panel in ColumnLayout.stacked.asReversed()) {
                    val w = layout.panelW(panel)
                    val bottom = layout.panelCardBottom(panel, panel.filteredModules(search.query))
                    val edge = layout.resizeEdge(panel, panel.x, panel.y, w, bottom, clickX, clickY)
                    if (edge == null) {
                        if (clickX >= panel.x && clickX < panel.x + w && clickY >= panel.y && clickY < bottom) break
                        continue
                    }
                    if (doubled) {
                        if (edge != Edge.BOTTOM) panel.width = null
                        if (edge != Edge.RIGHT) panel.height = null
                        ConfigManager.markDirty()
                        return true
                    }
                    drags.resizeDrag = ResizeDrag(panel, edge, clickX, clickY, w, bottom - panel.y, layout.uiScale(), layout.isArranged())
                    return true
                }
            }

            // Panels are drawn in stacking order, so the last one under the cursor is on top.
            for (panel in ColumnLayout.stacked.asReversed()) {
                val cx = panel.x
                val cw = layout.panelW(panel)
                if (clickX < cx || clickX >= cx + cw) continue

                // Header: drag with the left button, fold the column shut with the right or with its chevron.
                if (clickY >= panel.y && clickY < panel.y + layout.CAT_HEADER_H) {
                    if (click.button() == InputConstants.MOUSE_BUTTON_RIGHT || (!layout.classic && clickX >= cx + cw - Icons.SIZE - 8)) {
                        panel.collapsed = !panel.collapsed
                        ConfigManager.markDirty()
                    } else {
                        drags.panelDrag = PanelDrag(panel, (clickX - cx).toInt(), (clickY - panel.y).toInt())
                    }
                    return true
                }

                val filtered = panel.filteredModules(search.query)
                layout.clampPanelScroll(panel, filtered)

                val settingHit = layout.hitSetting(panel, filtered, clickY)
                if (settingHit != null) {
                    val (setting, settingY) = settingHit
                    // Before the click moves the value, so the drag starts from the old layout.
                    if (click.button() == InputConstants.MOUSE_BUTTON_LEFT && (setting is IntSetting || setting is FloatSetting)) {
                        drags.beginLayoutDrag(panel, setting, openX(click.x), openY(click.y))
                    }
                    rowOf(setting).click(host, cx, settingY, cw, clickX, clickY, click.button())
                    return true
                }

                val modHit = layout.hitModule(panel, filtered, clickY) ?: continue
                val (module, _) = modHit
                // SDL numbers the buttons from 1 (left, middle, right), where GLFW started at 0.
                when (click.button()) {
                    InputConstants.MOUSE_BUTTON_LEFT -> module.toggle()

                    InputConstants.MOUSE_BUTTON_RIGHT ->
                        if (module.visibleSettings().isNotEmpty()) {
                            if (module in panel.expanded) {
                                panel.expanded.remove(module)
                            } else {
                                panel.expanded.add(module)
                            }
                            layout.clampPanelScroll(panel, filtered)
                        }
                }
                return true
            }
        }

        return true
    }

    private fun scrollDelta(vertical: Double): Int {
        if (vertical == 0.0) return 0
        val delta = (-vertical * SCROLL_STEP).toInt()
        return if (delta != 0) {
            delta
        } else if (vertical > 0) {
            -1
        } else {
            1
        }
    }

    override fun mouseDragged(
        click: MouseButtonEvent,
        dY: Double,
        offsetY: Double,
    ): Boolean {
        val dragX = unprojectX(click.x)
        val dragY = unprojectY(click.y)

        if (currentPage == GuiPage.HUD_EDITOR) {
            if (!HudPanel.dragged(dragX, dragY)) HudEditor.mouseDragged(openX(click.x).toInt(), openY(click.y).toInt(), width, height)
            return true
        }
        if (windowManager.handles(currentPage) &&
            windowManager.mouseDragged(currentPage, dragX, dragY, click.button(), layout.vw(), layout.windowsTopY(), layout.windowsBottomY())
        ) {
            return true
        }
        val rd = drags.resizeDrag
        if (rd != null) {
            if (rd.edge != Edge.BOTTOM) {
                rd.panel.width = (rd.startW + (dragX - rd.startX)).roundToInt().coerceIn(Panel.MIN_WIDTH, Panel.MAX_WIDTH)
                if (rd.arranged) {
                    // Keep the row: the columns after this one move along, and this one stays where it was grabbed.
                    val x = rd.panel.x
                    layout.arrangePanels(resetScroll = false)
                    val shift = x - rd.panel.x
                    panels.forEach { it.x += shift }
                }
            }
            if (rd.edge != Edge.RIGHT) {
                val least = layout.CAT_HEADER_H + layout.MODULE_H * 2 + layout.BODY_PAD
                rd.panel.height = (rd.startH + (dragY - rd.startY)).roundToInt().coerceIn(least, (layout.vh() - rd.panel.y).coerceAtLeast(least))
            }
            layout.clampPanel(rd.panel, layout.panelW(rd.panel))
            return true
        }
        val pd = drags.panelDrag
        if (pd != null) {
            pd.panel.x = (dragX - pd.offsetX).toInt()
            pd.panel.y = (dragY - pd.offsetY).toInt()
            layout.clampPanel(pd.panel, layout.panelW(pd.panel))
            return true
        }
        dragging?.dragTo(host, dragX, dragY, click.x)
        return true
    }

    override fun mouseReleased(click: MouseButtonEvent): Boolean {
        HudEditor.mouseReleased(width, height)
        if (windowManager.handles(currentPage)) {
            windowManager.mouseReleased(
                currentPage,
                unprojectX(click.x),
                unprojectY(click.y),
                click.button(),
                layout.vw(),
                layout.windowsTopY(),
                layout.windowsBottomY(),
            )
        }
        drags.resizeDrag?.let { rd ->
            // Let go, Fit To Screen may pick a new size; a tidy row is laid out again at it.
            if (rd.arranged && rd.edge != Edge.BOTTOM) {
                drags.resizeDrag = null
                layout.arrangePanels(resetScroll = false)
                laidOutFor = layout.uiScale() to layout.colWidth()
            }
            ConfigManager.markDirty()
        }
        drags.resizeDrag = null
        drags.panelDrag = null
        dragging = null
        drags.endLayoutDrag()
        return true
    }

    override fun charTyped(input: CharacterEvent): Boolean {
        if (windowManager.handles(currentPage) && windowManager.charTyped(currentPage, input.codepointAsString(), 0)) return true
        val row = focused
        if (row != null && row.takesText) {
            row.charTyped(host, input.codepointAsString())
            return true
        }
        // Only a search bar that was clicked, or opened with Ctrl+F, takes typing.
        if (search.focused) {
            search.query += input.codepointAsString()
            return true
        }
        return super.charTyped(input)
    }

    /** Ctrl as the event reports it, or as the keyboard has it held, whichever says so. */
    private fun controlDown(input: KeyEvent): Boolean {
        if (input.hasControlDown()) return true
        val window = minecraft.window
        return InputConstants.isKeyDown(net.minecraft.client.Minecraft.getInstance().window, InputConstants.KEY_LCONTROL) || InputConstants.isKeyDown(net.minecraft.client.Minecraft.getInstance().window, InputConstants.KEY_RCONTROL)
    }

    override fun keyReleased(input: KeyEvent): Boolean {
        if (focused?.keyReleased(host, input) == true) return true
        return super.keyReleased(input)
    }

    override fun keyPressed(input: KeyEvent): Boolean {
        if (windowManager.handles(currentPage) && windowManager.keyPressed(currentPage, input.key, input.scancode, input.modifiers)) return true
        focused?.let {
            // Swallowed, so typing or binding never triggers keybinds or closes the GUI.
            it.keyPressed(host, input)
            return true
        }

        if (search.focused) {
            search.keyPressed(input.key)
            return true
        }

        if (currentPage == GuiPage.HUD_EDITOR && HudEditor.keyPressed(input.key, controlDown(input), input.hasShiftDown(), width, height)) return true

        // Ctrl+F jumps to the search bar.
        if (currentPage == GuiPage.MODULES && input.key == InputConstants.KEY_F && input.hasControlDown()) {
            search.focused = true
            return true
        }

        val color = painter.hoveredColor?.let { rowOf(it) as ColorRow }
        if (color != null) {
            if (input.key == InputConstants.KEY_C && input.hasControlDown()) {
                color.copy(host)
                return true
            }
            if (input.isPaste()) {
                color.paste(host)
                return true
            }
        }
        return super.keyPressed(input)
    }

    override fun mouseScrolled(
        mouseX: Double,
        mouseY: Double,
        horizontal: Double,
        vertical: Double,
    ): Boolean {
        val sx = unprojectX(mouseX)
        val sy = unprojectY(mouseY)

        if (windowManager.handles(currentPage) &&
            windowManager.mouseScrolled(currentPage, sx, sy, horizontal, vertical, layout.vw(), layout.windowsTopY(), layout.windowsBottomY())
        ) {
            return true
        }
        if (currentPage == GuiPage.HUD_EDITOR && HudPanel.scrolled(sx, sy, vertical)) return true
        if (currentPage == GuiPage.HUD_EDITOR && HudEditor.mouseScrolled(openX(mouseX).toInt(), openY(mouseY).toInt(), vertical, width, height)) return true

        if (currentPage == GuiPage.MODULES) {
            val panel = layout.hoveredPanel(sx, sy)
            if (panel != null) {
                val filtered = panel.filteredModules(search.query)
                layout.clampPanelScroll(panel, filtered)

                // Over an open checklist the wheel scrolls the list, not the column.
                val hit = layout.hitSetting(panel, filtered, sy)
                if (hit != null && rowOf(hit.first).scroll(panel.x, hit.second, layout.panelW(panel), sx, sy, vertical)) return true
                val maxScroll = layout.panelMaxScroll(panel, filtered)
                val newOffset = (panel.scrollOffset + scrollDelta(vertical)).coerceIn(0, maxScroll)
                if (newOffset != panel.scrollOffset) panel.scrollOffset = newOffset
                return true
            }
        }

        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical)
    }

    override fun isPauseScreen() = false

    // Later versions need text input switched on for typed characters; 1.21.11 needs nothing here.
    private fun syncTextInput() {
        val wants =
            focused?.takesText == true ||
                search.focused ||
                (windowManager.handles(currentPage) && windowManager.wantsTextInput(currentPage))

        // 1.21.11 GLFW always sends chars, so there is no text input to toggle.
        @Suppress("UNUSED_VARIABLE")
        val unused = wants
    }

    override fun removed() {
        // Closed mid-drag (the open key, a disconnect): the drag never gets its release.
        drags.endLayoutDrag()
        dragging = null
        drags.resizeDrag = null
        windowManager.release()
        HudEditor.release()
        super.removed()
    }

    override fun onClose() {
        focused?.blur(keep = false)
        focused = null
        SettingRows.settleAll()
        ColumnPainter.forgetFades()
        tabBar.forgetHover()
        tooltip.clear()
        ConfigManager.markDirty()
        ConfigManager.saveIfDirty()
        minecraft.setScreen(previousScreen)
    }
}
