package dev.delicate.gui

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.DelicateMod
import dev.delicate.config.ConfigManager
import dev.delicate.config.GlobalSettings
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Anim
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Ui
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.TargetHud
import dev.delicate.render.Render2D
import dev.delicate.util.input.Keys
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The HUD editor: the ClickGUI tab where every HUD element is placed.
 *
 * The canvas is the screen at Minecraft's own GUI scale. Dragged elements snap to the screen and to each other (Alt
 * drags freely), arrow keys nudge, Delete hides, Ctrl+Z undoes, and a right click opens a menu. Elements are resized by
 * a corner, the scroll wheel, or + and -.
 *
 * A movable panel lists every element and holds the snap, grid and reset controls.
 */
object HudEditor {
    /** CENTER measures [HudElement.offsetX] from the screen's midline, so a centred element stays centred. */
    enum class HAnchor { LEFT, CENTER, RIGHT }

    enum class VAnchor { TOP, BOTTOM }

    class HudElement(
        val id: String,
        val displayName: String,
        private val defaultAnchorH: HAnchor,
        private val defaultAnchorV: VAnchor,
        private val defaultOffsetX: Int,
        private val defaultOffsetY: Int,
    ) {
        var anchorH: HAnchor = defaultAnchorH
        var anchorV: VAnchor = defaultAnchorV
        var offsetX: Int = defaultOffsetX
        var offsetY: Int = defaultOffsetY

        // Set by the renderer each frame so editor outlines / hit tests stay accurate: the natural size, before scale.
        var w: Int = 60
        var h: Int = 10

        /** How big the element is drawn, 1 being its natural size. Set in the editor, saved with the layout. */
        var scale: Float = 1f
            set(value) {
                field = value.coerceIn(MIN_SCALE, MAX_SCALE)
            }

        /** Its size on the screen: the natural size times [scale]. Everything that places or hits it uses these. */
        val sw: Int get() = (w * scale).roundToInt().coerceAtLeast(1)
        val sh: Int get() = (h * scale).roundToInt().coerceAtLeast(1)

        /** Whether the element is currently drawing. */
        var visible: Boolean = true

        /** Switches the element on or off from the editor's list; null when it can't be, from here. */
        var setShown: ((Boolean) -> Unit)? = null

        /** Whether it is switched on, for the editor's list. */
        var isShown: () -> Boolean = { visible }

        /** Switched on by hand: on its next draw, once its size is known, it looks for room ([findRoom]). */
        var placeOnShow = false

        /** Still where it starts out, so nobody has placed it. */
        val atDefault: Boolean
            get() = anchorH == defaultAnchorH && anchorV == defaultAnchorV && offsetX == defaultOffsetX && offsetY == defaultOffsetY

        // Resolved screen-absolute position, refreshed by layout() each frame.
        var x: Int = 0
            private set
        var y: Int = 0
            private set

        fun layout(
            screenW: Int,
            screenH: Int,
        ) {
            x =
                when (anchorH) {
                    HAnchor.LEFT -> offsetX
                    HAnchor.CENTER -> (screenW - sw) / 2 + offsetX
                    HAnchor.RIGHT -> screenW - offsetX - sw
                }
            y =
                when (anchorV) {
                    VAnchor.TOP -> offsetY
                    VAnchor.BOTTOM -> screenH - offsetY - sh
                }
        }

        fun setAbsolutePosition(
            targetX: Int,
            targetY: Int,
            screenW: Int,
            screenH: Int,
        ) {
            offsetX =
                when (anchorH) {
                    HAnchor.LEFT -> targetX
                    HAnchor.CENTER -> targetX - (screenW - sw) / 2
                    HAnchor.RIGHT -> screenW - targetX - sw
                }
            offsetY =
                when (anchorV) {
                    VAnchor.TOP -> targetY
                    VAnchor.BOTTOM -> screenH - targetY - sh
                }
            x = targetX
            y = targetY
        }

        fun reanchorToNearestEdge(
            screenW: Int,
            screenH: Int,
        ) {
            val centerX = x + sw / 2
            val centerY = y + sh / 2
            // Dropped near the middle, an element holds the middle when the window is resized.
            val newH =
                when {
                    abs(centerX - screenW / 2) <= screenW / CENTER_BAND -> HAnchor.CENTER
                    centerX < screenW / 2 -> HAnchor.LEFT
                    else -> HAnchor.RIGHT
                }
            val newV = if (centerY < screenH / 2) VAnchor.TOP else VAnchor.BOTTOM
            if (newH != anchorH) {
                anchorH = newH
                offsetX =
                    when (newH) {
                        HAnchor.LEFT -> x
                        HAnchor.CENTER -> x - (screenW - sw) / 2
                        HAnchor.RIGHT -> screenW - x - sw
                    }
            }
            if (newV != anchorV) {
                anchorV = newV
                offsetY =
                    when (newV) {
                        VAnchor.TOP -> y
                        VAnchor.BOTTOM -> screenH - y - sh
                    }
            }
        }

        fun contains(
            mx: Int,
            my: Int,
        ) = mx >= x && mx < x + sw && my >= y && my < y + sh

        fun resetPosition() {
            anchorH = defaultAnchorH
            anchorV = defaultAnchorV
            offsetX = defaultOffsetX
            offsetY = defaultOffsetY
        }

        /** The size as a whole percentage, for labels. */
        val percent: Int get() = (scale * 100f).roundToInt()
    }

    /** Elements register themselves as they are constructed. */
    private val registry = LinkedHashMap<String, HudElement>()

    val all: List<HudElement> get() = order

    private val order = ArrayList<HudElement>(16)

    fun register(el: HudElement): HudElement {
        if (registry.put(el.id, el) == null) order.add(el)
        return el
    }

    /** Takes a plugin's element back out when the plugin unloads. */
    fun unregister(el: HudElement) {
        if (registry[el.id] === el) registry.remove(el.id)
        order.remove(el)
    }

    /** Owned by TargetHud, which is its own module rather than a part of the HUD. */
    val targetHud =
        register(HudElement("targethud", "Target HUD", HAnchor.LEFT, VAnchor.BOTTOM, 5, 60)).apply {
            isShown = { ModuleManager.get<TargetHud>()?.enabled == true }
            setShown = { on -> ModuleManager.get<TargetHud>()?.let { if (it.enabled != on) it.toggle() } }
        }

    /**
     * Moves [el], just switched on at its default spot, to the nearest place where it covers no other element or
     * vanilla's hotbar. One already placed, or with no room, stays put.
     */
    fun findRoom(
        el: HudElement,
        screenW: Int,
        screenH: Int,
    ) {
        el.placeOnShow = false
        if (!el.atDefault) return
        val others = order.filter { it !== el && it.visible && it.isShown() }
        val barLeft = screenW / 2 - HOTBAR_W / 2
        val barTop = screenH - HOTBAR_H

        fun free(
            x: Int,
            y: Int,
        ) = x >= 0 && y >= 0 && x + el.sw <= screenW && y + el.sh <= screenH &&
            !(x < barLeft + HOTBAR_W && x + el.sw > barLeft && y + el.sh > barTop) &&
            others.none { o -> x < o.x + o.sw + ROOM_GAP && x + el.sw + ROOM_GAP > o.x && y < o.y + o.sh + ROOM_GAP && y + el.sh + ROOM_GAP > o.y }
        if (free(el.x, el.y)) return

        val xs = sortedSetOf(el.x, 0, screenW - el.sw, barLeft - el.sw - ROOM_GAP, barLeft + HOTBAR_W + ROOM_GAP)
        val ys = sortedSetOf(el.y, 0, screenH - el.sh, barTop - el.sh - ROOM_GAP)
        for (o in others) {
            xs += o.x + o.sw + ROOM_GAP
            xs += o.x - el.sw - ROOM_GAP
            ys += o.y + o.sh + ROOM_GAP
            ys += o.y - el.sh - ROOM_GAP
        }
        var best: Pair<Int, Int>? = null
        var bestDistance = Long.MAX_VALUE
        for (x in xs) {
            for (y in ys) {
                val dx = (x - el.x).toLong()
                val dy = (y - el.y).toLong()
                val distance = dx * dx + dy * dy
                if (distance < bestDistance && free(x, y)) {
                    best = x to y
                    bestDistance = distance
                }
            }
        }
        best?.let { (x, y) -> el.setAbsolutePosition(x, y, screenW, screenH) }
    }

    /** The element registered under [id]. */
    internal fun element(id: String): HudElement? = registry[id]

    internal fun isSelected(el: HudElement): Boolean = el === selected

    /** Selects [el], or lets go of it when it already is. */
    internal fun toggleSelected(el: HudElement?) {
        selected = if (selected === el) null else el
    }

    internal fun closeMenu() {
        menuFor = null
    }

    /** Every element back to where it started at its natural size, and each owner's own reset. */
    internal fun resetLayout() {
        undo.clear()
        for (el in all) {
            el.resetPosition()
            el.scale = 1f
        }
        for (hook in resetHooks) hook()
    }

    /** Run by the Reset button after the positions, so an owner can reset what it shows too. */
    private val resetHooks = ArrayList<() -> Unit>()

    fun onReset(hook: () -> Unit) {
        resetHooks.add(hook)
    }

    /** Where the panel starts out: below the tab bar when that is at the top. Set by the ClickGUI each frame. */
    var resetAtBottom = false

    // ---- state ----

    private var selected: HudElement? = null
    private var hovered: HudElement? = null

    private class Drag(
        val element: HudElement,
        val offX: Int,
        val offY: Int,
    )

    private var dragging: Drag? = null

    /** A corner of the selected element being dragged to resize it; the opposite corner stays where it is. */
    private class Resize(
        val element: HudElement,
        val fixedX: Int,
        val fixedY: Int,
        /** Which way the grabbed corner lies from the fixed one: -1 or 1 on each axis. */
        val dirX: Int,
        val dirY: Int,
    )

    private var resizing: Resize? = null

    /** When the wheel last resized an element, so a run of notches is one undo step. */
    private var lastWheelAt = 0L
    private var lastWheelFor: HudElement? = null

    /** A position to go back to with Ctrl+Z. */
    private class Placement(
        val element: HudElement,
        val anchorH: HAnchor,
        val anchorV: VAnchor,
        val offsetX: Int,
        val offsetY: Int,
        val scale: Float,
    ) {
        fun restore() {
            element.anchorH = anchorH
            element.anchorV = anchorV
            element.offsetX = offsetX
            element.offsetY = offsetY
            element.scale = scale
        }
    }

    private val undo = ArrayDeque<Placement>()

    private fun remember(el: HudElement) {
        undo.addLast(Placement(el, el.anchorH, el.anchorV, el.offsetX, el.offsetY, el.scale))
        while (undo.size > UNDO_DEPTH) undo.removeFirst()
    }

    /** Lines a dragged element lined up with this frame, in canvas units. */
    private val guidesX = ArrayList<Int>()
    private val guidesY = ArrayList<Int>()

    /** The right-click menu, and the element it is for. */
    private var menuFor: HudElement? = null
    private var menuX = 0
    private var menuY = 0
    private val menuZones = ArrayList<Pair<String, IntArray>>()

    /** When the editor last drew: while it is open, hidden elements are still measured so it can show them. */
    private var lastRenderNanos = 0L

    fun editing(): Boolean = System.nanoTime() - lastRenderNanos < EDITING_GRACE_NANOS

    private val mc get() = DelicateMod.mc

    private fun altDown() = InputConstants.isKeyDown(net.minecraft.client.Minecraft.getInstance().window, InputConstants.KEY_LALT) || InputConstants.isKeyDown(net.minecraft.client.Minecraft.getInstance().window, InputConstants.KEY_RALT)

    /** What the canvas shows: elements switched on, and the selected one even when off. */
    private fun shownOnCanvas(el: HudElement) = el.isShown() || el === selected

    // ---- the canvas ----

    /** Draws the canvas: the grid, every element's box and name, and the snap guides. In the HUD's own units. */
    fun render(
        context: GuiGraphics,
        tr: Font,
        screenW: Int,
        screenH: Int,
        mouseX: Int = -1,
        mouseY: Int = -1,
    ) {
        lastRenderNanos = System.nanoTime()
        if (GlobalSettings.hudGrid) drawGrid(context, screenW, screenH)

        val drag = dragging
        val resize = resizing
        hovered = drag?.element ?: resize?.element ?: all.asReversed().firstOrNull { shownOnCanvas(it) && it.contains(mouseX, mouseY) }
        val corner = if (drag == null && resize == null) cornerAt(mouseX, mouseY) else null

        for (el in all) {
            el.layout(screenW, screenH)
            if (!shownOnCanvas(el)) continue
            val isSelected = el === selected
            val isHovered = el === hovered
            val on = el.isShown()
            val hover = Anim.bool("hud" to el.id, isHovered || isSelected, Anim.FAST)
            val x1 = el.x.toFloat()
            val y1 = el.y.toFloat()
            val x2 = (el.x + el.sw).toFloat()
            val y2 = (el.y + el.sh).toFloat()
            val r = 2f

            val line =
                when {
                    isSelected -> Ui.accent
                    else -> Ui.mix(Ui.alpha(0xFFFFFFFF.toInt(), 0x30), Ui.alpha(0xFFFFFFFF.toInt(), 0x90), hover)
                }
            Render2D.fillRounded(context, x1, y1, x2, y2, r, Ui.alpha(Ui.accent, (0x10 + 0x18 * hover).toInt().coerceIn(0, 255)))
            Render2D.strokeRounded(context, x1, y1, x2, y2, r, if (on) line else Ui.fade(line, 0.6f))
            if (!on) {
                // Switched off but selected from the list: shown hatched, so it can be placed before it is turned on.
                Render2D.pushScissor(context, el.x, el.y, el.x + el.sw, el.y + el.sh)
                var hx = el.x - el.sh
                while (hx < el.x + el.sw) {
                    Render2D.fill(context, hx.toFloat(), y1, hx + 1f, y2, Ui.alpha(0xFFFFFFFF.toInt(), 0x10))
                    hx += 4
                }
                Render2D.popScissor(context)
            }
            if (isSelected) {
                // Corner handles, which resize it; the one under the cursor grows.
                for ((i, c) in listOf(x1 to y1, x2 to y1, x1 to y2, x2 to y2).withIndex()) {
                    val grow = Anim.bool("hudcorner" to "${el.id}:$i", corner?.let { it.dirX == (if (i % 2 == 0) -1 else 1) && it.dirY == (if (i < 2) -1 else 1) } == true, Anim.FAST)
                    val m = 3f + 1.5f * grow
                    Render2D.disc(context, c.first, c.second, m, 0xFFFFFFFF.toInt())
                    Render2D.disc(context, c.first, c.second, m - 1.2f, Ui.accent)
                }
            }
            if (hover > 0.02f) drawLabel(context, tr, el, screenW, hover, isSelected, drag?.element === el, resize?.element === el)
        }

        drawGuides(context, screenW, screenH)
        drawMenu(context, tr, mouseX, mouseY)
        when {
            resize != null -> context.requestCursor(if (resize.dirX == resize.dirY) Cursors.RESIZE_NWSE else Cursors.RESIZE_NESW)
            drag != null -> context.requestCursor(Cursors.MOVE)
            corner != null -> context.requestCursor(if (corner.dirX == corner.dirY) Cursors.RESIZE_NWSE else Cursors.RESIZE_NESW)
            hovered != null -> context.requestCursor(Cursors.HAND)
        }
    }

    /**
     * The selected element's corner handle under the point, as a resize that holds the opposite corner, or null.
     * Handles reach slightly past their dots.
     */
    private fun cornerAt(
        mx: Int,
        my: Int,
    ): Resize? {
        val el = selected ?: return null
        if (!shownOnCanvas(el)) return null
        val left = el.x
        val top = el.y
        val right = el.x + el.sw
        val bottom = el.y + el.sh
        for ((cx, cy) in listOf(left to top, right to top, left to bottom, right to bottom)) {
            if (abs(mx - cx) <= HANDLE_REACH && abs(my - cy) <= HANDLE_REACH) {
                val dirX = if (cx == left) -1 else 1
                val dirY = if (cy == top) -1 else 1
                return Resize(el, if (dirX < 0) right else left, if (dirY < 0) bottom else top, dirX, dirY)
            }
        }
        return null
    }

    /** The element's name in a chip above it (inside it when it is against the top), with its position while dragged. */
    private fun drawLabel(
        context: GuiGraphics,
        tr: Font,
        el: HudElement,
        screenW: Int,
        alpha: Float,
        selected: Boolean,
        moving: Boolean,
        sizing: Boolean,
    ) {
        val text =
            when {
                moving -> "${el.displayName}  ${el.x}, ${el.y}"
                sizing || el.percent != 100 -> "${el.displayName}  ${el.percent}%"
                else -> el.displayName
            }
        val w = tr.fontWidth(text) + 8
        val h = tr.lineHeight + 3
        val lx = el.x.coerceIn(1, (screenW - w - 1).coerceAtLeast(1))
        val ly = if (el.y - h - 2 >= 1) el.y - h - 2 else el.y + el.sh + 2
        val fill = if (selected) Ui.accent else Ui.alpha(0xFF0C0C14.toInt(), 0xE6)
        Render2D.fillRounded(context, lx.toFloat(), ly.toFloat(), (lx + w).toFloat(), (ly + h).toFloat(), 2.5f, Ui.fade(fill, alpha))
        context.drawFontShadow(tr, text, lx + 4, ly + 2, Ui.fade(if (selected) Ui.onAccent else 0xFFFFFFFF.toInt(), alpha))
    }

    private fun drawGrid(
        context: GuiGraphics,
        screenW: Int,
        screenH: Int,
    ) {
        val px = Render2D.pixel(context)
        val c = Ui.alpha(0xFFFFFFFF.toInt(), 0x12)
        val strong = Ui.alpha(0xFFFFFFFF.toInt(), 0x22)
        var gx = GRID
        while (gx < screenW) {
            Render2D.fill(context, gx.toFloat(), 0f, gx + px, screenH.toFloat(), if (gx % (GRID * 5) == 0) strong else c)
            gx += GRID
        }
        var gy = GRID
        while (gy < screenH) {
            Render2D.fill(context, 0f, gy.toFloat(), screenW.toFloat(), gy + px, if (gy % (GRID * 5) == 0) strong else c)
            gy += GRID
        }
    }

    private fun drawGuides(
        context: GuiGraphics,
        screenW: Int,
        screenH: Int,
    ) {
        if (dragging == null) return
        val px = Render2D.pixel(context)
        val c = Ui.alpha(Ui.accent, 0xC0)
        for (gx in guidesX) Render2D.fill(context, gx.toFloat(), 0f, gx + px, screenH.toFloat(), c)
        for (gy in guidesY) Render2D.fill(context, 0f, gy.toFloat(), screenW.toFloat(), gy + px, c)
        // The screen's middle, faintly, while nothing has snapped to it.
        val mid = Ui.alpha(0xFFFFFFFF.toInt(), 0x22)
        if (screenW / 2 !in guidesX) Render2D.fill(context, screenW / 2f, 0f, screenW / 2f + px, screenH.toFloat(), mid)
        if (screenH / 2 !in guidesY) Render2D.fill(context, 0f, screenH / 2f, screenW.toFloat(), screenH / 2f + px, mid)
    }

    // ---- the right-click menu ----

    private fun menuItems(el: HudElement): List<Pair<String, String>> = listOfNotNull(
        "centre" to "Centre horizontally",
        "reset" to "Reset position",
        if (el.percent != 100) "size" to "Reset size (${el.percent}%)" else null,
        if (el.setShown != null) "hide" to (if (el.isShown()) "Hide" else "Show") else null,
    )

    private fun drawMenu(
        context: GuiGraphics,
        tr: Font,
        mouseX: Int,
        mouseY: Int,
    ) {
        menuZones.clear()
        val el = menuFor ?: return
        val items = menuItems(el)
        val w = items.maxOf { tr.fontWidth(it.second) } + 16
        val h = items.size * MENU_ROW + 4
        val x = menuX
        val y = menuY
        Render2D.batch {
            Render2D.softShadow(context, x.toFloat(), y + 1f, (x + w).toFloat(), (y + h + 1).toFloat(), 3f, 6f, Ui.shadow)
            Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), 3f, Ui.surfaceOverlay)
        }
        Render2D.strokeRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), 3f, Ui.outline)
        items.forEachIndexed { i, (key, label) ->
            val ry = y + 2 + i * MENU_ROW
            val hot = mouseX >= x && mouseX < x + w && mouseY >= ry && mouseY < ry + MENU_ROW
            if (hot) Render2D.fillRounded(context, x + 2f, ry.toFloat(), x + w - 2f, (ry + MENU_ROW).toFloat(), 2f, Ui.hoverOverlay)
            context.drawFontShadow(tr, label, x + 8, ry + (MENU_ROW - tr.lineHeight) / 2, if (hot) Ui.textPrimary else Ui.textSecondary)
            menuZones.add(key to intArrayOf(x, ry, w, MENU_ROW))
        }
    }

    private fun runMenu(
        key: String,
        el: HudElement,
        screenW: Int,
        screenH: Int,
    ) {
        when (key) {
            "centre" -> {
                remember(el)
                el.anchorH = HAnchor.CENTER
                el.offsetX = 0
            }

            "reset" -> {
                remember(el)
                el.resetPosition()
            }

            "size" -> {
                remember(el)
                resizeAbout(el, 1f, screenW, screenH)
            }

            "hide" -> {
                el.setShown?.invoke(!el.isShown())
                if (!el.isShown() && el === selected) selected = null
            }
        }
        el.layout(screenW, screenH)
        ConfigManager.markDirty()
    }

    // ---- canvas input ----

    fun mouseClicked(
        tr: Font,
        mouseX: Int,
        mouseY: Int,
        button: Int,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        // The menu takes the press first; a press anywhere else closes it.
        menuFor?.let { el ->
            val hit = menuZones.firstOrNull { (_, z) -> mouseX >= z[0] && mouseX < z[0] + z[2] && mouseY >= z[1] && mouseY < z[1] + z[3] }
            menuFor = null
            if (hit != null) {
                runMenu(hit.first, el, screenW, screenH)
                return true
            }
        }

        // A corner handle of the selected element resizes it.
        if (button == InputConstants.MOUSE_BUTTON_LEFT) {
            cornerAt(mouseX, mouseY)?.let {
                remember(it.element)
                resizing = it
                return true
            }
        }

        // Reverse of the draw order, so the box drawn on top is the one that is grabbed.
        val el = all.asReversed().firstOrNull { shownOnCanvas(it) && it.contains(mouseX, mouseY) }
        if (el == null) {
            if (button == InputConstants.MOUSE_BUTTON_LEFT) selected = null
            return false
        }
        selected = el
        when (button) {
            InputConstants.MOUSE_BUTTON_LEFT -> {
                remember(el)
                dragging = Drag(el, mouseX - el.x, mouseY - el.y)
            }

            InputConstants.MOUSE_BUTTON_RIGHT -> {
                menuFor = el
                val items = menuItems(el)
                val w = items.maxOf { tr.fontWidth(it.second) } + 16
                menuX = mouseX.coerceAtMost(screenW - w - 2)
                menuY = mouseY.coerceAtMost(screenH - items.size * MENU_ROW - 6)
            }
        }
        return true
    }

    fun mouseDragged(
        mouseX: Int,
        mouseY: Int,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        resizing?.let {
            resizeTo(it, mouseX, mouseY, screenW, screenH)
            return true
        }
        val d = dragging ?: return false
        val el = d.element
        var tx = (mouseX - d.offX).coerceIn(0, (screenW - el.sw).coerceAtLeast(0))
        var ty = (mouseY - d.offY).coerceIn(0, (screenH - el.sh).coerceAtLeast(0))
        guidesX.clear()
        guidesY.clear()
        if (GlobalSettings.hudSnap && !altDown()) {
            val others = all.filter { it !== el && it.isShown() }
            val xs = listOf(EDGE, screenW / 2, screenW - EDGE) + others.flatMap { listOf(it.x, it.x + it.sw / 2, it.x + it.sw, it.x - GAP, it.x + it.sw + GAP) }
            val ys = listOf(EDGE, screenH / 2, screenH - EDGE) + others.flatMap { listOf(it.y, it.y + it.sh / 2, it.y + it.sh, it.y - GAP, it.y + it.sh + GAP) }
            snap(listOf(tx, tx + el.sw / 2, tx + el.sw), xs)?.let { (at, by) ->
                tx += by
                guidesX.add(at)
            }
            snap(listOf(ty, ty + el.sh / 2, ty + el.sh), ys)?.let { (at, by) ->
                ty += by
                guidesY.add(at)
            }
            if (GlobalSettings.hudGrid && guidesX.isEmpty()) tx = (tx + GRID / 2) / GRID * GRID
            if (GlobalSettings.hudGrid && guidesY.isEmpty()) ty = (ty + GRID / 2) / GRID * GRID
        }
        el.setAbsolutePosition(tx.coerceIn(0, (screenW - el.sw).coerceAtLeast(0)), ty.coerceIn(0, (screenH - el.sh).coerceAtLeast(0)), screenW, screenH)
        return true
    }

    /** Sizes the element so its grabbed corner follows the cursor, the opposite corner holding still. */
    private fun resizeTo(
        r: Resize,
        mouseX: Int,
        mouseY: Int,
        screenW: Int,
        screenH: Int,
    ) {
        val el = r.element
        val wide = (mouseX - r.fixedX) * r.dirX
        val tall = (mouseY - r.fixedY) * r.dirY
        var scale = maxOf(wide.toFloat() / el.w.coerceAtLeast(1), tall.toFloat() / el.h.coerceAtLeast(1))
        // Whole 5% steps unless Alt is held.
        if (!altDown()) scale = (scale / SCALE_STEP).roundToInt() * SCALE_STEP
        el.scale = scale
        val x = if (r.dirX > 0) r.fixedX else r.fixedX - el.sw
        val y = if (r.dirY > 0) r.fixedY else r.fixedY - el.sh
        el.setAbsolutePosition(x.coerceIn(0, (screenW - el.sw).coerceAtLeast(0)), y.coerceIn(0, (screenH - el.sh).coerceAtLeast(0)), screenW, screenH)
    }

    /** Sets [el]'s size, keeping its centre where it was. */
    private fun resizeAbout(
        el: HudElement,
        scale: Float,
        screenW: Int,
        screenH: Int,
    ) {
        el.layout(screenW, screenH)
        val cx = el.x + el.sw / 2f
        val cy = el.y + el.sh / 2f
        el.scale = scale
        val x = (cx - el.sw / 2f).roundToInt().coerceIn(0, (screenW - el.sw).coerceAtLeast(0))
        val y = (cy - el.sh / 2f).roundToInt().coerceIn(0, (screenH - el.sh).coerceAtLeast(0))
        el.setAbsolutePosition(x, y, screenW, screenH)
        el.reanchorToNearestEdge(screenW, screenH)
    }

    /** The wheel over an element resizes it, a notch at a time; a run of notches undoes as one step. */
    fun mouseScrolled(
        mouseX: Int,
        mouseY: Int,
        vertical: Double,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        if (dragging != null || resizing != null || vertical == 0.0) return false
        val el = all.asReversed().firstOrNull { shownOnCanvas(it) && it.contains(mouseX, mouseY) } ?: return false
        val now = System.currentTimeMillis()
        if (lastWheelFor !== el || now - lastWheelAt > WHEEL_RUN_MS) remember(el)
        lastWheelFor = el
        lastWheelAt = now
        // A wheel notch is one step; a trackpad's fractions still move at least one.
        val steps = if (abs(vertical) >= 1.0) {
            vertical.roundToInt()
        } else if (vertical > 0) {
            1
        } else {
            -1
        }
        resizeAbout(el, ((el.scale / SCALE_STEP).roundToInt() + steps) * SCALE_STEP, screenW, screenH)
        selected = el
        ConfigManager.markDirty()
        return true
    }

    /**
     * The closest of [edges] to any of [targets] within [SNAP]: the target, and how far to move. Ties go to the earlier
     * target, so the screen beats another element.
     */
    private fun snap(
        edges: List<Int>,
        targets: List<Int>,
    ): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        for (t in targets) {
            for (e in edges) {
                val by = t - e
                if (abs(by) <= SNAP && (best == null || abs(by) < abs(best.second))) best = t to by
            }
        }
        return best
    }

    fun mouseReleased(
        screenW: Int,
        screenH: Int,
    ) {
        HudPanel.endDrag()
        resizing?.let { r ->
            resizing = null
            r.element.reanchorToNearestEdge(screenW, screenH)
            val last = undo.lastOrNull()
            if (last != null && last.element === r.element && last.scale == r.element.scale) undo.removeLast()
            ConfigManager.markDirty()
            return
        }
        val d = dragging ?: return
        d.element.reanchorToNearestEdge(screenW, screenH)
        // A click that didn't move it is not worth an undo step.
        val last = undo.lastOrNull()
        if (last != null && last.element === d.element && last.offsetX == d.element.offsetX && last.offsetY == d.element.offsetY &&
            last.anchorH == d.element.anchorH && last.anchorV == d.element.anchorV
        ) {
            undo.removeLast()
        }
        dragging = null
        guidesX.clear()
        guidesY.clear()
        ConfigManager.markDirty()
    }

    /** Arrows nudge the selected element (Shift: further), Delete hides it, Ctrl+Z undoes a move. */
    fun keyPressed(
        key: Int,
        ctrl: Boolean,
        shift: Boolean,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        if (ctrl && key == InputConstants.KEY_Z) {
            val last = undo.removeLastOrNull() ?: return true
            last.restore()
            last.element.layout(screenW, screenH)
            ConfigManager.markDirty()
            return true
        }
        val el = selected ?: return false
        val grow =
            when (key) {
                InputConstants.KEY_EQUALS, InputConstants.KEY_ADD -> 1
                InputConstants.KEY_MINUS, Keys.NUMPAD_SUBTRACT -> -1
                else -> 0
            }
        if (grow != 0 || (ctrl && key == InputConstants.KEY_0)) {
            remember(el)
            val target = if (grow == 0) 1f else ((el.scale / SCALE_STEP).roundToInt() + grow) * SCALE_STEP
            resizeAbout(el, target, screenW, screenH)
            ConfigManager.markDirty()
            return true
        }
        val step = if (shift) 10 else 1
        val (dx, dy) =
            when (key) {
                InputConstants.KEY_LEFT -> -step to 0

                InputConstants.KEY_RIGHT -> step to 0

                InputConstants.KEY_UP -> 0 to -step

                InputConstants.KEY_DOWN -> 0 to step

                InputConstants.KEY_DELETE, InputConstants.KEY_BACKSPACE -> {
                    el.setShown?.invoke(false)
                    selected = null
                    ConfigManager.markDirty()
                    return true
                }

                InputConstants.KEY_ESCAPE -> {
                    selected = null
                    menuFor = null
                    return true
                }

                else -> return false
            }
        remember(el)
        el.layout(screenW, screenH)
        el.setAbsolutePosition((el.x + dx).coerceIn(0, (screenW - el.sw).coerceAtLeast(0)), (el.y + dy).coerceIn(0, (screenH - el.sh).coerceAtLeast(0)), screenW, screenH)
        el.reanchorToNearestEdge(screenW, screenH)
        ConfigManager.markDirty()
        return true
    }

    /** Lets go of anything held, for when the screen closes mid-drag. */
    fun release() {
        dragging = null
        resizing = null
        HudPanel.endDrag()
        menuFor = null
        guidesX.clear()
        guidesY.clear()
    }

    /** An element whose centre is within a screen width / this of the midline is centre-anchored. */
    private const val CENTER_BAND = 12

    /** Space kept between an element looking for room and the ones around it. */
    private const val ROOM_GAP = 2

    /** Vanilla's hotbar with the hearts, hunger and armor above it, which an element looking for room keeps clear of. */
    private const val HOTBAR_W = 182
    private const val HOTBAR_H = 50

    private const val EDITING_GRACE_NANOS = 250_000_000L
    private const val UNDO_DEPTH = 50

    /** How close an edge comes before it snaps, in canvas units. */
    private const val SNAP = 4

    /** Elements snap this far in from the screen's edges, and this far apart from each other. */
    private const val EDGE = 2
    private const val GAP = 2

    /** Grid spacing, in canvas units. */
    private const val GRID = 10

    /** Element sizes: from half to three times natural, in steps of 5%. */
    const val MIN_SCALE = 0.5f
    const val MAX_SCALE = 3f
    private const val SCALE_STEP = 0.05f

    /** How far from a corner dot its handle can be caught, in canvas units. */
    private const val HANDLE_REACH = 4

    /** Wheel notches this close together are one resize. */
    private const val WHEEL_RUN_MS = 800L

    private const val MENU_ROW = 14
}
