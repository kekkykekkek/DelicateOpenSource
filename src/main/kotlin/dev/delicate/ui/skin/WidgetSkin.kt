package dev.delicate.ui.skin

import dev.delicate.DelicateMod
import dev.delicate.config.GlobalSettings
import dev.delicate.gui.font.Fonts
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.resources.Identifier
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.exp

/**
 * Delicate's look for vanilla's widgets and menu surfaces: the corners, outlines, shadows and accent of the ClickGUI
 * (see [Ui]).
 */
object WidgetSkin {
    private enum class Kind { BUTTON, SLIDER, HANDLE, FIELD, CHECKBOX, TRACK, THUMB, TAB, TOOLTIP, TOOLTIP_FRAME, TOAST, EFFECT }

    private class Sprite(
        val kind: Kind,
        val hot: Boolean = false,
        val disabled: Boolean = false,
        val selected: Boolean = false,
    )

    private enum class Surface { MENU, MENU_INWORLD, LIST, LIST_INWORLD, HEADER_LINE, FOOTER_LINE, TAB_HEADER }

    /** Hover fades settle in roughly a tenth of a second. */
    private const val ANIM_RATE = 18f

    /** An animation not drawn for this long belongs to a widget that is gone. */
    private const val STALE_NANOS = 1_000_000_000L

    /** Vanilla draws a tooltip's sprite 9 units outside the text's padded box; ours sits 2 units outside that box. */
    private const val TOOLTIP_INSET = 7

    private fun id(path: String) = Identifier.withDefaultNamespace(path)

    private val sprites: Map<Identifier, Sprite> =
        mapOf(
            id("widget/button") to Sprite(Kind.BUTTON),
            id("widget/button_highlighted") to Sprite(Kind.BUTTON, hot = true),
            id("widget/button_disabled") to Sprite(Kind.BUTTON, disabled = true),
            id("widget/slider") to Sprite(Kind.SLIDER),
            id("widget/slider_highlighted") to Sprite(Kind.SLIDER, hot = true),
            id("widget/slider_handle") to Sprite(Kind.HANDLE),
            id("widget/slider_handle_highlighted") to Sprite(Kind.HANDLE, hot = true),
            id("widget/text_field") to Sprite(Kind.FIELD),
            id("widget/text_field_highlighted") to Sprite(Kind.FIELD, hot = true),
            id("widget/checkbox") to Sprite(Kind.CHECKBOX),
            id("widget/checkbox_highlighted") to Sprite(Kind.CHECKBOX, hot = true),
            id("widget/checkbox_selected") to Sprite(Kind.CHECKBOX, selected = true),
            id("widget/checkbox_selected_highlighted") to Sprite(Kind.CHECKBOX, hot = true, selected = true),
            id("widget/scroller_background") to Sprite(Kind.TRACK),
            id("widget/scroller") to Sprite(Kind.THUMB),
            id("widget/tab") to Sprite(Kind.TAB),
            id("widget/tab_highlighted") to Sprite(Kind.TAB, hot = true),
            id("widget/tab_selected") to Sprite(Kind.TAB, selected = true),
            id("widget/tab_selected_highlighted") to Sprite(Kind.TAB, hot = true, selected = true),
            id("tooltip/background") to Sprite(Kind.TOOLTIP),
            id("tooltip/frame") to Sprite(Kind.TOOLTIP_FRAME),
            // The recipe and tutorial toasts print dark text; MixinToastText lightens it to sit on these.
            id("toast/system") to Sprite(Kind.TOAST),
            id("toast/advancement") to Sprite(Kind.TOAST),
            id("toast/now_playing") to Sprite(Kind.TOAST),
            id("toast/recipe") to Sprite(Kind.TOAST),
            id("toast/tutorial") to Sprite(Kind.TOAST),
            // Status effects, on the HUD and beside the inventory; a beacon's are outlined in the accent.
            id("hud/effect_background") to Sprite(Kind.EFFECT),
            id("hud/effect_background_ambient") to Sprite(Kind.EFFECT, selected = true),
            id("container/inventory/effect_background") to Sprite(Kind.EFFECT),
            id("container/inventory/effect_background_ambient") to Sprite(Kind.EFFECT, selected = true),
        )

    private val surfaces: Map<Identifier, Surface> =
        mapOf(
            id("textures/gui/menu_background.png") to Surface.MENU,
            id("textures/gui/inworld_menu_background.png") to Surface.MENU_INWORLD,
            id("textures/gui/menu_list_background.png") to Surface.LIST,
            id("textures/gui/inworld_menu_list_background.png") to Surface.LIST_INWORLD,
            id("textures/gui/header_separator.png") to Surface.HEADER_LINE,
            id("textures/gui/inworld_header_separator.png") to Surface.HEADER_LINE,
            id("textures/gui/footer_separator.png") to Surface.FOOTER_LINE,
            id("textures/gui/inworld_footer_separator.png") to Surface.FOOTER_LINE,
            id("textures/gui/tab_header_background.png") to Surface.TAB_HEADER,
        )

    private class Anim(
        var value: Float,
        var seen: Long,
    )

    private val anims = HashMap<Long, Anim>()
    private var lastSweep = 0L

    /** The slider body drawn last, which the handle that follows it fills up to. */
    private var sliderX = 0
    private var sliderY = 0
    private var sliderW = 0
    private var sliderH = 0

    // ---- palette ----

    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val BLACK = 0xFF000000.toInt()

    /** The background the surfaces are mixed from: the picked one, or a near-black one under a light theme. */
    private val ground: Int get() = if (Ui.light) 0xFF15151D.toInt() else Render2D.withAlpha(Ui.background, 255)

    /** Buttons and slider bodies. */
    private val raised: Int get() = Render2D.withAlpha(Ui.mix(ground, WHITE, 0.07f), 0xD2)
    private val raisedHot: Int get() = Render2D.withAlpha(Ui.mix(ground, WHITE, 0.14f), 0xE6)

    /** Text fields. */
    private val sunken: Int get() = Render2D.withAlpha(Ui.mix(ground, BLACK, 0.38f), 0xE6)

    /** Tooltips and toasts: never see-through. */
    private val overlay: Int get() = Ui.mix(ground, WHITE, 0.09f)

    private val line: Int get() = 0x24FFFFFF
    private val lineFaint: Int get() = 0x12FFFFFF
    private val outline: Int get() = Render2D.withAlpha(Ui.mix(Ui.border, WHITE, 0.10f), 0xE6)

    /** Corner radius of a vanilla control: a little rounder than the ClickGUI's, as these are taller. */
    private fun radius(h: Int): Float = (Ui.controlRadius + 1f).coerceAtMost(h / 2f)

    // ---- entry points ----

    /** Draws [sprite] in Delicate's style if it is one of vanilla's widget sprites. */
    fun drawSprite(
        context: GuiGraphicsExtractor,
        sprite: Identifier,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        color: Int,
    ): Boolean {
        val s = sprites[sprite] ?: return false
        if (w <= 0 || h <= 0) return true
        // Vanilla passes the widget's own fade as the tint's alpha.
        val fade = ((color ushr 24) and 0xFF) / 255f
        when (s.kind) {
            Kind.BUTTON -> box(context, s, Kind.BUTTON, x, y, w, h, fade)

            Kind.SLIDER -> {
                box(context, s, Kind.SLIDER, x, y, w, h, fade)
                sliderX = x
                sliderY = y
                sliderW = w
                sliderH = h
            }

            Kind.HANDLE -> handle(context, s, x, y, w, h, fade)

            Kind.FIELD -> field(context, s, x, y, w, h, fade)

            Kind.CHECKBOX -> checkbox(context, s, x, y, w, h, fade)

            Kind.TRACK -> {
                val cx = x + w / 2f
                Render2D.fillRounded(context, cx - 1.5f, y + 1f, cx + 1.5f, (y + h - 1).toFloat(), 1.5f, Ui.fade(lineFaint, fade))
            }

            Kind.THUMB -> {
                val cx = x + w / 2f
                Render2D.fillRounded(context, cx - 1.5f, y + 1f, cx + 1.5f, (y + h - 1).toFloat(), 1.5f, Ui.fade(0x66FFFFFF, fade))
            }

            Kind.TAB -> tab(context, s, x, y, w, h, fade)

            Kind.TOOLTIP -> {
                val x1 = (x + TOOLTIP_INSET).toFloat()
                val y1 = (y + TOOLTIP_INSET).toFloat()
                val x2 = (x + w - TOOLTIP_INSET).toFloat()
                val y2 = (y + h - TOOLTIP_INSET).toFloat()
                val r = Ui.controlRadius + 1f
                Render2D.batch {
                    Render2D.softShadow(context, x1, y1 + 1f, x2, y2 + 1f, r, 6f, Ui.fade(Ui.shadow, fade))
                    Render2D.fillRounded(context, x1, y1, x2, y2, r, Ui.fade(overlay, fade))
                }
            }

            Kind.TOOLTIP_FRAME -> {
                val r = Ui.controlRadius + 1f
                Render2D.strokeRounded(
                    context,
                    (x + TOOLTIP_INSET).toFloat(),
                    (y + TOOLTIP_INSET).toFloat(),
                    (x + w - TOOLTIP_INSET).toFloat(),
                    (y + h - TOOLTIP_INSET).toFloat(),
                    r,
                    Ui.fade(outline, fade),
                )
            }

            Kind.TOAST -> card(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), fade)

            Kind.EFFECT -> {
                val x1 = x.toFloat()
                val y1 = y.toFloat()
                val x2 = (x + w).toFloat()
                val y2 = (y + h).toFloat()
                val r = minOf(Ui.controlRadius + 2f, h / 4f)
                Render2D.fillRounded(context, x1, y1, x2, y2, r, Ui.fade(Render2D.withAlpha(overlay, 0xE6), fade))
                Render2D.strokeRounded(context, x1, y1, x2, y2, r, Ui.fade(if (s.selected) Ui.accent else outline, fade))
            }
        }
        return true
    }

    /**
     * Draws [texture] in Delicate's style if it is one of vanilla's menu surfaces (backgrounds, list panels, header and
     * footer rules).
     */
    fun drawTexture(
        context: GuiGraphicsExtractor,
        texture: Identifier,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
    ): Boolean {
        val surface = surfaces[texture] ?: return false
        val bg = GlobalSettings.backgroundColor
        when (surface) {
            Surface.MENU -> Render2D.rect(context, x, y, x + w, y + h, argb(bg.r, bg.g, bg.b, 0x78))

            Surface.MENU_INWORLD -> Render2D.rect(context, x, y, x + w, y + h, argb(bg.r, bg.g, bg.b, 0x8C))

            Surface.LIST -> Render2D.rect(context, x, y, x + w, y + h, argb(bg.r, bg.g, bg.b, 0x50))

            Surface.LIST_INWORLD -> Render2D.rect(context, x, y, x + w, y + h, argb(bg.r, bg.g, bg.b, 0x60))

            // The rule sits on the edge that faces the list, one screen pixel thick.
            Surface.HEADER_LINE -> {
                val px = Render2D.pixel(context)
                Render2D.fill(context, x.toFloat(), y + h - px, (x + w).toFloat(), (y + h).toFloat(), line)
            }

            Surface.FOOTER_LINE -> {
                val px = Render2D.pixel(context)
                Render2D.fill(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), y + px, line)
            }

            // The strip behind a row of tabs: the menu's own background shows through, under a rule.
            Surface.TAB_HEADER -> Unit
        }
        return true
    }

    /** A list's chosen row: a wash of the accent with an outline, brighter while the list has focus. */
    fun drawSelection(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        focused: Boolean,
    ) {
        if (x2 <= x1 || y2 <= y1) return
        val r = Ui.controlRadius + 1f
        Render2D.fillRounded(context, x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), r, Render2D.withAlpha(Ui.accent, if (focused) 0x30 else 0x1E))
        Render2D.strokeRounded(context, x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), r, Render2D.withAlpha(Ui.accent, if (focused) 0xD0 else 0x60))
    }

    /** A tab's selected mark: an accent bar under its label. */
    fun drawTabUnderline(
        context: GuiGraphicsExtractor,
        font: Font,
        label: Component,
        x: Int,
        w: Int,
        bottom: Int,
        active: Boolean,
    ) {
        val textW = minOf(font.width(label(label)), w - 4)
        val left = x + (w - textW) / 2f
        Render2D.fillRounded(context, left, bottom - 2.5f, left + textW, bottom - 1f, 0.75f, if (active) Ui.accent else Ui.alpha(Ui.text, 0x60))
    }

    /** The bar chat is typed into. */
    fun drawChatField(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
    ) {
        val r = Ui.controlRadius + 1f
        Render2D.fillRounded(context, x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), r, Render2D.withAlpha(Ui.mix(ground, BLACK, 0.2f), 0xC8))
        Render2D.strokeRounded(context, x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), r, Render2D.withAlpha(Ui.accent, 0x90))
    }

    /** Toast text printed dark for vanilla's light cards, made light for Delicate's dark ones. */
    fun toastText(color: Int): Int = when (color) {
        // Black body text.
        -16777216 -> 0xFFE4E4EC.toInt()

        // The recipe toast's purple title.
        -11534256 -> Ui.mix(Ui.accent, WHITE, 0.45f)

        else -> color
    }

    /** A card floating over the game: a toast, a pop-up list. */
    fun card(
        context: GuiGraphicsExtractor,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        fade: Float = 1f,
    ) {
        val r = Ui.controlRadius + 2f
        Render2D.batch {
            Render2D.softShadow(context, x1, y1 + 1f, x2, y2 + 1f, r, 8f, Ui.fade(Ui.shadow, fade))
            Render2D.fillRounded(context, x1, y1, x2, y2, r, Ui.fade(overlay, fade))
        }
        Render2D.strokeRounded(context, x1, y1, x2, y2, r, Ui.fade(outline, fade))
    }

    // ---- labels ----

    private val labels = IdentityHashMap<Component, Component>()
    private val wrapped: MutableSet<Component> = Collections.newSetFromMap(IdentityHashMap())
    private var labelsFor: GlobalSettings.FontChoice? = null

    /** [message] in the client's font. */
    fun label(message: Component): Component {
        val choice = GlobalSettings.font
        if (choice == GlobalSettings.FontChoice.MINECRAFT) return message
        if (choice != labelsFor || labels.size > 512) {
            labels.clear()
            wrapped.clear()
            labelsFor = choice
        }
        if (message in wrapped) return message
        return labels.getOrPut(message) {
            Component.empty().withStyle(Style.EMPTY.withFont(Fonts.current())).append(message).also { wrapped.add(it) }
        }
    }

    // ---- widgets ----

    private fun box(
        context: GuiGraphicsExtractor,
        s: Sprite,
        kind: Kind,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        fade: Float,
    ) {
        val x1 = x.toFloat()
        val y1 = y.toFloat()
        val x2 = (x + w).toFloat()
        val y2 = (y + h).toFloat()
        val r = radius(h)
        if (s.disabled) {
            Render2D.fillRounded(context, x1, y1, x2, y2, r, Ui.fade(Render2D.withAlpha(raised, 0x8C), fade))
            Render2D.strokeRounded(context, x1, y1, x2, y2, r, Ui.fade(lineFaint, fade))
            return
        }
        val t = animate(kind, x, y, w, h, s.hot)
        Render2D.batch {
            // A faint glow of the accent around the control under the cursor.
            if (t > 0.01f) Render2D.softShadow(context, x1, y1, x2, y2, r, 4f, Ui.fade(Ui.alpha(Ui.accent, 0x38), t * fade))
            Render2D.fillRounded(context, x1, y1, x2, y2, r, Ui.fade(Ui.mix(raised, raisedHot, t), fade))
        }
        Render2D.strokeRounded(context, x1, y1, x2, y2, r, Ui.fade(Ui.mix(line, Ui.alpha(Ui.accent, 0xE0), t), fade))
    }

    /** Vanilla's handle is a block that sits on the label; this fills the body up to it and marks it with a slim knob. */
    private fun handle(
        context: GuiGraphicsExtractor,
        s: Sprite,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        fade: Float,
    ) {
        if (y != sliderY || h != sliderH || x < sliderX || x + w > sliderX + sliderW) return
        val travel = (sliderW - w).coerceAtLeast(1)
        val value = ((x - sliderX).toFloat() / travel).coerceIn(0f, 1f)
        val inset = 2f
        val left = sliderX + inset
        val right = sliderX + sliderW - inset
        val top = sliderY + inset
        val bottom = sliderY + sliderH - inset
        val knob = left + (right - left) * value
        val r = (radius(sliderH) - inset).coerceAtLeast(1f)
        Render2D.batch {
            if (knob > left + 0.5f) {
                val corners = if (value >= 0.999f) Render2D.CORNERS_ALL else Render2D.CORNERS_LEFT
                Render2D.fillRoundedH(
                    context,
                    left,
                    top,
                    knob,
                    bottom,
                    r,
                    Ui.fade(Ui.alpha(Ui.accent, 0x18), fade),
                    Ui.fade(Ui.alpha(Ui.accent, if (s.hot) 0x60 else 0x48), fade),
                    corners,
                )
            }
            // The fill's leading edge, in the accent so it doesn't fight the label printed over it.
            val kw = 2f
            val kx = (knob - kw / 2f).coerceIn(left, right - kw)
            Render2D.fillRounded(context, kx, top + 1f, kx + kw, bottom - 1f, kw / 2f, Ui.fade(if (s.hot) Ui.accentHover else Ui.accent, fade))
        }
    }

    private fun field(
        context: GuiGraphicsExtractor,
        s: Sprite,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        fade: Float,
    ) {
        val t = animate(Kind.FIELD, x, y, w, h, s.hot)
        val x1 = x.toFloat()
        val y1 = y.toFloat()
        val x2 = (x + w).toFloat()
        val y2 = (y + h).toFloat()
        val r = radius(h)
        Render2D.batch {
            // A soft ring of the accent around a focused field; the fill then covers its middle.
            if (t > 0.01f) Render2D.softShadow(context, x1, y1, x2, y2, r, 3f, Ui.fade(Ui.alpha(Ui.accent, 0x40), t * fade))
            Render2D.fillRounded(context, x1, y1, x2, y2, r, Ui.fade(sunken, fade))
        }
        Render2D.strokeRounded(context, x1, y1, x2, y2, r, Ui.fade(Ui.mix(line, Ui.accent, t), fade))
    }

    private fun checkbox(
        context: GuiGraphicsExtractor,
        s: Sprite,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        fade: Float,
    ) {
        val t = animate(Kind.CHECKBOX, x, y, w, h, s.hot)
        val x1 = x.toFloat()
        val y1 = y.toFloat()
        val x2 = (x + w).toFloat()
        val y2 = (y + h).toFloat()
        val r = minOf(radius(h), h / 3f)
        if (s.selected) {
            Render2D.fillRounded(context, x1, y1, x2, y2, r, Ui.fade(Ui.mix(Ui.accent, Ui.accentHover, t), fade))
            val font = DelicateMod.mc.font
            Icons.draw(context, font, Icons.CHECK, x + (w - Icons.SIZE) / 2, y + (h - Icons.SIZE) / 2, Ui.fade(Ui.onAccent, fade))
        } else {
            Render2D.fillRounded(context, x1, y1, x2, y2, r, Ui.fade(Ui.mix(sunken, raisedHot, t), fade))
            Render2D.strokeRounded(context, x1, y1, x2, y2, r, Ui.fade(Ui.mix(Render2D.withAlpha(WHITE, 0x40), Ui.accent, t), fade))
        }
    }

    /** Tabs sit on the header: nothing at rest, a soft wash under the cursor; the chosen one gets an underline. */
    private fun tab(
        context: GuiGraphicsExtractor,
        s: Sprite,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        fade: Float,
    ) {
        val t = animate(Kind.TAB, x, y, w, h, s.hot && !s.selected)
        if (t <= 0.01f) return
        Render2D.fillRounded(context, x + 2f, y + 3f, (x + w - 2).toFloat(), (y + h - 2).toFloat(), radius(h), Ui.fade(Ui.hoverOverlay, t * fade))
    }

    /** Eased 0..1 hover for the widget at these bounds. */
    private fun animate(
        kind: Kind,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        hot: Boolean,
    ): Float {
        val now = System.nanoTime()
        val target = if (hot) 1f else 0f
        val key =
            (kind.ordinal.toLong() shl 56) or
                ((x.toLong() and 0x3FFF) shl 42) or
                ((y.toLong() and 0x3FFF) shl 28) or
                ((w.toLong() and 0x3FFF) shl 14) or
                (h.toLong() and 0x3FFF)
        val a = anims.getOrPut(key) { Anim(target, now) }
        val dt = ((now - a.seen) / 1.0e9f).coerceIn(0f, 0.1f)
        a.value += (target - a.value) * (1f - exp(-ANIM_RATE * dt))
        a.seen = now
        if (now - lastSweep > STALE_NANOS) {
            lastSweep = now
            anims.values.removeIf { now - it.seen > STALE_NANOS }
        }
        return a.value
    }

    private fun argb(
        r: Int,
        g: Int,
        b: Int,
        a: Int,
    ): Int = (a shl 24) or (r shl 16) or (g shl 8) or b
}
