package dev.delicate.gui.windows

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.config.ConfigManager
import dev.delicate.gui.GuiPage
import dev.delicate.gui.GuiTheme
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.kit.Anim
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.render.Render2D
import dev.delicate.util.ClassScanner
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Owns every [WindowPage], decides which ones a tab shows, and handles moving and resizing. Placement is kept in
 * [WindowLayout]; untouched windows follow a default tiling, and a double click on a title bar returns a window to it.
 */
class WindowManager {
    private var windows: List<WindowPage> = emptyList()

    /** The window being moved or resized, how, and where it started. */
    private class Drag(
        val window: WindowPage,
        val edges: Int,
        val startX: Double,
        val startY: Double,
        val start: WindowLayout.Frame,
    )

    private var drag: Drag? = null

    /** The window that took the last click: it gets the keyboard. */
    private var focused: WindowPage? = null

    /** Edges a snapped drag lined up with this frame, for the guides. */
    private val guidesX = ArrayList<Int>()
    private val guidesY = ArrayList<Int>()

    /** Scans once: `Screen.init` re-runs on every resize, and the pages keep their state across it. */
    fun init() {
        if (windows.isNotEmpty()) return
        windows = ClassScanner.scan("dev.delicate.gui.windows.impl", WindowPage::class.java).sortedBy { it.order }
    }

    /** True when [page] is one of the tabs whose content is drawn by this manager. */
    fun handles(page: GuiPage): Boolean = ids(page).isNotEmpty()

    // ---- layout ----

    /** The area windows may use on a tab: inside the page margins, clear of the tab bar. */
    private class Area(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    )

    private fun area(
        screenW: Int,
        topY: Int,
        bottomY: Int,
    ) = Area(EDGE_MARGIN, topY, screenW - EDGE_MARGIN, bottomY)

    /** Where [window] is: as moved, held inside [area], or its default place. */
    private fun frame(
        window: WindowPage,
        page: GuiPage,
        area: Area,
        screenW: Int,
    ): WindowLayout.Frame {
        // A copy: held inside a small screen for now, the saved place stays as it was for when there is room again.
        val saved = WindowLayout.frames[window.id]?.copy()
        val f = saved ?: defaults(page, screenW, area)[window.id]?.let { WindowLayout.Frame(it.x, it.y, it.w, it.h) } ?: WindowLayout.Frame(area.left, area.top, window.minW, window.minH)
        return clamp(f, window, area)
    }

    private fun clamp(
        f: WindowLayout.Frame,
        window: WindowPage,
        area: Area,
    ): WindowLayout.Frame {
        val maxW = (area.right - area.left).coerceAtLeast(window.minW)
        val maxH = (area.bottom - area.top).coerceAtLeast(MIN_TITLE)
        f.w = f.w.coerceIn(minOf(window.minW, maxW), maxW)
        f.h = f.h.coerceIn(minOf(window.minH, maxH), maxH)
        f.x = f.x.coerceIn(area.left, (area.right - f.w).coerceAtLeast(area.left))
        f.y = f.y.coerceIn(area.top, (area.bottom - f.h).coerceAtLeast(area.top))
        return f
    }

    /** The windows a tab shows, from the back to the front. */
    private fun stack(page: GuiPage): List<WindowPage> {
        val shown = windowsOn(page)
        return shown.sortedBy { w -> WindowLayout.order.indexOf(w.id).let { if (it < 0) -1 else it } }
    }

    // ---- drawing ----

    fun render(
        page: GuiPage,
        context: GuiGraphicsExtractor,
        tr: Font,
        screenW: Int,
        topY: Int,
        bottomY: Int,
        mouseX: Int,
        mouseY: Int,
    ) {
        val area = area(screenW, topY, bottomY)
        val stack = stack(page)
        val frames = stack.associateWith { frame(it, page, area, screenW) }
        val mx = mouseX.toDouble()
        val my = mouseY.toDouble()
        val top = drag?.window ?: stack.lastOrNull { frames.getValue(it).bounds().contains(mx, my) || edgesAt(frames.getValue(it), mx, my) != 0 }

        for (window in stack) {
            val f = frames.getValue(window)
            val hot = window === top
            drawFrame(context, tr, window, f, hot, mx, my)
            val content = WindowBounds(f.x, f.y + TITLE_H, f.w, (f.h - TITLE_H).coerceAtLeast(0))
            Render2D.pushScissor(context, content.x, content.y, content.right, content.bottom)
            window.render(context, tr, content, if (hot) mouseX else -1, if (hot) mouseY else -1)
            Render2D.popScissor(context)
            // The outline last, over whatever the content drew at its edges.
            Render2D.strokeRounded(context, f.x.toFloat(), f.y.toFloat(), (f.x + f.w).toFloat(), (f.y + f.h).toFloat(), Ui.radius.toFloat(), if (window === focused) Ui.mix(Ui.outline, Ui.accent, 0.45f) else Ui.outline)
        }

        drawGuides(context, area)

        // The cursor shows what a press would do.
        val d = drag
        val edges = d?.edges ?: top?.let { edgesAt(frames.getValue(it), mx, my) } ?: 0
        when {
            edges == MOVE -> context.requestCursor(Cursors.MOVE)
            edges != 0 -> context.requestCursor(cursorFor(edges))
            top != null && d == null && inTitle(frames.getValue(top), mx, my) -> context.requestCursor(Cursors.MOVE)
        }
    }

    /** The window's frame: shadow, body, and the title bar with its icon and name. */
    private fun drawFrame(
        context: GuiGraphicsExtractor,
        tr: Font,
        window: WindowPage,
        f: WindowLayout.Frame,
        hot: Boolean,
        mx: Double,
        my: Double,
    ) {
        val radius = Ui.radius.toFloat()
        val x2 = f.x + f.w
        val y2 = f.y + f.h
        Widgets.panel(context, f.x, f.y, x2, y2, radius, outline = 0)

        GuiTheme.row(f.y)
        val accentTitle = ClickGuiModule.instance?.accentHeaders == true
        val titleHover = Anim.bool(window.id to "title", hot && inTitle(f, mx, my), Anim.FAST)
        val ink: Int
        val iconInk: Int
        if (accentTitle) {
            val fill = Ui.mix(Ui.header, 0xFFFFFFFF.toInt(), 0.06f * titleHover)
            Render2D.fillRounded(context, f.x.toFloat(), f.y.toFloat(), x2.toFloat(), (f.y + TITLE_H).toFloat(), radius, fill, Ui.mix(fill, 0xFF000000.toInt(), 0.32f), Render2D.CORNERS_TOP)
            ink = if (Ui.luminance(Ui.header) > 0.62f) 0xFF14141C.toInt() else 0xFFFFFFFF.toInt()
            iconInk = ink
        } else {
            if (titleHover > 0.01f) Render2D.fillRounded(context, f.x.toFloat(), f.y.toFloat(), x2.toFloat(), (f.y + TITLE_H).toFloat(), radius, Ui.fade(Ui.hoverOverlay, titleHover * 0.6f), corners = Render2D.CORNERS_TOP)
            Widgets.separator(context, f.x, x2, f.y + TITLE_H - 1)
            ink = Ui.textPrimary
            iconInk = Ui.accent
        }
        GuiTheme.flat()

        val textY = f.y + (TITLE_H - tr.lineHeight) / 2
        Icons.draw(context, tr, window.icon, f.x + 8, f.y + (TITLE_H - Icons.SIZE) / 2, iconInk)
        context.drawFontShadow(tr, Widgets.fitHead(tr, window.title, f.w - 40), f.x + 8 + Icons.SIZE + 6, textY, ink)

        // A grip in the corner that resizes, shown while the window is under the cursor.
        val grip = Anim.bool(window.id to "grip", hot || drag?.window === window, Anim.FAST)
        if (grip > 0.01f) {
            val c = Ui.fade(Ui.textTertiary, grip)
            for (i in 0 until 3) {
                for (j in 0..i) {
                    Render2D.disc(context, x2 - 3.5f - (i - j) * 2.5f, y2 - 3.5f - j * 2.5f, 1.2f, c)
                }
            }
        }
    }

    /** Lines across the tab where a dragged window's edges snapped to something. */
    private fun drawGuides(
        context: GuiGraphicsExtractor,
        area: Area,
    ) {
        if (drag == null) return
        val px = Render2D.pixel(context)
        val c = Ui.fade(Ui.accent, 0.55f)
        for (gx in guidesX) Render2D.fill(context, gx.toFloat(), area.top.toFloat(), gx + px, area.bottom.toFloat(), c)
        for (gy in guidesY) Render2D.fill(context, area.left.toFloat(), gy.toFloat(), area.right.toFloat(), gy + px, c)
    }

    // ---- input ----

    private fun inTitle(
        f: WindowLayout.Frame,
        mx: Double,
        my: Double,
    ) = mx >= f.x && mx < f.x + f.w && my >= f.y && my < f.y + TITLE_H

    /** The edges of [f] under the cursor, as a mask of [LEFT], [RIGHT], [TOP] and [BOTTOM]; 0 when none. */
    private fun edgesAt(
        f: WindowLayout.Frame,
        mx: Double,
        my: Double,
    ): Int {
        val inX = mx >= f.x - GRAB && mx < f.x + f.w + GRAB
        val inY = my >= f.y - GRAB && my < f.y + f.h + GRAB
        if (!inX || !inY) return 0
        var edges = 0
        if (abs(mx - f.x) <= GRAB) edges = edges or LEFT
        if (abs(mx - (f.x + f.w)) <= GRAB) edges = edges or RIGHT
        if (abs(my - f.y) <= GRAB) edges = edges or TOP
        if (abs(my - (f.y + f.h)) <= GRAB) edges = edges or BOTTOM
        // The corner grip is generous: it is what most people reach for.
        if (mx >= f.x + f.w - CORNER && my >= f.y + f.h - CORNER && mx < f.x + f.w + GRAB && my < f.y + f.h + GRAB) edges = RIGHT or BOTTOM
        return edges
    }

    private fun cursorFor(edges: Int) = when (edges) {
        LEFT, RIGHT -> Cursors.RESIZE_EW
        TOP, BOTTOM -> Cursors.RESIZE_NS
        LEFT or TOP, RIGHT or BOTTOM -> Cursors.RESIZE_NWSE
        RIGHT or TOP, LEFT or BOTTOM -> Cursors.RESIZE_NESW
        else -> Cursors.MOVE
    }

    fun mouseClicked(
        page: GuiPage,
        mouseX: Double,
        mouseY: Double,
        button: Int,
        screenW: Int,
        topY: Int,
        bottomY: Int,
        doubled: Boolean = false,
    ): Boolean {
        val area = area(screenW, topY, bottomY)
        val stack = stack(page)
        val target =
            stack.lastOrNull {
                val f = frame(it, page, area, screenW)
                f.bounds().contains(mouseX, mouseY) || edgesAt(f, mouseX, mouseY) != 0
            }
        if (target == null) {
            focused?.blur()
            focused = null
            return false
        }
        if (focused !== target) focused?.blur()
        focused = target
        WindowLayout.raise(target.id)

        val f = frame(target, page, area, screenW)
        val edges = edgesAt(f, mouseX, mouseY)
        if (button == InputConstants.MOUSE_BUTTON_LEFT && edges != 0) {
            drag = Drag(target, edges, mouseX, mouseY, f.copy())
            return true
        }
        if (inTitle(f, mouseX, mouseY)) {
            if (button == InputConstants.MOUSE_BUTTON_LEFT && doubled) {
                WindowLayout.reset(target.id)
                ConfigManager.markDirty()
                return true
            }
            if (button == InputConstants.MOUSE_BUTTON_LEFT) drag = Drag(target, MOVE, mouseX, mouseY, f.copy())
            return true
        }
        target.mouseClicked(content(f), mouseX, mouseY, button)
        return true
    }

    fun mouseDragged(
        page: GuiPage,
        mouseX: Double,
        mouseY: Double,
        button: Int,
        screenW: Int,
        topY: Int,
        bottomY: Int,
    ): Boolean {
        val area = area(screenW, topY, bottomY)
        val d = drag
        if (d == null) {
            val window = focused ?: return false
            if (window !in windowsOn(page)) return false
            return window.mouseDragged(content(frame(window, page, area, screenW)), mouseX, mouseY, button)
        }

        val dx = (mouseX - d.startX).roundToInt()
        val dy = (mouseY - d.startY).roundToInt()
        val s = d.start
        val f = s.copy()
        val others = windowsOn(page).filter { it !== d.window }.map { frame(it, page, area, screenW) }
        guidesX.clear()
        guidesY.clear()
        if (d.edges == MOVE) {
            f.x = s.x + dx
            f.y = s.y + dy
            // Either edge may snap; the nearer one wins.
            val sx = snap(listOf(f.x, f.x + f.w), xTargets(area, others))
            if (sx != null) {
                f.x += sx.second
                guidesX.add(sx.first)
            }
            val sy = snap(listOf(f.y, f.y + f.h), yTargets(area, others))
            if (sy != null) {
                f.y += sy.second
                guidesY.add(sy.first)
            }
        } else {
            val w = d.window
            if (d.edges and LEFT != 0) {
                val right = s.x + s.w
                var x = (s.x + dx).coerceIn(area.left, right - w.minW)
                snap(listOf(x), xTargets(area, others))?.let { (at, by) ->
                    x += by
                    guidesX.add(at)
                }
                f.x = x
                f.w = right - x
            }
            if (d.edges and RIGHT != 0) {
                var right = (s.x + s.w + dx).coerceIn(s.x + w.minW, area.right)
                snap(listOf(right), xTargets(area, others))?.let { (at, by) ->
                    right += by
                    guidesX.add(at)
                }
                f.w = right - f.x
            }
            if (d.edges and TOP != 0) {
                val bottom = s.y + s.h
                var y = (s.y + dy).coerceIn(area.top, bottom - w.minH)
                snap(listOf(y), yTargets(area, others))?.let { (at, by) ->
                    y += by
                    guidesY.add(at)
                }
                f.y = y
                f.h = bottom - y
            }
            if (d.edges and BOTTOM != 0) {
                var bottom = (s.y + s.h + dy).coerceIn(s.y + w.minH, area.bottom)
                snap(listOf(bottom), yTargets(area, others))?.let { (at, by) ->
                    bottom += by
                    guidesY.add(at)
                }
                f.h = bottom - f.y
            }
        }
        WindowLayout.frames[d.window.id] = clamp(f, d.window, area)
        return true
    }

    fun mouseReleased(
        page: GuiPage,
        mouseX: Double,
        mouseY: Double,
        button: Int,
        screenW: Int,
        topY: Int,
        bottomY: Int,
    ): Boolean {
        if (drag != null) {
            drag = null
            guidesX.clear()
            guidesY.clear()
            ConfigManager.markDirty()
            return true
        }
        val area = area(screenW, topY, bottomY)
        return windowsOn(page).any { window -> window.mouseReleased(content(frame(window, page, area, screenW)), mouseX, mouseY, button) }
    }

    fun charTyped(
        page: GuiPage,
        chr: String?,
        modifiers: Int,
    ): Boolean {
        val window = focused?.takeIf { it in windowsOn(page) } ?: return false
        val c = chr?.firstOrNull() ?: return false
        return window.charTyped(c, modifiers)
    }

    fun keyPressed(
        page: GuiPage,
        keyCode: Int,
        scanCode: Int,
        modifiers: Int,
    ): Boolean {
        val window = focused?.takeIf { it in windowsOn(page) } ?: return false
        return window.keyPressed(keyCode, scanCode, modifiers)
    }

    fun wantsTextInput(page: GuiPage): Boolean = focused?.takeIf { it in windowsOn(page) }?.wantsTextInput() == true

    fun mouseScrolled(
        page: GuiPage,
        mouseX: Double,
        mouseY: Double,
        horizontal: Double,
        vertical: Double,
        screenW: Int,
        topY: Int,
        bottomY: Int,
    ): Boolean {
        val area = area(screenW, topY, bottomY)
        val window = stack(page).lastOrNull { frame(it, page, area, screenW).bounds().contains(mouseX, mouseY) } ?: return false
        return window.mouseScrolled(content(frame(window, page, area, screenW)), mouseX, mouseY, horizontal, vertical)
    }

    /** Lets go of whatever was held, for when the screen closes mid-drag. */
    fun release() {
        drag = null
        guidesX.clear()
        guidesY.clear()
    }

    private fun content(f: WindowLayout.Frame) = WindowBounds(f.x, f.y + TITLE_H, f.w, (f.h - TITLE_H).coerceAtLeast(0))

    // ---- snapping ----

    private fun xTargets(
        area: Area,
        others: List<WindowLayout.Frame>,
    ): List<Int> = listOf(area.left, area.right) + others.flatMap { listOf(it.x, it.x + it.w, it.x - WindowStyle.PAGE_GAP, it.x + it.w + WindowStyle.PAGE_GAP) }

    private fun yTargets(
        area: Area,
        others: List<WindowLayout.Frame>,
    ): List<Int> = listOf(area.top, area.bottom) + others.flatMap { listOf(it.y, it.y + it.h, it.y - WindowStyle.PAGE_GAP, it.y + it.h + WindowStyle.PAGE_GAP) }

    /** The closest of [edges] to any of [targets] within [SNAP]: the target, and how far to move to meet it. */
    private fun snap(
        edges: List<Int>,
        targets: List<Int>,
    ): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        for (e in edges) {
            for (t in targets) {
                val by = t - e
                if (abs(by) <= SNAP && (best == null || abs(by) < abs(best.second))) best = t to by
            }
        }
        return best
    }

    // ---- which windows, and their default places ----

    /** Which windows a tab shows. A window on no tab is never drawn or given input. */
    private fun ids(page: GuiPage): Set<String> = when (page) {
        GuiPage.WINDOWS -> setOf("config", "friends", "global_settings")
        GuiPage.WAYPOINTS -> setOf("waypoints")
        GuiPage.PLUGINS -> setOf("plugins")
        else -> emptySet()
    }

    private fun windowsOn(page: GuiPage): List<WindowPage> {
        val shown = ids(page)
        return windows.filter { it.id in shown }
    }

    private fun defaults(
        page: GuiPage,
        screenW: Int,
        area: Area,
    ): Map<String, WindowBounds> = when (page) {
        GuiPage.WINDOWS -> windowsLayout(screenW, area.top, area.bottom)
        GuiPage.WAYPOINTS -> centered("waypoints", screenW, area.top, area.bottom)
        GuiPage.PLUGINS -> centered("plugins", screenW, area.top, area.bottom)
        else -> emptyMap()
    }

    private fun windowsLayout(
        screenW: Int,
        topY: Int,
        bottomY: Int,
    ): Map<String, WindowBounds> {
        val availH = (bottomY - topY).coerceAtLeast(0)
        val halfW = (screenW - 2 * WindowStyle.PAGE_MARGIN - WindowStyle.PAGE_GAP) / 2
        val leftX = WindowStyle.PAGE_MARGIN
        val rightX = WindowStyle.PAGE_MARGIN + halfW + WindowStyle.PAGE_GAP

        // Friends gets its usual share, but never so little that its lists vanish, and never so
        // much that Config loses its own.
        val friendsH =
            (availH - availH * 56 / 100 - WindowStyle.PAGE_GAP)
                .coerceAtLeast(WindowStyle.FRIENDS_MIN_H)
                .coerceAtMost(availH - WindowStyle.PAGE_GAP - WindowStyle.CONFIG_MIN_H)
                .coerceAtLeast(0)
        val configH = (availH - WindowStyle.PAGE_GAP - friendsH).coerceAtLeast(0)
        val friendsY = topY + configH + WindowStyle.PAGE_GAP

        return mapOf(
            "config" to WindowBounds(leftX, topY, halfW, configH),
            "friends" to WindowBounds(leftX, friendsY, halfW, friendsH),
            "global_settings" to WindowBounds(rightX, topY, halfW, availH),
        )
    }

    /** One panel, centred and no wider than [WindowStyle.WAYPOINTS_MAX_W]. */
    private fun centered(
        id: String,
        screenW: Int,
        topY: Int,
        bottomY: Int,
    ): Map<String, WindowBounds> {
        val availH = (bottomY - topY).coerceAtLeast(0)
        val w = (screenW - 2 * WindowStyle.PAGE_MARGIN).coerceAtMost(WindowStyle.WAYPOINTS_MAX_W).coerceAtLeast(0)
        val x = (screenW - w) / 2
        return mapOf(id to WindowBounds(x, topY, w, availH))
    }

    companion object {
        /** Height of a window's title bar. */
        const val TITLE_H = 20

        private const val MIN_TITLE = TITLE_H + 20

        /** How far either side of an edge a press grabs it. */
        private const val GRAB = 3

        /** The square at the bottom-right corner that grabs both edges. */
        private const val CORNER = 8

        /** How close an edge comes to another before it snaps to it. */
        private const val SNAP = 5

        /** Windows may go this close to the screen's sides. */
        private const val EDGE_MARGIN = 4

        private const val LEFT = 1
        private const val RIGHT = 2
        private const val TOP = 4
        private const val BOTTOM = 8
        private const val MOVE = 16
    }
}
